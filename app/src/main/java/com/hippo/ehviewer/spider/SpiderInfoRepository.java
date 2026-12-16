package com.hippo.ehviewer.spider;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.collection.LruCache;

import com.hippo.ehviewer.client.data.GalleryInfo;
import com.hippo.ehviewer.smb.SmbFileHelper;
import com.hippo.ehviewer.spider.SpiderDen;
import com.hippo.ehviewer.spider.SpiderQueen;
import com.hippo.streampipe.InputStreamPipe;
import com.hippo.util.ExceptionUtils;
import com.hippo.unifile.UniFile;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Central repository for spider progress.
 * Layered strategy: memory -> DB -> local file -> SMB (async, 3s timeout).
 */
public class SpiderInfoRepository {

    private static final String SOURCE_DB = "DB";
    private static final String SOURCE_LOCAL = "LOCAL";
    private static final String SOURCE_SMB = "SMB";

    private final SpiderInfoStore database;
    private final LruCache<Long, SpiderInfo> memoryCache = new LruCache<>(200);
    private final ExecutorService smbExecutor = Executors.newFixedThreadPool(2);
    private final ConcurrentHashMap<Long, Future<SpiderInfo>> smbFutures = new ConcurrentHashMap<>();

    public SpiderInfoRepository(@NonNull Context context) {
        this(new SpiderInfoDatabase(context.getApplicationContext()));
    }

    SpiderInfoRepository(@NonNull SpiderInfoStore database) {
        this.database = database;
    }

    /**
     * Get spider info from DB only (fast, for initial list load).
     */
    @Nullable
    public SpiderInfo getFromDbOnly(long gid) {
        // Layer 1: memory cache
        SpiderInfo cached = memoryCache.get(gid);
        if (cached != null) {
            return cached;
        }

        // Layer 2: database
        SpiderInfo dbInfo = database.get(gid);
        if (dbInfo != null && dbInfo.pages > 0) {
            memoryCache.put(gid, dbInfo);
        }
        return dbInfo;
    }

    /**
     * Get spider info with full fallback (DB -> local -> SMB).
     */
    @Nullable
    public SpiderInfo get(@NonNull GalleryInfo info) {
        return get(info, true);
    }

    /**
     * Get spider info. allowSmb controls whether to attempt SMB.
     */
    @Nullable
    public SpiderInfo get(@NonNull GalleryInfo info, boolean allowSmb) {
        // Layer 1: memory cache
        SpiderInfo cached = memoryCache.get(info.gid);
        if (cached != null && cached.pages > 0) {
            return cached;
        }

        // Layer 2: database (prefer), but verify against local to avoid staleness
        SpiderInfo dbInfo = database.get(info.gid);
        if (dbInfo != null && dbInfo.pages > 0) {
            // Try local file: if it differs, prefer local and persist
            SpiderInfo localVerify = readFromLocal(info);
            if (localVerify != null &&
                    (localVerify.startPage != dbInfo.startPage || localVerify.pages != dbInfo.pages)) {
                if (localVerify.originalPages == null && dbInfo.originalPages != null
                        && localVerify.pages == dbInfo.originalPages.length) {
                    localVerify.originalPages = dbInfo.originalPages;
                }
                if (localVerify.pendingPages == null && dbInfo.pendingPages != null) {
                    localVerify.pendingPages = dbInfo.pendingPages;
                }
                save(localVerify, SOURCE_LOCAL);
                return localVerify;
            }
            memoryCache.put(info.gid, dbInfo);
            return dbInfo;
        }

        // Layer 3: local file
        SpiderInfo local = readFromLocal(info);
        if (local != null) {
            save(local, SOURCE_LOCAL);
            return local;
        }

        // Layer 4: SMB (async with timeout)
        if (allowSmb) {
            SpiderInfo smb = readFromSmbWithTimeout(info, 3, TimeUnit.SECONDS);
            if (smb != null) {
                save(smb, SOURCE_SMB);
                return smb;
            }
        }

        return null;
    }

