package com.hippo.ehviewer.download;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.hippo.beerbelly.SimpleDiskCache;
import com.hippo.ehviewer.EhApplication;
import com.hippo.ehviewer.client.EhCacheKeyFactory;
import com.hippo.ehviewer.client.EhEngine;
import com.hippo.ehviewer.client.EhRequestBuilder;
import com.hippo.ehviewer.client.EhUrl;
import com.hippo.ehviewer.client.data.GalleryInfo;
import com.hippo.ehviewer.dao.DownloadInfo;
import com.hippo.ehviewer.gallery.GalleryProvider2;
import com.hippo.ehviewer.spider.SpiderDen;
import com.hippo.ehviewer.spider.SpiderQueen;
import com.hippo.ehviewer.util.CbzUtils;
import com.hippo.lib.image.Image;
import com.hippo.lib.yorozuya.IOUtils;
import com.hippo.lib.yorozuya.StringUtils;
import com.hippo.streampipe.InputStreamPipe;
import com.hippo.unifile.UniFile;
import com.hippo.util.ExceptionUtils;
import com.hippo.util.IoThreadPoolExecutor;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

public final class DownloadGalleryMetaHelper {

    private static final String TAG = DownloadGalleryMetaHelper.class.getSimpleName();
    private static final String THUMB_FILENAME = ".thumb";
    private static final int MAX_NETWORK_ATTEMPTS = 2;
    private static final long RETRY_DELAY_MS = 250L;
    private static final long MAX_THUMB_BYTES = 20L * 1024L * 1024L;
    private static final int MAX_FALLBACK_THUMB_DIM = 480;
    private static final long THUMB_VERIFY_COOLDOWN_MS = 60_000L;
    private static final ConcurrentHashMap<Long, Object> THUMB_WRITE_LOCKS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, Long> VERIFIED_LOCAL_THUMB_TIMESTAMPS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, Boolean> IN_FLIGHT_REPAIR_GIDS = new ConcurrentHashMap<>();

    private interface InputStreamOpener {
        @Nullable
        InputStream open() throws IOException;
    }

    private DownloadGalleryMetaHelper() {
    }

    @NonNull
    public static Object getThumbWriteLock(long gid) {
        Object lock = THUMB_WRITE_LOCKS.get(gid);
        if (lock != null) {
            return lock;
        }
        Object created = new Object();
        Object existing = THUMB_WRITE_LOCKS.putIfAbsent(gid, created);
        return existing != null ? existing : created;
    }

    /**
     * 获取下载目录时间戳，优先尝试目录创建时间，不可用时回退最后修改时间，再回退任务时间。
     */
    public static long getGalleryDirectoryTimestamp(@NonNull DownloadInfo info) {
        UniFile downloadDir = SpiderDen.getGalleryDownloadDir(info);
        long time = getDirectoryCreationTime(downloadDir);
        if (time > 0) {
            return time;
        }
        time = getDirectoryLastModifiedTime(downloadDir);
        if (time > 0) {
            return time;
        }
        return Math.max(info.time, 0L);
    }

