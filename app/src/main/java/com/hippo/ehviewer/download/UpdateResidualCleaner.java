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

package com.hippo.ehviewer.download;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.hippo.ehviewer.EhApplication;
import com.hippo.ehviewer.EhDB;
import com.hippo.ehviewer.Settings;
import com.hippo.ehviewer.client.data.GalleryInfo;
import com.hippo.ehviewer.dao.DownloadInfo;
import com.hippo.ehviewer.dao.HistoryInfo;
import com.hippo.ehviewer.smb.SmbStorageTracker;
import com.hippo.ehviewer.spider.SpiderInfoRepository;
import com.hippo.ehviewer.util.FavCountStore;
import com.hippo.ehviewer.util.NewVersionStore;
import com.hippo.lib.yorozuya.NumberUtils;
import com.hippo.lib.yorozuya.collect.LongList;
import com.hippo.unifile.UniFile;
import com.hippo.util.ExceptionUtils;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import org.greenrobot.greendao.query.LazyList;

/**
 * 历史更新残留数据扫描与安全清理工具。
 * 仅清理确认安全的目录临时/冗余文件（__inc_tmp_*、*.cbz.tmp、散图已完整共存时的旧 .cbz）
 * 以及未再被引用的孤立元数据记录，不触碰正常散图、正在使用的 CBZ 或历史/收藏中的阅读进度。
 */
public final class UpdateResidualCleaner {

