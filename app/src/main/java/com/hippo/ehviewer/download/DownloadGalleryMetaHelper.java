package com.hippo.ehviewer.download;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;

import com.hippo.beerbelly.SimpleDiskCache;
import com.hippo.ehviewer.EhApplication;
import com.hippo.ehviewer.client.EhCacheKeyFactory;
import com.hippo.ehviewer.client.EhRequestBuilder;
import com.hippo.ehviewer.client.EhUrl;
import com.hippo.ehviewer.dao.DownloadInfo;
import com.hippo.ehviewer.spider.SpiderDen;
import com.hippo.lib.yorozuya.IOUtils;
import com.hippo.streampipe.InputStreamPipe;
import com.hippo.unifile.UniFile;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

public final class DownloadGalleryMetaHelper {

    private static final String TAG = DownloadGalleryMetaHelper.class.getSimpleName();

    private DownloadGalleryMetaHelper() {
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
     * 下载完成后确认 .thumb 是否存在且非空；缺失时优先从磁盘缓存拷贝，其次按 thumb URL 下载补全。
     */
    public static void ensureGalleryThumb(@NonNull Context context, @NonNull DownloadInfo info) {
        UniFile dir = SpiderDen.getGalleryDownloadDir(info);
        if (dir == null || !dir.isDirectory()) {
            return;
        }

        UniFile existing = dir.findFile(".thumb");
        if (existing != null && existing.isFile() && existing.length() > 0) {
            return;
        }

        byte[] data = readThumbFromDiskCache(context, info.gid);
        if (data == null || data.length == 0) {
            data = downloadThumbFromNetwork(context, info.thumb);
        }
        if (data == null || data.length == 0) {
            return;
        }

        UniFile thumbFile = dir.createFile(".thumb");
        if (thumbFile == null) {
            return;
        }
        OutputStream os = null;
        try {
            os = thumbFile.openOutputStream();
            if (os != null) {
                os.write(data);
                os.flush();
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to write .thumb on download finish, gid=" + info.gid, e);
        } finally {
            IOUtils.closeQuietly(os);
        }
    }

    private static byte[] readThumbFromDiskCache(@NonNull Context context, long gid) {
        try {
            String key = EhCacheKeyFactory.getThumbKey(gid);
            SimpleDiskCache diskCache = EhApplication.getConaco(context).getBeerBelly().getDiskCache();
            if (key == null || diskCache == null) {
                return null;
            }
            InputStreamPipe pipe = diskCache.getInputStreamPipe(key);
            if (pipe == null) {
                return null;
            }
            try {
                pipe.obtain();
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                IOUtils.copy(pipe.open(), baos);
                return baos.toByteArray();
            } finally {
                pipe.close();
                pipe.release();
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to read thumb from disk cache, gid=" + gid, e);
            return null;
        }
    }

    private static byte[] downloadThumbFromNetwork(@NonNull Context context, String thumbUrl) {
        if (thumbUrl == null || (!thumbUrl.startsWith("http://") && !thumbUrl.startsWith("https://"))) {
            return null;
        }
        try {
            Request request = new EhRequestBuilder(thumbUrl, EhUrl.getHost()).build();
            try (Response response = EhApplication.getOkHttpClient(context).newCall(request).execute()) {
                if (!response.isSuccessful()) {
                    return null;
                }
                ResponseBody body = response.body();
                if (body == null) {
                    return null;
                }
                MediaType contentType = body.contentType();
                if (contentType == null || !"image".equalsIgnoreCase(contentType.type())) {
                    return null;
                }
                return body.bytes();
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to download .thumb from network: " + thumbUrl, e);
            return null;
        }
    }
}