    /**
     * Save spider info to memory + DB.
     */
    public void save(@NonNull SpiderInfo info, @NonNull String source) {
        SpiderInfo existing = memoryCache.get(info.gid);
        if (existing == null) {
            existing = database.get(info.gid);
        }
        if (existing != null) {
            if (info.originalPages == null && existing.originalPages != null
                    && info.pages == existing.originalPages.length) {
                info.originalPages = existing.originalPages;
            }
            if (info.pendingPages == null && existing.pendingPages != null) {
                info.pendingPages = existing.pendingPages;
            }
        }
        memoryCache.put(info.gid, info);
        database.upsert(info, source);
    }

    @Nullable
    public int[] getOriginalPages(long gid) {
        SpiderInfo info = getFromDbOnly(gid);
        if (info != null && info.originalPages != null && info.pages == info.originalPages.length) {
            return info.originalPages;
        }
        return null;
    }

    @Nullable
    public int[] getPendingPages(long gid) {
        SpiderInfo info = getFromDbOnly(gid);
        return info != null ? info.pendingPages : null;
    }

    public void savePendingPages(long gid, @Nullable String token, int pages, @NonNull int[] pendingPages) {
        SpiderInfo cached = memoryCache.get(gid);
        if (cached != null) {
            cached.pendingPages = pendingPages;
        }
        database.savePendingPages(gid, token, pages, pendingPages);
    }

    public void clearPendingPages(long gid) {
        SpiderInfo cached = memoryCache.get(gid);
        if (cached != null) {
            cached.pendingPages = null;
        }
        database.clearPendingPages(gid);
    }

    public void saveCompletedPageMappingInMemoryOnly(@NonNull SpiderInfo info, @NonNull int[] originalPages) {
        info.originalPages = originalPages;
        info.pendingPages = null;
        memoryCache.put(info.gid, info);
    }

    public void saveCompletedPageMapping(@NonNull SpiderInfo info, @NonNull int[] originalPages) {
        info.originalPages = originalPages;
        info.pendingPages = null;
        memoryCache.put(info.gid, info);
        database.saveCompletedPageMapping(info, originalPages);
    }

    public void clearPageMappings(long gid) {
        SpiderInfo cached = memoryCache.get(gid);
        if (cached != null) {
            cached.originalPages = null;
            cached.pendingPages = null;
        }
        database.clearPageMappings(gid);
    }

    /**
     * Invalidate (clear) cache for a specific gid.
     * Use this when you know the data has changed and needs to be reloaded.
     */
    public void invalidate(long gid) {
        memoryCache.remove(gid);
    }

    @NonNull
    public List<Long> getAllGids() {
        return database.getAllGids();
    }

    /**
     * Delete spider info from memory cache, DB, and SimpleDiskCache without touching local/SMB files.
     */
    public void removeRecord(long gid, @NonNull Context context) {
        removeRecord(gid, com.hippo.ehviewer.EhApplication.getSpiderInfoCache(context));
    }

    public void removeRecords(@NonNull Collection<Long> gids, @NonNull Context context) {
        if (gids.isEmpty()) {
            return;
        }
        com.hippo.beerbelly.SimpleDiskCache spiderInfoCache =
                com.hippo.ehviewer.EhApplication.getSpiderInfoCache(context);
        for (Long gid : gids) {
            if (gid != null && gid > 0) {
                removeRecord(gid, spiderInfoCache);
            }
        }
    }

    void removeRecord(long gid, @Nullable com.hippo.beerbelly.SimpleDiskCache spiderInfoCache) {
        memoryCache.remove(gid);
        database.delete(gid);
        if (spiderInfoCache != null) {
            spiderInfoCache.remove(Long.toString(gid));
        }
    }

    /**
     * Delete spider info from all layers: memory cache, DB, SimpleDiskCache, and local .ehviewer file.
     */
    public void delete(long gid, @NonNull Context context) {
        removeRecord(gid, context);
        // Also reset local .ehviewer file so progress doesn't come back on reload
        resetLocalFile(gid);
    }