    private static final Pattern LOOSE_IMAGE_PATTERN =
            Pattern.compile("^\\d{8}\\.(jpg|jpeg|png|gif|webp|bmp)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMERIC_CBZ_PATTERN =
            Pattern.compile("^\\d+\\.cbz$", Pattern.CASE_INSENSITIVE);

    private UpdateResidualCleaner() {
    }

    public interface ProgressListener {
        /**
         * @param current 当前进度；当 total &lt;= 0 时表示不确定进度阶段
         * @param total   总条目数；&lt;= 0 表示不确定进度阶段
         * @param detail  当前处理的目录名或文件名
         */
        void onProgress(int current, int total, @Nullable String detail);
    }

    public enum FileKind {
        INC_TEMP,
        CBZ_TEMP,
        STALE_CBZ
    }

    public static final class ResidualFile {
        @NonNull
        public final UniFile file;
        @NonNull
        public final String dirName;
        @NonNull
        public final String fileName;
        public final long sizeBytes;
        @NonNull
        public final FileKind kind;

        public ResidualFile(@NonNull UniFile file, @NonNull String dirName, @NonNull String fileName,
                            long sizeBytes, @NonNull FileKind kind) {
            this.file = file;
            this.dirName = dirName;
            this.fileName = fileName;
            this.sizeBytes = sizeBytes;
            this.kind = kind;
        }
    }

    public static final class ScanResult {
        @NonNull
        public final List<ResidualFile> residualFiles = new ArrayList<>();
        @NonNull
        public final List<Long> orphanSpiderInfoGids = new ArrayList<>();
        @NonNull
        public final LongList orphanNewVersionGids = new LongList();
        @NonNull
        public final LongList orphanFavCountGids = new LongList();
        public boolean cancelled;

        public long getTotalFileBytes() {
            long total = 0L;
            for (ResidualFile rf : residualFiles) {
                total += rf.sizeBytes;
            }
            return total;
        }

        public int getTotalMetadataCount() {
            return orphanSpiderInfoGids.size() + orphanNewVersionGids.size() + orphanFavCountGids.size();
        }

        public boolean isEmpty() {
            return residualFiles.isEmpty() && getTotalMetadataCount() == 0;
        }
    }

    public static final class CleanResult {
        public int deletedFiles;
        public int failedFiles;
        public long freedBytes;
        public int removedSpiderInfoCount;
        public int removedNewVersionCount;
        public int removedFavCountCount;

        public int getRemovedMetadataCount() {
            return removedSpiderInfoCount + removedNewVersionCount + removedFavCountCount;
        }
    }

    @NonNull
    public static ScanResult scan(@NonNull Context context, @Nullable AtomicBoolean cancelFlag) {
        return scan(context, cancelFlag, null);
    }

    @NonNull
    public static ScanResult scan(@NonNull Context context,
                                  @Nullable AtomicBoolean cancelFlag,
                                  @Nullable ProgressListener listener) {
        ScanResult result = new ScanResult();
        Context appCtx = context.getApplicationContext();

        DownloadManager dm = EhApplication.getDownloadManager(appCtx);
        if (dm == null) {
            return result;
        }
        List<DownloadInfo> allDownloads = dm.getAllDownloadInfoList();
        if (allDownloads == null) {
            return result;
        }
        Map<Long, DownloadInfo> downloadMap = new HashMap<>();
        Set<Long> downloadGids = new HashSet<>();
        for (DownloadInfo di : allDownloads) {
            if (di != null && di.gid > 0) {
                downloadMap.put(di.gid, di);
                downloadGids.add(di.gid);
            }
        }

        UniFile downloadRoot = Settings.getDownloadLocation();
        scanDownloadDirectory(downloadRoot, downloadMap, cancelFlag, result.residualFiles, listener);
        if (cancelFlag != null && cancelFlag.get()) {
            result.cancelled = true;
            return result;
        }

        if (listener != null) {
            listener.onProgress(-1, -1, null);
        }

        filterOrphanLongList(NewVersionStore.getAllGids(), downloadGids, result.orphanNewVersionGids);
        filterOrphanLongList(FavCountStore.getAllGids(), downloadGids, result.orphanFavCountGids);

        Set<Long> protectedSpiderGids = collectProtectedSpiderGids(downloadGids);
        if (protectedSpiderGids != null) {
            SpiderInfoRepository repo = EhApplication.getSpiderInfoRepository(appCtx);
            List<Long> spiderGids = repo.getAllGids();
            for (Long gid : spiderGids) {
                if (cancelFlag != null && cancelFlag.get()) {
                    result.cancelled = true;
                    return result;
                }
                if (gid == null || gid <= 0) {
                    continue;
                }
                if (protectedSpiderGids.contains(gid) || SmbStorageTracker.INSTANCE.isOnSmb(gid)) {
                    continue;
                }
                result.orphanSpiderInfoGids.add(gid);
            }
        }

        return result;
    }

    static void scanDownloadDirectory(@Nullable UniFile downloadRoot,
                                      @Nullable Map<Long, DownloadInfo> downloadMap,
                                      @Nullable AtomicBoolean cancelFlag,
                                      @NonNull List<ResidualFile> outFiles) {
        scanDownloadDirectory(downloadRoot, downloadMap, cancelFlag, outFiles, null);
    }

    static void scanDownloadDirectory(@Nullable UniFile downloadRoot,
                                      @Nullable Map<Long, DownloadInfo> downloadMap,
                                      @Nullable AtomicBoolean cancelFlag,
                                      @NonNull List<ResidualFile> outFiles,
                                      @Nullable ProgressListener listener) {
        if (downloadRoot == null || !downloadRoot.isDirectory()) {
            return;
        }
        UniFile[] dirs = downloadRoot.listFiles();
        if (dirs == null) {
            return;
        }
        int total = dirs.length;
        if (listener != null && total > 0) {
            listener.onProgress(0, total, null);
        }
        for (int i = 0; i < total; i++) {
            UniFile dir = dirs[i];
            if (cancelFlag != null && cancelFlag.get()) {
                return;
            }
            String dirName = dir != null ? dir.getName() : null;
            if (dir != null && dir.isDirectory() && dirName != null && !dirName.isEmpty()) {
                long dirGid = parseDirGid(dirName);
                DownloadInfo info = (downloadMap != null && dirGid > 0) ? downloadMap.get(dirGid) : null;
                scanGallerySubDirectory(dir, dirName, dirGid, info, outFiles);
            }
            if (listener != null) {
                listener.onProgress(i + 1, total, dirName);
            }
        }
    }

    private static void scanGallerySubDirectory(@NonNull UniFile dir,
                                                @NonNull String dirName,
                                                long dirGid,
                                                @Nullable DownloadInfo info,
                                                @NonNull List<ResidualFile> outFiles) {
        UniFile[] files = dir.listFiles();
        if (files == null || files.length == 0) {
            return;
        }

        List<UniFile> cbzFiles = new ArrayList<>();
        int looseImageCount = 0;

        for (UniFile f : files) {
            if (f == null || !f.isFile()) {
                continue;
            }
            String name = f.getName();
            if (name == null || name.isEmpty()) {
                continue;
            }
            String lower = name.toLowerCase(Locale.US);
            if (lower.startsWith("__inc_tmp_")) {
                outFiles.add(new ResidualFile(f, dirName, name, Math.max(0L, f.length()), FileKind.INC_TEMP));
            } else if (lower.endsWith(".cbz.tmp")) {
                outFiles.add(new ResidualFile(f, dirName, name, Math.max(0L, f.length()), FileKind.CBZ_TEMP));
            } else if (lower.endsWith(".cbz")) {
                cbzFiles.add(f);
            } else if (LOOSE_IMAGE_PATTERN.matcher(name).matches() && f.length() > 0) {
                looseImageCount++;
            }
        }

        if (cbzFiles.isEmpty() || looseImageCount == 0) {
            return;
        }
        // 导入压缩包下载项不清理其 CBZ
        if (info != null && info.archiveUri != null && !info.archiveUri.isEmpty()) {
            return;
        }

        String currentGidCbz = dirGid > 0 ? (dirGid + ".cbz") : null;
        boolean hasCurrentGidCbz = false;
        if (currentGidCbz != null) {
            for (UniFile cbz : cbzFiles) {
                String n = cbz.getName();
                if (n != null && currentGidCbz.equalsIgnoreCase(n)) {
                    hasCurrentGidCbz = true;
                    break;
                }
            }
        }
        int expectedPages = info != null ? Math.max(info.total, info.pages) : 0;
        boolean looseCoversFullGallery = info != null
                && info.state == DownloadInfo.STATE_FINISH
                && expectedPages > 0
                && looseImageCount >= expectedPages;

        for (UniFile cbz : cbzFiles) {
            String name = cbz.getName();
            if (name == null) {
                continue;
            }
            boolean isCurrentGidNamed = currentGidCbz != null && currentGidCbz.equalsIgnoreCase(name);
            boolean isOtherGidCbz = dirGid > 0
                    && NUMERIC_CBZ_PATTERN.matcher(name).matches()
                    && !isCurrentGidNamed;
            boolean isDuplicateCbz = hasCurrentGidCbz && cbzFiles.size() > 1 && !isCurrentGidNamed;

            if (isOtherGidCbz || isDuplicateCbz || looseCoversFullGallery) {
                outFiles.add(new ResidualFile(cbz, dirName, name, Math.max(0L, cbz.length()), FileKind.STALE_CBZ));
            }
        }
    }

    @NonNull
    public static CleanResult clean(@NonNull Context context, @NonNull ScanResult result) {
        return clean(context, result, null);
    }

    @NonNull
    public static CleanResult clean(@NonNull Context context,
                                    @NonNull ScanResult result,
                                    @Nullable ProgressListener listener) {
        CleanResult cleanResult = new CleanResult();
        Context appCtx = context.getApplicationContext();

        int totalSteps = result.residualFiles.size()
                + (result.orphanSpiderInfoGids.isEmpty() ? 0 : 1)
                + (result.orphanNewVersionGids.isEmpty() ? 0 : 1)
                + (result.orphanFavCountGids.isEmpty() ? 0 : 1);
        int currentStep = 0;
        if (listener != null && totalSteps > 0) {
            listener.onProgress(0, totalSteps, null);
        }

        for (ResidualFile rf : result.residualFiles) {
            if (rf.file.delete()) {
                cleanResult.deletedFiles++;
                cleanResult.freedBytes += rf.sizeBytes;
            } else {
                cleanResult.failedFiles++;
            }
            currentStep++;
            if (listener != null) {
                listener.onProgress(currentStep, totalSteps, rf.dirName + "/" + rf.fileName);
            }
        }

        if (!result.orphanSpiderInfoGids.isEmpty()) {
            EhApplication.getSpiderInfoRepository(appCtx).removeRecords(result.orphanSpiderInfoGids, appCtx);
            cleanResult.removedSpiderInfoCount = result.orphanSpiderInfoGids.size();
            currentStep++;
            if (listener != null) {
                listener.onProgress(currentStep, totalSteps, "spider_info");
            }
        }
        if (!result.orphanNewVersionGids.isEmpty()) {
            NewVersionStore.removeRange(result.orphanNewVersionGids);
            cleanResult.removedNewVersionCount = result.orphanNewVersionGids.size();
            currentStep++;
            if (listener != null) {
                listener.onProgress(currentStep, totalSteps, "NewVersionStore");
            }
        }
        if (!result.orphanFavCountGids.isEmpty()) {
            FavCountStore.removeRange(result.orphanFavCountGids);
            cleanResult.removedFavCountCount = result.orphanFavCountGids.size();
            currentStep++;
            if (listener != null) {
                listener.onProgress(currentStep, totalSteps, "FavCountStore");
            }
        }

        return cleanResult;
    }

    @NonNull
    public static String formatReport(@NonNull ScanResult result, long timestampMs) {
        StringBuilder sb = new StringBuilder();
        String timeStr = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(timestampMs));
        sb.append("=== EhViewer 历史更新残留扫描报告 ===\n");
        sb.append("扫描时间: ").append(timeStr).append("\n");
        sb.append("目录临时/冗余文件数: ").append(result.residualFiles.size())
                .append(" (共 ").append(result.getTotalFileBytes()).append(" bytes)\n");
        sb.append("孤立 spider_info 记录数: ").append(result.orphanSpiderInfoGids.size()).append("\n");
        sb.append("孤立 NewVersionStore 记录数: ").append(result.orphanNewVersionGids.size()).append("\n");
        sb.append("孤立 FavCountStore 记录数: ").append(result.orphanFavCountGids.size()).append("\n\n");

        if (!result.residualFiles.isEmpty()) {
            sb.append("[1] 目录临时/冗余文件明细\n");
            for (ResidualFile rf : result.residualFiles) {
                sb.append("  [").append(rf.kind.name()).append("] ")
                        .append(rf.dirName).append("/").append(rf.fileName)
                        .append(" (").append(rf.sizeBytes).append(" bytes)");
                if (rf.file.getUri() != null) {
                    sb.append(" | ").append(rf.file.getUri().toString());
                }
                sb.append("\n");
            }
            sb.append("\n");
        }

        if (!result.orphanSpiderInfoGids.isEmpty()) {
            sb.append("[2] 孤立 spider_info GID 列表\n");
            for (Long gid : result.orphanSpiderInfoGids) {
                sb.append("  ").append(gid).append("\n");
            }
            sb.append("\n");
        }

        if (!result.orphanNewVersionGids.isEmpty()) {
            sb.append("[3] 孤立 NewVersionStore GID 列表\n");
            for (int i = 0, n = result.orphanNewVersionGids.size(); i < n; i++) {
                sb.append("  ").append(result.orphanNewVersionGids.get(i)).append("\n");
            }
            sb.append("\n");
        }

        if (!result.orphanFavCountGids.isEmpty()) {
            sb.append("[4] 孤立 FavCountStore GID 列表\n");
            for (int i = 0, n = result.orphanFavCountGids.size(); i < n; i++) {
                sb.append("  ").append(result.orphanFavCountGids.get(i)).append("\n");
            }
            sb.append("\n");
        }

        return sb.toString();
    }