    private static long getDirectoryCreationTime(UniFile downloadDir) {
        if (downloadDir == null || !downloadDir.exists() || !downloadDir.isDirectory()) {
            return -1L;
        }

        try {
            Uri uri = downloadDir.getUri();
            if (uri != null && "file".equalsIgnoreCase(uri.getScheme()) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                String path = uri.getPath();
                if (path != null) {
                    BasicFileAttributes attrs = Files.readAttributes(new File(path).toPath(), BasicFileAttributes.class);
                    if (attrs.creationTime() != null) {
                        long creation = attrs.creationTime().toMillis();
                        if (creation > 0) {
                            return creation;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        return -1L;
    }

    private static long getDirectoryLastModifiedTime(UniFile downloadDir) {
        if (downloadDir == null || !downloadDir.exists() || !downloadDir.isDirectory()) {
            return -1L;
        }
        try {
            return downloadDir.lastModified();
        } catch (Exception ignored) {
            return -1L;
        }
    }

    /**
     * 下载完成后确认 .thumb 是否存在且为有效图片；缺失或损坏时依次尝试：
     * 1) Conaco 磁盘缓存；2) 原始/修正 thumb URL（含重试）；3) API 刷新 thumb URL；4) 本地首图/CBZ 首图兜底生成。
     *
     * @return true 表示本次新创建或修复了 .thumb 文件；false 表示原本已有效或补全失败
     */
    public static boolean ensureGalleryThumb(@NonNull Context context, @NonNull DownloadInfo info) {
        synchronized (getThumbWriteLock(info.gid)) {
            UniFile dir = SpiderDen.getGalleryDownloadDir(info);
            if (dir == null || !dir.isDirectory()) {
                return false;
            }

            UniFile existing = findThumbFile(dir);
            if (isValidThumbFile(existing)) {
                return false;
            }

            byte[] data = readThumbFromDiskCache(context, info.gid);
            boolean fromNetwork = false;
            if (data == null) {
                data = downloadThumbWithFallbacks(context, info);
                fromNetwork = (data != null);
            }
            if (data == null) {
                data = generateThumbFromLocalFirstPage(dir, info);
            }
            if (!isValidImageBytes(data)) {
                return false;
            }

            if (!writeThumbFile(dir, existing, data, info.gid)) {
                return false;
            }

            if (fromNetwork) {
                putThumbToDiskCache(context, info.gid, data);
            }
            markThumbVerified(info.gid);
            return true;
        }
    }

    /**
     * 标记某 gid 的本地 .thumb 刚刚已校验有效，避免列表滚动时重复检查磁盘。
     */
    public static void markThumbVerified(long gid) {
        if (gid > 0) {
            VERIFIED_LOCAL_THUMB_TIMESTAMPS.put(gid, System.currentTimeMillis());
        }
    }

    /**
     * 当本地 .thumb 被删除或更新清理时，失效校验缓存，确保下次能立即检查修复。
     */
    public static void invalidateThumbVerification(long gid) {
        if (gid > 0) {
            VERIFIED_LOCAL_THUMB_TIMESTAMPS.remove(gid);
        }
    }

    /**
     * 当下载列表通过内存缓存直接展示出封面时，在后台检查本地 .thumb；
     * 若缺失或损坏，则优先从磁盘缓存/已加载位图/网络/本地首图补全并替换本地 .thumb。
     */
    public static void repairLocalThumbOnMemoryHitAsync(@NonNull Context context,
                                                        @NonNull DownloadInfo info,
                                                        @Nullable Image loadedImage) {
        if (info.gid <= 0 || info.archiveUri != null) {
            return;
        }
        Long lastVerified = VERIFIED_LOCAL_THUMB_TIMESTAMPS.get(info.gid);
        if (lastVerified != null && System.currentTimeMillis() - lastVerified < THUMB_VERIFY_COOLDOWN_MS) {
            return;
        }
        if (IN_FLIGHT_REPAIR_GIDS.putIfAbsent(info.gid, Boolean.TRUE) != null) {
            return;
        }
        final Context appContext = context.getApplicationContext();
        final Image obtainedImage = (loadedImage != null && loadedImage.obtain()) ? loadedImage : null;
        try {
            IoThreadPoolExecutor.getInstance().execute(() -> {
                try {
                    repairLocalThumbIfNeeded(appContext, info, obtainedImage);
                } catch (Throwable t) {
                    ExceptionUtils.throwIfFatal(t);
                    Log.w(TAG, "Failed to repair local .thumb on memory hit, gid=" + info.gid, t);
                } finally {
                    IN_FLIGHT_REPAIR_GIDS.remove(info.gid);
                    if (obtainedImage != null) {
                        obtainedImage.release();
                    }
                }
            });
        } catch (Throwable t) {
            IN_FLIGHT_REPAIR_GIDS.remove(info.gid);
            if (obtainedImage != null) {
                obtainedImage.release();
            }
            ExceptionUtils.throwIfFatal(t);
        }
    }

    @VisibleForTesting
    static boolean repairLocalThumbIfNeeded(@NonNull Context context,
                                            @NonNull DownloadInfo info,
                                            @Nullable Image obtainedImage) {
        synchronized (getThumbWriteLock(info.gid)) {
            UniFile dir = SpiderDen.getExistingGalleryDownloadDir(info);
            if (dir == null || !dir.isDirectory()) {
                return false;
            }

            UniFile existing = findThumbFile(dir);
            if (isValidThumbFile(existing)) {
                markThumbVerified(info.gid);
                return false;
            }

            byte[] data = readThumbFromDiskCache(context, info.gid);
            boolean shouldCacheToDisk = false;
            if (data == null) {
                data = encodeFromLoadedImage(obtainedImage);
                shouldCacheToDisk = (data != null);
            }
            if (data == null) {
                data = downloadThumbWithFallbacks(context, info);
                shouldCacheToDisk = (data != null);
            }
            if (data == null) {
                data = generateThumbFromLocalFirstPage(dir, info);
            }
            if (!isValidImageBytes(data)) {
                return false;
            }

            if (!writeThumbFile(dir, existing, data, info.gid)) {
                return false;
            }
            if (shouldCacheToDisk) {
                putThumbToDiskCache(context, info.gid, data);
            }
            markThumbVerified(info.gid);
            return true;
        }
    }

    @Nullable
    private static byte[] encodeFromLoadedImage(@Nullable Image image) {
        if (image == null || image.isRecycled()) {
            return null;
        }
        Drawable drawable;
        try {
            drawable = image.getDrawable();
        } catch (Throwable t) {
            ExceptionUtils.throwIfFatal(t);
            return null;
        }
        try {
            if (!(drawable instanceof BitmapDrawable)) {
                return null;
            }
            Bitmap bmp = ((BitmapDrawable) drawable).getBitmap();
            if (bmp == null || bmp.isRecycled()) {
                return null;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bmp.getConfig() == Bitmap.Config.HARDWARE) {
                return null;
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)) {
                return null;
            }
            byte[] bytes = baos.toByteArray();
            return isValidImageBytes(bytes) ? bytes : null;
        } catch (Throwable t) {
            ExceptionUtils.throwIfFatal(t);
            return null;
        } finally {
            image.release();
        }
    }

    @Nullable
    public static UniFile findThumbFile(@NonNull UniFile dir) {
        UniFile direct = dir.findFile(THUMB_FILENAME);
        if (direct != null) {
            return direct;
        }
        try {
            UniFile[] files = dir.listFiles();
            if (files != null) {
                for (UniFile f : files) {
                    if (f != null && THUMB_FILENAME.equals(f.getName())) {
                        return f;
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        return null;
    }

    public static boolean writeThumbFile(@NonNull UniFile dir, @Nullable UniFile existing,
                                         @NonNull byte[] data, long gid) {
        if (existing != null && existing.exists()) {
            try {
                existing.delete();
            } catch (Throwable ignore) {
            }
        }
        UniFile thumbFile = dir.createFile(THUMB_FILENAME);
        if (thumbFile == null) {
            return false;
        }
        OutputStream os = null;
        boolean written = false;
        try {
            os = thumbFile.openOutputStream();
            if (os != null) {
                os.write(data);
                os.flush();
                written = true;
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to write .thumb on download finish, gid=" + gid, e);
        } finally {
            IOUtils.closeQuietly(os);
        }
        if (!written || thumbFile.length() <= 0L) {
            try {
                thumbFile.delete();
            } catch (Throwable ignore) {
            }
            return false;
        }
        return true;
    }

    @Nullable
    private static byte[] readThumbFromDiskCache(@NonNull Context context, long gid) {
        byte[] bytes = readThumbEntryFromCache(
                EhApplication.getThumbConaco(context).getBeerBelly().getDiskCache(),
                EhCacheKeyFactory.getThumbKey(gid),
                gid
        );
        if (bytes != null) {
            return bytes;
        }
        return readThumbEntryFromCache(
                EhApplication.getConaco(context).getBeerBelly().getDiskCache(),
                EhCacheKeyFactory.getLegacyThumbKey(gid),
                gid
        );
    }

    @Nullable
    private static byte[] readThumbEntryFromCache(@Nullable SimpleDiskCache diskCache,
                                                  @Nullable String key,
                                                  long gid) {
        try {
            if (key == null || diskCache == null) {
                return null;
            }
            InputStreamPipe pipe = diskCache.getInputStreamPipe(key);
            if (pipe == null) {
                return null;
            }
            byte[] bytes;
            try {
                pipe.obtain();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                IOUtils.copy(pipe.open(), baos);
                bytes = baos.toByteArray();
            } finally {
                pipe.close();
                pipe.release();
            }
            if (!isValidImageBytes(bytes)) {
                diskCache.remove(key);
                return null;
            }
            return bytes;
        } catch (Exception e) {
            Log.w(TAG, "Failed to read thumb from disk cache, gid=" + gid, e);
            return null;
        }
    }

    private static void putThumbToDiskCache(@NonNull Context context, long gid, @NonNull byte[] data) {
        try {
            String key = EhCacheKeyFactory.getThumbKey(gid);
            SimpleDiskCache diskCache = EhApplication.getThumbConaco(context).getBeerBelly().getDiskCache();
            if (key != null && diskCache != null) {
                diskCache.put(key, new ByteArrayInputStream(data));
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to cache .thumb to disk cache, gid=" + gid, e);
        }
    }

    @Nullable
    private static byte[] downloadThumbWithFallbacks(@NonNull Context context, @NonNull DownloadInfo info) {
        Set<String> tried = new LinkedHashSet<>();
        byte[] data = tryDownloadFromCandidateUrls(context, buildCandidateThumbUrls(info.thumb), tried);
        if (data != null) {
            return data;
        }

        if (info.gid > 0 && !TextUtils.isEmpty(info.token)) {
            String freshThumb = fetchFreshThumbUrlFromApi(context, info.gid, info.token);
            if (isHttpUrl(freshThumb)) {
                data = tryDownloadFromCandidateUrls(context, buildCandidateThumbUrls(freshThumb), tried);
                if (data != null) {
                    info.thumb = freshThumb;
                    return data;
                }
            }
        }
        return null;
    }

    @Nullable
    private static byte[] tryDownloadFromCandidateUrls(@NonNull Context context, @NonNull List<String> candidates,
                                                       @NonNull Set<String> tried) {
        for (String url : candidates) {
            if (!tried.add(url)) {
                continue;
            }
            byte[] data = downloadThumbFromNetworkWithRetry(context, url);
            if (data != null) {
                return data;
            }
        }
        return null;
    }

    @Nullable
    private static String fetchFreshThumbUrlFromApi(@NonNull Context context, long gid, @NonNull String token) {
        try {
            GalleryInfo reqGi = new GalleryInfo();
            reqGi.gid = gid;
            reqGi.token = token;
            EhEngine.fillGalleryListByApi(
                    null,
                    EhApplication.getOkHttpClient(context),
                    Collections.singletonList(reqGi),
                    EhUrl.getReferer()
            );
            return reqGi.thumb;
        } catch (Throwable t) {
            ExceptionUtils.throwIfFatal(t);
            Log.w(TAG, "Failed to refresh thumb URL via API, gid=" + gid, t);
            return null;
        }
    }

    @Nullable
    private static byte[] downloadThumbFromNetworkWithRetry(@NonNull Context context, @NonNull String thumbUrl) {
        for (int attempt = 0; attempt < MAX_NETWORK_ATTEMPTS; attempt++) {
            boolean retryableFailure = false;
            try {
                Request request = new EhRequestBuilder(thumbUrl, refererForThumb(thumbUrl))
                        .header("Cache-Control", "no-cache")
                        .header("Pragma", "no-cache")
                        .header("Sec-Fetch-Dest", "image")
                        .header("Sec-Fetch-Mode", "no-cors")
                        .header("Sec-Fetch-Site", "cross-site")
                        .build();
                try (Response response = EhApplication.getOkHttpClient(context).newCall(request).execute()) {
                    int code = response.code();
                    if (!response.isSuccessful()) {
                        retryableFailure = (code >= 500 || code == 429);
                    } else {
                        ResponseBody body = response.body();
                        if (body != null && isAcceptableThumbBody(body)) {
                            byte[] bytes = body.bytes();
                            if (isValidImageBytes(bytes)) {
                                return bytes;
                            }
                        }
                    }
                }
            } catch (Exception e) {
                retryableFailure = true;
                Log.w(TAG, "Failed to download .thumb from network (attempt " + (attempt + 1) + "): " + thumbUrl, e);
            }
            if (!retryableFailure || attempt + 1 >= MAX_NETWORK_ATTEMPTS) {
                break;
            }
            try {
                Thread.sleep(RETRY_DELAY_MS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return null;
    }

    private static boolean isAcceptableThumbBody(@NonNull ResponseBody body) {
        long contentLength = body.contentLength();
        if (contentLength > MAX_THUMB_BYTES) {
            return false;
        }
        MediaType contentType = body.contentType();
        if (contentType == null) {
            return true;
        }
        String type = contentType.type();
        if ("image".equalsIgnoreCase(type)) {
            return true;
        }
        if ("application".equalsIgnoreCase(type)) {
            String subtype = contentType.subtype();
            return subtype != null && subtype.toLowerCase(Locale.US).contains("octet-stream");
        }
        return false;
    }

    @Nullable
    private static byte[] generateThumbFromLocalFirstPage(@NonNull UniFile dir, @NonNull DownloadInfo info) {
        UniFile firstFile = findFirstLocalImageFile(dir);
        if (firstFile != null) {
            byte[] encoded = encodeScaledThumbFromStream(firstFile::openInputStream);
            if (encoded != null) {
                return encoded;
            }
        }
        UniFile cbz = CbzUtils.findCbzFile(dir);
        if (cbz != null) {
            SpiderDen spiderDen = new SpiderDen(info);
            spiderDen.setMode(SpiderQueen.MODE_READ);
            InputStreamPipe pipe = spiderDen.openDownloadInputStreamPipe(0);
            if (pipe != null) {
                try {
                    pipe.obtain();
                    return encodeScaledThumbFromStream(pipe::open);
                } catch (Exception e) {
                    Log.w(TAG, "Failed to generate .thumb from CBZ first page, gid=" + info.gid, e);
                } finally {
                    pipe.close();
                    pipe.release();
                    spiderDen.closeCbzZipFile();
                }
            } else {
                spiderDen.closeCbzZipFile();
            }
        }
        return null;
    }

    @Nullable
    private static UniFile findFirstLocalImageFile(@NonNull UniFile dir) {
        UniFile indexed = SpiderDen.findImageFile(dir, 0);
        if (indexed != null && indexed.isFile() && indexed.length() > 0L) {
            return indexed;
        }
        try {
            UniFile[] files = dir.listFiles();
            if (files == null) {
                return null;
            }
            UniFile best = null;
            String bestName = null;
            for (UniFile f : files) {
                if (f == null || !f.isFile() || f.length() <= 0L) {
                    continue;
                }
                String name = f.getName();
                if (name == null || name.startsWith(".")) {
                    continue;
                }
                String lower = name.toLowerCase(Locale.US);
                if (!StringUtils.endsWith(lower, GalleryProvider2.SUPPORT_IMAGE_EXTENSIONS)) {
                    continue;
                }
                if (bestName == null || name.compareToIgnoreCase(bestName) < 0) {
                    best = f;
                    bestName = name;
                }
            }
            return best;
        } catch (Throwable ignore) {
            return null;
        }
    }

    @Nullable
    private static byte[] encodeScaledThumbFromStream(@NonNull InputStreamOpener opener) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        InputStream boundsIs = null;
        try {
            boundsIs = opener.open();
            if (boundsIs == null) {
                return null;
            }
            BitmapFactory.decodeStream(boundsIs, null, bounds);
        } catch (Exception e) {
            return null;
        } finally {
            IOUtils.closeQuietly(boundsIs);
        }

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }

        BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
        decodeOpts.inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, MAX_FALLBACK_THUMB_DIM);
        decodeOpts.inPreferredConfig = Bitmap.Config.RGB_565;

        Bitmap decoded = null;
        Bitmap scaled = null;
        InputStream decodeIs = null;
        try {
            decodeIs = opener.open();
            if (decodeIs == null) {
                return null;
            }
            decoded = BitmapFactory.decodeStream(decodeIs, null, decodeOpts);
            if (decoded == null) {
                return null;
            }
            int w = decoded.getWidth();
            int h = decoded.getHeight();
            int maxSide = Math.max(w, h);
            Bitmap output = decoded;
            if (maxSide > MAX_FALLBACK_THUMB_DIM) {
                float ratio = MAX_FALLBACK_THUMB_DIM / (float) maxSide;
                int dstW = Math.max(1, Math.round(w * ratio));
                int dstH = Math.max(1, Math.round(h * ratio));
                scaled = Bitmap.createScaledBitmap(decoded, dstW, dstH, true);
                output = scaled;
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            if (!output.compress(Bitmap.CompressFormat.JPEG, 88, baos)) {
                return null;
            }
            byte[] result = baos.toByteArray();
            return isValidImageBytes(result) ? result : null;
        } catch (Throwable t) {
            ExceptionUtils.throwIfFatal(t);
            return null;
        } finally {
            IOUtils.closeQuietly(decodeIs);
            if (scaled != null && scaled != decoded) {
                scaled.recycle();
            }
            if (decoded != null) {
                decoded.recycle();
            }
        }
    }

    private static int computeInSampleSize(int width, int height, int maxDim) {
        int sampleSize = 1;
        int maxSide = Math.max(width, height);
        while (maxSide / (sampleSize * 2) >= maxDim) {
            sampleSize *= 2;
        }
        return sampleSize;
    }

    @VisibleForTesting
    @NonNull
    static List<String> buildCandidateThumbUrls(@Nullable String thumbUrl) {
        String fixed = null;
        if (isHttpUrl(thumbUrl)) {
            try {
                fixed = EhUrl.getFixedPreviewThumbUrl(thumbUrl);
            } catch (Throwable t) {
                ExceptionUtils.throwIfFatal(t);
            }
        }
        return buildCandidateThumbUrls(thumbUrl, fixed);
    }

    @VisibleForTesting
    @NonNull
    static List<String> buildCandidateThumbUrls(@Nullable String thumbUrl, @Nullable String fixedThumbUrl) {
        List<String> urls = new ArrayList<>(2);
        if (isHttpUrl(thumbUrl)) {
            urls.add(thumbUrl);
            if (isHttpUrl(fixedThumbUrl) && !fixedThumbUrl.equals(thumbUrl)) {
                urls.add(fixedThumbUrl);
            }
        }
        return urls;
    }

    @VisibleForTesting
    @NonNull
    static String refererForThumb(@Nullable String url) {
        if (url != null) {
            HttpUrl parsed = HttpUrl.parse(url);
            if (parsed != null) {
                String host = parsed.host().toLowerCase(Locale.US);
                if (host.equals(EhUrl.DOMAIN_EX) || host.endsWith("." + EhUrl.DOMAIN_EX)) {
                    return EhUrl.HOST_EX;
                }
                if (host.equals(EhUrl.DOMAIN_E) || host.endsWith("." + EhUrl.DOMAIN_E)) {
                    return EhUrl.HOST_E;
                }
            }
        }
        return EhUrl.getHost();
    }

    private static boolean isHttpUrl(@Nullable String url) {
        return url != null && (url.startsWith("http://") || url.startsWith("https://"));
    }

    public static boolean isValidThumbFile(@Nullable UniFile file) {
        if (file == null || !file.isFile() || file.length() <= 0L) {
            return false;
        }
        InputStream headIs = null;
        try {
            headIs = file.openInputStream();
            if (headIs == null) {
                return false;
            }
            byte[] head = new byte[16];
            int read = 0;
            while (read < head.length) {
                int n = headIs.read(head, read, head.length - read);
                if (n <= 0) {
                    break;
                }
                read += n;
            }
            if (!hasValidImageSignature(head, read)) {
                return false;
            }
        } catch (Exception e) {
            return false;
        } finally {
            IOUtils.closeQuietly(headIs);
        }

        InputStream decodeIs = null;
        try {
            decodeIs = file.openInputStream();
            if (decodeIs == null) {
                return false;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(decodeIs, null, opts);
            return opts.outWidth >= 0 && opts.outHeight >= 0
                    && (opts.outMimeType == null || (opts.outWidth > 0 && opts.outHeight > 0));
        } catch (Exception e) {
            return false;
        } finally {
            IOUtils.closeQuietly(decodeIs);
        }
    }

    public static boolean isValidImageBytes(@Nullable byte[] data) {
        if (data == null || !hasValidImageSignature(data, data.length)) {
            return false;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        return opts.outWidth >= 0 && opts.outHeight >= 0
                && (opts.outMimeType == null || (opts.outWidth > 0 && opts.outHeight > 0));
    }

    private static boolean hasValidImageSignature(@Nullable byte[] data, int len) {
        if (data == null || len < 12) {
            return false;
        }
        // JPEG: FF D8 FF
        if ((data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF) {
            return true;
        }
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if ((data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G') {
            return true;
        }
        // GIF: GIF8
        if (data[0] == 'G' && data[1] == 'I' && data[2] == 'F' && data[3] == '8') {
            return true;
        }
        // WebP: RIFF....WEBP
        if (data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            return true;
        }
        // BMP: BM
        if (data[0] == 'B' && data[1] == 'M') {
            return true;
        }
        // AVIF / HEIF: ....ftyp
        return data[4] == 'f' && data[5] == 't' && data[6] == 'y' && data[7] == 'p';
    }
}
