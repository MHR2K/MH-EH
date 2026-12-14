/*
 * Copyright 2026 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.hippo.ehviewer.spider;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.hippo.ehviewer.gallery.GalleryProvider2;
import com.hippo.lib.image.SizedInputStream;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Random-access O(1) reader and page index for local and SAF CBZ archives.
 * Parses the ZIP Central Directory once on open so both existence checks and
 * per-page extraction avoid O(N) ZipInputStream sequential scans and per-page
 * regex matching.
 */
public final class CbzRandomAccess implements Closeable {

    private static final int METHOD_STORED = 0;
    private static final int METHOD_DEFLATED = 8;
    private static final long MAX_CD_SIZE = 64L * 1024 * 1024;

    public static final class EntryHandle {
        @Nullable
        final ZipEntry zipEntry;
        final long localHeaderOffset;
        final long compressedSize;
        final long uncompressedSize;
        final int method;

        EntryHandle(@NonNull ZipEntry zipEntry) {
            this.zipEntry = zipEntry;
            this.localHeaderOffset = -1L;
            this.compressedSize = zipEntry.getCompressedSize();
            this.uncompressedSize = zipEntry.getSize();
            this.method = zipEntry.getMethod();
        }

        EntryHandle(long localHeaderOffset, long compressedSize, long uncompressedSize, int method) {
            this.zipEntry = null;
            this.localHeaderOffset = localHeaderOffset;
            this.compressedSize = compressedSize;
            this.uncompressedSize = uncompressedSize;
            this.method = method;
        }

        public long getUncompressedSize() {
            return uncompressedSize;
        }
    }

    @Nullable
    private final ZipFile mZipFile;
    @Nullable
    private final FileChannel mChannel;
    @Nullable
    private final Closeable mChannelOwner;
    private final long mFileSize;

    private final Map<String, EntryHandle> mExactLowerMap = new HashMap<>();
    private final Map<String, EntryHandle> mBasenameLowerMap = new HashMap<>();
    private final Map<Integer, EntryHandle> mStrippedNumericMap = new HashMap<>();
    private final Map<Integer, EntryHandle> mUnpaddedNumericMap = new HashMap<>();
    @Nullable
    private EntryHandle mFirstImage;

    private CbzRandomAccess(@NonNull ZipFile zipFile) {
        mZipFile = zipFile;
        mChannel = null;
        mChannelOwner = null;
        mFileSize = -1L;
        indexZipFile(zipFile);
    }

    private CbzRandomAccess(@NonNull FileChannel channel, @NonNull Closeable owner, long fileSize)
            throws IOException {
        mZipFile = null;
        mChannel = channel;
        mChannelOwner = owner;
        mFileSize = fileSize;
        indexFileChannel(channel, fileSize);
    }

    @Nullable
    public static CbzRandomAccess open(@Nullable Context context, @NonNull Uri uri) {
        String scheme = uri.getScheme();
        if ("file".equals(scheme) && uri.getPath() != null) {
            try {
                return new CbzRandomAccess(new ZipFile(new File(uri.getPath())));
            } catch (Throwable ignored) {
                return null;
            }
        }
        if (context != null && "content".equals(scheme)) {
            ParcelFileDescriptor pfd = null;
            FileInputStream fis = null;
            try {
                pfd = context.getContentResolver().openFileDescriptor(uri, "r");
                if (pfd == null) {
                    return null;
                }
                fis = new FileInputStream(pfd.getFileDescriptor());
                FileChannel channel = fis.getChannel();
                long size = channel.size();
                if (size < 22) {
                    closeQuietly(fis);
                    closeQuietly(pfd);
                    return null;
                }
                final ParcelFileDescriptor pfdFinal = pfd;
                final FileInputStream fisFinal = fis;
                Closeable owner = () -> {
                    closeQuietly(fisFinal);
                    closeQuietly(pfdFinal);
                };
                return new CbzRandomAccess(channel, owner, size);
            } catch (Throwable ignored) {
                closeQuietly(fis);
                closeQuietly(pfd);
                return null;
            }
        }
        return null;
    }

    static CbzRandomAccess openFile(@NonNull File file) throws IOException {
        return new CbzRandomAccess(new ZipFile(file));
    }