    private void resetLocalFile(long gid) {
        try {
            GalleryInfo info = new GalleryInfo();
            info.gid = gid;
            UniFile dir = SpiderDen.getGalleryDownloadDir(info);
            if (dir != null && dir.isDirectory()) {
                UniFile file = dir.findFile(com.hippo.ehviewer.spider.SpiderQueen.SPIDER_INFO_FILENAME);
                if (file != null) {
                    SpiderInfo spiderInfo = SpiderInfo.read(file);
                    if (spiderInfo != null) {
                        spiderInfo.startPage = 0;
                        spiderInfo.write(file.openOutputStream());
                    }
                }
            }
        } catch (Throwable e) {
            ExceptionUtils.throwIfFatal(e);
        }
        // Also reset SMB .ehviewer so progress doesn't come back from SMB on next open
        try {
            if (com.hippo.ehviewer.smb.SmbStorageTracker.INSTANCE.isOnSmb(gid)) {
                com.hippo.streampipe.InputStreamPipe pipe = com.hippo.ehviewer.smb.SmbFileHelper
                    .getSmbFileInputStream(gid, com.hippo.ehviewer.spider.SpiderQueen.SPIDER_INFO_FILENAME);
                if (pipe != null) {
                    try {
                        java.io.InputStream is = pipe.open();
                        SpiderInfo smbInfo = SpiderInfo.read(is);
                        if (smbInfo != null) {
                            smbInfo.startPage = 0;
                            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                            smbInfo.write(baos);
                            com.hippo.ehviewer.smb.SmbFileHelper.writeSmbFile(
                                gid, com.hippo.ehviewer.spider.SpiderQueen.SPIDER_INFO_FILENAME, baos.toByteArray());
                        }
                    } finally {
                        pipe.close();
                    }
                }
            }
        } catch (Throwable ignore) {
            // SMB reset failure is non-critical
        }
    }

    /**
     * Force refresh from database, bypassing memory cache.
     * Used after external updates (e.g., user finished reading).
     */
    @Nullable
    public SpiderInfo refreshFromDb(long gid) {
        memoryCache.remove(gid);  // Clear stale cache
        SpiderInfo dbInfo = database.get(gid);
        if (dbInfo != null) {
            memoryCache.put(gid, dbInfo);  // Update cache with fresh data
        }
        return dbInfo;
    }

    @Nullable
    private SpiderInfo readFromLocal(@NonNull GalleryInfo info) {
        try {
            UniFile dir = SpiderDen.getGalleryDownloadDir(info);
            if (dir != null && dir.isDirectory()) {
                UniFile file = dir.findFile(SpiderQueen.SPIDER_INFO_FILENAME);
                return SpiderInfo.read(file);
            }
        } catch (Throwable e) {
            ExceptionUtils.throwIfFatal(e);
        }
        return null;
    }

    @Nullable
    private SpiderInfo readFromSmbWithTimeout(@NonNull GalleryInfo info, long timeout, TimeUnit unit) {
        try {
            Future<SpiderInfo> future = smbFutures.computeIfAbsent(info.gid, gid ->
                    smbExecutor.submit(() -> readFromSmb(info))
            );
            return future.get(timeout, unit);
        } catch (Throwable e) {
            return null;
        } finally {
            smbFutures.remove(info.gid);
        }
    }

    @Nullable
    private SpiderInfo readFromSmb(@NonNull GalleryInfo info) {
        // 注意：SmbFileHelper 现在只使用显式映射
        // 自动检测由 SpiderDen 处理
        // 此处仅当存在显式映射时才尝试 SMB 读取
        try {
            InputStreamPipe pipe = SmbFileHelper.getSmbFileInputStream(
                    info.gid,
                    SpiderQueen.SPIDER_INFO_FILENAME
            );
            if (pipe != null) {
                pipe.obtain();
                try {
                    SpiderInfo spiderInfo = SpiderInfo.read(pipe.open());
                    if (spiderInfo != null && spiderInfo.gid == info.gid &&
                            spiderInfo.token.equals(info.token)) {
                        return spiderInfo;
                    }
                } finally {
                    pipe.close();
                    pipe.release();
                }
            }
        } catch (Throwable e) {
            ExceptionUtils.throwIfFatal(e);
        }
        return null;
    }
}