    static void filterOrphanLongList(@NonNull LongList candidates,
                                     @NonNull Set<Long> protectedGids,
                                     @NonNull LongList outOrphans) {
        for (int i = 0, n = candidates.size(); i < n; i++) {
            long gid = candidates.get(i);
            if (gid > 0 && !protectedGids.contains(gid)) {
                outOrphans.add(gid);
            }
        }
    }

    private static long parseDirGid(@NonNull String dirName) {
        int dash = dirName.indexOf('-');
        String prefix = dash >= 0 ? dirName.substring(0, dash) : dirName;
        return NumberUtils.parseLongSafely(prefix, -1L);
    }

    @Nullable
    private static Set<Long> collectProtectedSpiderGids(@NonNull Set<Long> downloadGids) {
        Set<Long> protectedGids = new HashSet<>(downloadGids);
        try {
            List<GalleryInfo> localFavs = EhDB.getAllLocalFavorites();
            if (localFavs != null) {
                for (GalleryInfo gi : localFavs) {
                    if (gi != null && gi.gid > 0) {
                        protectedGids.add(gi.gid);
                    }
                }
            }
        } catch (Throwable t) {
            ExceptionUtils.throwIfFatal(t);
            return null;
        }

        LazyList<HistoryInfo> historyList = null;
        try {
            historyList = EhDB.getHistoryLazyList();
            if (historyList != null) {
                for (int i = 0, n = historyList.size(); i < n; i++) {
                    HistoryInfo hi = historyList.get(i);
                    if (hi != null && hi.gid > 0) {
                        protectedGids.add(hi.gid);
                    }
                }
            }
        } catch (Throwable t) {
            ExceptionUtils.throwIfFatal(t);
            return null;
        } finally {
            if (historyList != null) {
                try {
                    historyList.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return protectedGids;
    }
}