    static CbzRandomAccess openChannel(@NonNull FileChannel channel, @NonNull Closeable owner) throws IOException {
        return new CbzRandomAccess(channel, owner, channel.size());
    }

    private void indexZipFile(@NonNull ZipFile zipFile) {
        String[] exts = GalleryProvider2.SUPPORT_IMAGE_EXTENSIONS;
        Enumeration<? extends ZipEntry> entries = zipFile.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (entry.isDirectory()) {
                continue;
            }
            String name = entry.getName();
            if (name == null) {
                continue;
            }
            recordEntry(name, new EntryHandle(entry), exts);
        }
    }

    private void indexFileChannel(@NonNull FileChannel channel, long fileSize) throws IOException {
        int tailLen = (int) Math.min(fileSize, 65557L);
        if (tailLen < 22) {
            throw new IOException("File too small to be a ZIP archive");
        }
        byte[] tail = new byte[tailLen];
        readFully(channel, fileSize - tailLen, tail, 0, tailLen);

        int eocd = -1;
        for (int i = tailLen - 22; i >= 0; i--) {
            if (tail[i] == 'P' && tail[i + 1] == 'K' && tail[i + 2] == 5 && tail[i + 3] == 6) {
                eocd = i;
                break;
            }
        }
        if (eocd < 0) {
            throw new IOException("ZIP EOCD not found");
        }

        long cdSize = u32(tail, eocd + 12);
        long cdOff = u32(tail, eocd + 16);
        int entriesDisk = u16(tail, eocd + 8);
        int entriesTotal = u16(tail, eocd + 10);

        // ZIP64 locator sits immediately before EOCD when 32-bit/16-bit fields overflow
        if (cdOff == 0xFFFFFFFFL || cdSize == 0xFFFFFFFFL
                || entriesDisk == 0xFFFF || entriesTotal == 0xFFFF) {
            if (eocd >= 20 && tail[eocd - 20] == 'P' && tail[eocd - 19] == 'K'
                    && tail[eocd - 18] == 6 && tail[eocd - 17] == 7) {
                long eocd64Off = u64(tail, eocd - 20 + 8);
                if (eocd64Off >= 0 && eocd64Off + 56 <= fileSize) {
                    byte[] eocd64 = new byte[56];
                    readFully(channel, eocd64Off, eocd64, 0, 56);
                    if (eocd64[0] == 'P' && eocd64[1] == 'K'
                            && eocd64[2] == 6 && eocd64[3] == 6) {
                        cdSize = u64(eocd64, 40);
                        cdOff = u64(eocd64, 48);
                    }
                }
            }
        }

        if (cdSize <= 0 || cdSize > MAX_CD_SIZE || cdOff < 0 || cdOff + cdSize > fileSize) {
            throw new IOException("Invalid ZIP Central Directory bounds");
        }

        byte[] cd = new byte[(int) cdSize];
        readFully(channel, cdOff, cd, 0, cd.length);

        String[] exts = GalleryProvider2.SUPPORT_IMAGE_EXTENSIONS;
        int pos = 0;
        while (pos + 46 <= cd.length) {
            if (cd[pos] != 'P' || cd[pos + 1] != 'K' || cd[pos + 2] != 1 || cd[pos + 3] != 2) {
                break;
            }
            int gpFlag = u16(cd, pos + 8);
            int method = u16(cd, pos + 10);
            long compSize = u32(cd, pos + 20);
            long uncompSize = u32(cd, pos + 24);
            int nameLen = u16(cd, pos + 28);
            int extraLen = u16(cd, pos + 30);
            int commentLen = u16(cd, pos + 32);
            long localOff = u32(cd, pos + 42);

            int nameOff = pos + 46;
            int extraOff = nameOff + nameLen;
            int next = extraOff + extraLen + commentLen;
            if (next > cd.length || nameOff + nameLen > cd.length) {
                break;
            }

            if ((compSize == 0xFFFFFFFFL || uncompSize == 0xFFFFFFFFL || localOff == 0xFFFFFFFFL)
                    && extraLen >= 4) {
                int ex = 0;
                while (ex + 4 <= extraLen) {
                    int tag = u16(cd, extraOff + ex);
                    int sz = u16(cd, extraOff + ex + 2);
                    if (ex + 4 + sz > extraLen) {
                        break;
                    }
                    if (tag == 0x0001) {
                        int o = ex + 4;
                        if (uncompSize == 0xFFFFFFFFL && o + 8 <= ex + 4 + sz) {
                            uncompSize = u64(cd, extraOff + o);
                            o += 8;
                        }
                        if (compSize == 0xFFFFFFFFL && o + 8 <= ex + 4 + sz) {
                            compSize = u64(cd, extraOff + o);
                            o += 8;
                        }
                        if (localOff == 0xFFFFFFFFL && o + 8 <= ex + 4 + sz) {
                            localOff = u64(cd, extraOff + o);
                        }
                        break;
                    }
                    ex += 4 + sz;
                }
            }

            boolean encrypted = (gpFlag & 1) != 0;
            String name = new String(cd, nameOff, nameLen, StandardCharsets.UTF_8);
            boolean isDir = nameLen > 0 && name.endsWith("/");
            if (!encrypted && !isDir && (method == METHOD_STORED || method == METHOD_DEFLATED)) {
                recordEntry(name, new EntryHandle(localOff, compSize, uncompSize, method), exts);
            }
            pos = next;
        }
    }

    private void recordEntry(@NonNull String name, @NonNull EntryHandle handle, @NonNull String[] exts) {
        String lower = name.toLowerCase(Locale.US);
        boolean validExt = false;
        for (String ext : exts) {
            if (lower.endsWith(ext.toLowerCase(Locale.US))) {
                validExt = true;
                break;
            }
        }
        if (!validExt) {
            return;
        }

        if (mFirstImage == null) {
            mFirstImage = handle;
        }

        mExactLowerMap.putIfAbsent(lower, handle);

        int slash = Math.max(lower.lastIndexOf('/'), lower.lastIndexOf('\\'));
        String baseLower = slash >= 0 ? lower.substring(slash + 1) : lower;
        if (slash >= 0) {
            mBasenameLowerMap.putIfAbsent(baseLower, handle);
        }

        int lastDot = baseLower.lastIndexOf('.');
        String stem = lastDot > 0 ? baseLower.substring(0, lastDot) : baseLower;
        int parsed = parseNonNegativeInt(stem);
        if (parsed >= 0) {
            mStrippedNumericMap.putIfAbsent(parsed, handle);
            if (!stem.startsWith("0")) {
                mUnpaddedNumericMap.putIfAbsent(parsed, handle);
            }
        }
    }

    private static int parseNonNegativeInt(@NonNull String s) {
        int len = s.length();
        if (len == 0 || len > 10) {
            return -1;
        }
        long val = 0;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            val = val * 10 + (c - '0');
            if (val > Integer.MAX_VALUE) {
                return -1;
            }
        }
        return (int) val;
    }

    @Nullable
    public EntryHandle findEntry(int index, int targetIndex, @NonNull String[] exts) {
        EntryHandle entry = findEntryForIndex(targetIndex, exts, index == 0 && targetIndex == 0);
        if (entry != null) {
            return entry;
        }
        if (targetIndex != index) {
            return findEntryForIndex(index, exts, false);
        }
        return null;
    }

    @Nullable
    private EntryHandle findEntryForIndex(int targetIdx, @NonNull String[] exts,
                                          boolean allowFirstImageFallback) {
        if (targetIdx < 0) {
            return allowFirstImageFallback ? mFirstImage : null;
        }
        String prefix = String.format(Locale.US, "%08d", targetIdx + 1);
        for (String ext : exts) {
            String key = (prefix + ext).toLowerCase(Locale.US);
            EntryHandle exact = mExactLowerMap.get(key);
            if (exact != null) {
                return exact;
            }
        }
        for (String ext : exts) {
            String key = (prefix + ext).toLowerCase(Locale.US);
            EntryHandle baseMatch = mBasenameLowerMap.get(key);
            if (baseMatch != null) {
                return baseMatch;
            }
        }
        EntryHandle byStripped = mStrippedNumericMap.get(targetIdx + 1);
        if (byStripped != null) {
            return byStripped;
        }
        EntryHandle byOneIndexed = mUnpaddedNumericMap.get(targetIdx + 2);
        if (byOneIndexed != null) {
            return byOneIndexed;
        }
        return allowFirstImageFallback ? mFirstImage : null;
    }

    @NonNull
    public InputStream openInputStream(@NonNull EntryHandle handle) throws IOException {
        InputStream stream;
        if (mZipFile != null && handle.zipEntry != null) {
            stream = mZipFile.getInputStream(handle.zipEntry);
        } else {
            if (mChannel == null || handle.localHeaderOffset < 0 || handle.localHeaderOffset + 30 > mFileSize) {
                throw new IOException("Invalid CBZ entry handle");
            }
            byte[] lh = new byte[30];
            readFully(mChannel, handle.localHeaderOffset, lh, 0, 30);
            if (lh[0] != 'P' || lh[1] != 'K' || lh[2] != 3 || lh[3] != 4) {
                throw new IOException("Invalid ZIP local header signature");
            }
            int nameLen = u16(lh, 26);
            int extraLen = u16(lh, 28);
            long dataOff = handle.localHeaderOffset + 30L + nameLen + extraLen;
            long csz = handle.compressedSize;
            if (dataOff < 0 || csz < 0 || dataOff + csz > mFileSize) {
                throw new IOException("Invalid ZIP member data range");
            }
            InputStream raw = new ChannelSliceInputStream(mChannel, dataOff, csz);
            if (handle.method == METHOD_STORED) {
                stream = raw;
            } else if (handle.method == METHOD_DEFLATED) {
                stream = new RawInflaterInputStream(raw);
            } else {
                throw new IOException("Unsupported ZIP compression method: " + handle.method);
            }
        }
        if (handle.uncompressedSize > 0 && handle.uncompressedSize <= Integer.MAX_VALUE) {
            return new SizedInputStream(stream, handle.uncompressedSize);
        }
        return stream;
    }

    @Override
    public void close() {
        if (mZipFile != null) {
            closeQuietly(mZipFile);
        }
        if (mChannelOwner != null) {
            closeQuietly(mChannelOwner);
        }
    }

    private static void readFully(@NonNull FileChannel channel, long pos, @NonNull byte[] dst, int off, int len)
            throws IOException {
        ByteBuffer buf = ByteBuffer.wrap(dst, off, len);
        long cursor = pos;
        while (buf.hasRemaining()) {
            int n = channel.read(buf, cursor);
            if (n < 0) {
                throw new EOFException("Unexpected EOF while reading ZIP");
            }
            cursor += n;
        }
    }

    private static int u16(@NonNull byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long u32(@NonNull byte[] b, int off) {
        return (b[off] & 0xFFL)
                | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16)
                | ((b[off + 3] & 0xFFL) << 24);
    }

    private static long u64(@NonNull byte[] b, int off) {
        return u32(b, off) | (u32(b, off + 4) << 32);
    }

    private static void closeQuietly(@Nullable Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Thread-safe positional InputStream over a bounded FileChannel range.
     */
    private static final class ChannelSliceInputStream extends InputStream {
        private final FileChannel mChannel;
        private final long mEnd;
        private long mPos;

        ChannelSliceInputStream(@NonNull FileChannel channel, long offset, long length) {
            mChannel = channel;
            mPos = offset;
            mEnd = offset + length;
        }

        @Override
        public int available() {
            long rem = mEnd - mPos;
            return rem > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(0L, rem);
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n == 1 ? (one[0] & 0xFF) : -1;
        }

        @Override
        public int read(@NonNull byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            long rem = mEnd - mPos;
            if (rem <= 0) {
                return -1;
            }
            int toRead = (int) Math.min(len, rem);
            ByteBuffer buf = ByteBuffer.wrap(b, off, toRead);
            int n = mChannel.read(buf, mPos);
            if (n > 0) {
                mPos += n;
            }
            return n;
        }
    }

    private static final class RawInflaterInputStream extends InflaterInputStream {
        private final Inflater mOwnedInflater;

        RawInflaterInputStream(@NonNull InputStream in) {
            this(in, new Inflater(true));
        }

        private RawInflaterInputStream(@NonNull InputStream in, @NonNull Inflater inflater) {
            super(in, inflater, 16384);
            mOwnedInflater = inflater;
        }

        @Override
        public void close() throws IOException {
            try {
                super.close();
            } finally {
                mOwnedInflater.end();
            }
        }
    }
}
