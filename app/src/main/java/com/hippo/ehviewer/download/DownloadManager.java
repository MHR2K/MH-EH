/*
 * Copyright 2016 Hippo Seven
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

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.hippo.ehviewer.EhApplication;
import com.hippo.ehviewer.R;
import com.hippo.ehviewer.EhDB;
import com.hippo.ehviewer.Settings;
import com.hippo.ehviewer.client.EhEngine;
import com.hippo.ehviewer.client.EhUrl;
import com.hippo.ehviewer.client.data.GalleryInfo;
import com.hippo.ehviewer.dao.DownloadInfo;
import com.hippo.ehviewer.dao.DownloadLabel;
import com.hippo.ehviewer.spider.SpiderDen;
import com.hippo.ehviewer.spider.SpiderInfo;
import com.hippo.ehviewer.spider.SpiderQueen;
import com.hippo.lib.image.Image;
//import com.hippo.lib.image.Image1;
import com.hippo.unifile.UniFile;
import com.hippo.util.ExceptionUtils;
import com.hippo.util.IoThreadPoolExecutor;
import com.hippo.lib.yorozuya.ConcurrentPool;
import com.hippo.ehviewer.gallerylog.GalleryLogManager;
import com.hippo.lib.yorozuya.MathUtils;
import com.hippo.lib.yorozuya.ObjectUtils;
import com.hippo.lib.yorozuya.SimpleHandler;
import com.hippo.lib.yorozuya.collect.LongList;
import com.hippo.lib.yorozuya.collect.SparseIJArray;
import com.hippo.ehviewer.util.CrashlyticsUtils;
import com.hippo.ehviewer.util.FavCountStore;
import com.hippo.ehviewer.util.NewVersionStore;
import com.hippo.ehviewer.ui.scene.download.part.StorageDetector;
import android.util.SparseArray;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class DownloadManager implements SpiderQueen.OnSpiderListener {

    private static final String TAG = DownloadManager.class.getSimpleName();

    public static final String DOWNLOAD_INFO_FILENAME = ".ehviewer";
    public static final String DOWNLOAD_INFO_HEADER = "gid,token,title,title_jpn,thumb,category,posted,uploader,rating,rated,simple_lang,simple_tags,thumb_width,thumb_height,span_size,span_index,span_group_index,favorite_slot,favorite_name,pages";

    private final Context mContext;

    // All download info list
    private final LinkedList<DownloadInfo> mAllInfoList;
    // All download info map
    // 不用 SparseJLArray：其 put() 是 O(n) 的有序数组移位，
    // 构建全部下载索引时退化为 O(n²)。几万条下载时这就是启动卡死的主因。
    private final HashMap<Long, DownloadInfo> mAllInfoMap;
    // label and info list map, without default label info list
    private final Map<String, LinkedList<DownloadInfo>> mMap;

    private final Map<String, Long> mLabelCountMap;
    // All labels without default label
    private final List<DownloadLabel> mLabelList;
    // Store download info with default label
    private final LinkedList<DownloadInfo> mDefaultInfoList;
    // Store download info wait to start
    private final LinkedList<DownloadInfo> mWaitList;

    private final SpeedReminder mSpeedReminder;

    @Nullable
    private DownloadListener mDownloadListener;
    private final List<DownloadInfoListener> mDownloadInfoListeners;

    @Nullable
    private DownloadInfo mCurrentTask;
    @Nullable
    private SpiderQueen mCurrentSpider;
    private int mCurrentEndPage = -1;
    // Pending endPage for partial downloads, keyed by gid
    private final HashMap<Long, Integer> mPendingEndPages = new HashMap<>();
    // Pending selectedPages for custom page range downloads, keyed by gid
    private final HashMap<Long, int[]> mPendingSelectedPages = new HashMap<>();
    // Cache of recently deleted DownloadInfo, so user edits (title, titleJpn, etc.) survive remove+re-add
    private final HashMap<Long, DownloadInfo> mDeletedInfoCache = new HashMap<>();

    private static final int MAX_AUTO_RETRY_COUNT = 2;
    private final HashMap<Long, Integer> mGalleryRetryMap = new HashMap<>();
    private final java.util.HashSet<Long> m509Gids = new java.util.HashSet<>();
    private final HashMap<Long, Long> mDownloadStartTimeMap = new HashMap<>();
    private final HashMap<Long, Integer> mOriginStateBeforeWaitMap = new HashMap<>();

    private final ConcurrentPool<NotifyTask> mNotifyTaskPool = new ConcurrentPool<>(5);

    public DownloadManager(Context context) {
        mContext = context;

        // Get all labels
        List<DownloadLabel> labels = EhDB.getAllDownloadLabelList();
        mLabelList = labels;

        // Create list for each label
        HashMap<String, LinkedList<DownloadInfo>> map = new HashMap<>();
        mMap = map;
        for (DownloadLabel label : labels) {
            map.put(label.getLabel(), new LinkedList<>());
        }

        // Create default for non tag
        mDefaultInfoList = new LinkedList<>();

        // Get all info
        List<DownloadInfo> allInfoList = EhDB.getAllDownloadInfo();
        mAllInfoList = new LinkedList<>(allInfoList);

        // Create all info map
        // 预分配 2 倍容量避免 rehash；HashMap 的 put 是 O(1)
        HashMap<Long, DownloadInfo> allInfoMap = new HashMap<>(Math.max(16, allInfoList.size() * 2));
        mAllInfoMap = allInfoMap;

        for (int i = 0, n = allInfoList.size(); i < n; i++) {
            DownloadInfo info = allInfoList.get(i);

            if (info.archiveUri != null && info.archiveUri.startsWith("content://")) {
                try {
                    Uri uri = Uri.parse(info.archiveUri);
                    mContext.getContentResolver().takePersistableUriPermission(uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception e) {
                    // Permission might already be taken or URI might be invalid
                    android.util.Log.w("DownloadManager", "Failed to restore URI permission for " + info.archiveUri, e);
                }
            }

            // Add to all info map
            allInfoMap.put(info.gid, info);

            // Add to each label list
            LinkedList<DownloadInfo> list = getInfoListForLabel(info.label);
            if (list == null) {
                // Can't find the label in label list
                list = new LinkedList<>();
                map.put(info.label, list);
                if (!containLabel(info.label)) {
                    // Add label to DB and list
                    labels.add(EhDB.addDownloadLabel(info.label));
                }
            }
            list.add(info);
        }

        mLabelCountMap = new HashMap<>();

        for (Map.Entry<String, LinkedList<DownloadInfo>> entry : map.entrySet()) {
            mLabelCountMap.put(entry.getKey(), (long) entry.getValue().size());
        }

        mWaitList = new LinkedList<>();
        mSpeedReminder = new SpeedReminder();
        mDownloadInfoListeners = new ArrayList<>();
    }

    public void replaceInfo(DownloadInfo newInfo, DownloadInfo oldInfo) {
        replaceInfo(newInfo, oldInfo, false, -1);
    }

    /**
     * 替换下载信息，支持可选的阅读进度更新
     * @param newInfo 新的下载信息
     * @param oldInfo 旧的下载信息
     * @param updateStartPage 是否更新阅读进度
     * @param startPage 新的阅读进度（仅当 updateStartPage 为 true 时生效）
     */
    public void replaceInfo(DownloadInfo newInfo, DownloadInfo oldInfo, boolean updateStartPage, int startPage) {

        for (int i = 0; i < mAllInfoList.size(); i++) {
            if (oldInfo.gid == mAllInfoList.get(i).gid) {
                mAllInfoList.set(i, newInfo);
                break;
            }
        }
        final List<DownloadInfo> infoList = getInfoListForLabel(oldInfo.label);
        if (infoList != null) {
            for (int i = 0; i < infoList.size(); i++) {
                if (oldInfo.gid == infoList.get(i).gid) {
                    infoList.set(i, newInfo);
                    break;
                }
            }
        }

        mAllInfoMap.remove(oldInfo.gid);
        mAllInfoMap.put(newInfo.gid, newInfo);

        // 保存到数据库
        EhDB.putDownloadInfo(newInfo);

        // 同步更新SpiderInfo的页数字段
        if (newInfo.pages != oldInfo.pages) {
            updateSpiderInfoPages(newInfo, updateStartPage, startPage);
        }

        for (DownloadInfoListener l : mDownloadInfoListeners) {
            l.onReplace(newInfo, oldInfo);
        }
    }

    private void updateSpiderInfoPages(DownloadInfo info) {
        updateSpiderInfoPages(info, false, -1);
    }

    private void updateSpiderInfoPages(DownloadInfo info, boolean updateStartPage, int startPage) {
        // 异步更新SpiderInfo的页数字段
        new AsyncTask<Void, Void, Void>() {
            @Override
            protected Void doInBackground(Void... voids) {
                try {
                    GalleryInfo galleryInfo = new GalleryInfo();
                    galleryInfo.gid = info.gid;
                    galleryInfo.token = info.token;
                    galleryInfo.title = info.title;
                    galleryInfo.thumb = info.thumb;
                    galleryInfo.category = info.category;
                    galleryInfo.posted = info.posted;
                    galleryInfo.uploader = info.uploader;
                    galleryInfo.rating = info.rating;

                    UniFile downloadDir = SpiderDen.getGalleryDownloadDir(galleryInfo);
                    if (downloadDir != null && downloadDir.isDirectory()) {
                        // 首先检查目录中的.ehviewer文件
                        UniFile file = downloadDir.findFile(".ehviewer");
                        if (file != null) {
                            SpiderInfo spiderInfo = SpiderInfo.read(file);
                            if (spiderInfo != null) {
                                // 保存旧的页数信息
                                int oldPages = spiderInfo.pages;
                                
                                // 更新页数字段
                                spiderInfo.pages = info.pages;
                                
                                // 如果需要更新阅读进度，则设置 startPage
                                if (updateStartPage && startPage >= 0) {
                                    spiderInfo.startPage = startPage;
                                    Log.i(TAG, "Updated SpiderInfo: pages=" + info.pages + ", startPage=" + startPage + " (old pages=" + oldPages + ") for gid=" + info.gid);
                                } else {
                                    Log.i(TAG, "Updated SpiderInfo pages from " + oldPages + " to: " + info.pages + " for gallery: " + info.gid);
                                }
                                
                                // 重新写入文件
                                spiderInfo.write(file.openOutputStream());

                                int[] existingOriginalPages = EhApplication.getSpiderInfoRepository(mContext)
                                        .getOriginalPages(info.gid);
                                int[] keepOriginalPages = null;
                                if (existingOriginalPages != null && existingOriginalPages.length > 0) {
                                    int truncatedLen = Math.min(Math.max(info.pages, 0), existingOriginalPages.length);
                                    keepOriginalPages = Arrays.copyOf(existingOriginalPages, truncatedLen);
                                    spiderInfo.originalPages = keepOriginalPages;
                                    EhApplication.getSpiderInfoRepository(mContext)
                                            .saveCompletedPageMapping(spiderInfo, keepOriginalPages);
                                }
                                
                                // 更新 SpiderQueen 内存中的 SpiderInfo，防止被覆盖回旧值
                                try {
                                    SpiderQueen queen = SpiderQueen.obtainSpiderQueenIfExists(info.gid);
                                    if (queen != null) {
                                        if (updateStartPage && startPage >= 0) {
                                            // 更新 pages 和 startPage
                                            queen.updateSpiderInfoPages(info.pages, startPage);
                                            Log.d(TAG, "[updateSpiderInfoPages] Updated SpiderQueen memory: pages=" + info.pages + ", startPage=" + startPage + " for gid=" + info.gid);
                                        } else {
                                            // 只更新 pages，保留当前的 startPage
                                            int currentStartPage = queen.getStartPage();
                                            queen.updateSpiderInfoPages(info.pages, currentStartPage);
                                            Log.d(TAG, "[updateSpiderInfoPages] Updated SpiderQueen memory pages to " + info.pages + ", kept startPage=" + currentStartPage + " for gid=" + info.gid);
                                        }
                                    } else {
                                        Log.d(TAG, "[updateSpiderInfoPages] No SpiderQueen instance for gid=" + info.gid);
                                    }
                                } catch (Exception ex) {
                                    Log.w(TAG, "[updateSpiderInfoPages] Exception updating SpiderQueen memory for gid=" + info.gid, ex);
                                }

                                // 如果页数减少，删除多余的图片
                                if (info.pages < oldPages) {
                                    deleteExcessImages(downloadDir, info.pages, keepOriginalPages);
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    Log.e(TAG, "Failed to update SpiderInfo pages", e);
                }
                return null;
            }
        }.executeOnExecutor(IoThreadPoolExecutor.getInstance());
    }

    /**
     * 删除文件夹中多余的图片文件
     * @param downloadDir 下载目录
     * @param newPages 新的页数
     * @param keepOriginalPages 选页下载保留的 0-based 原页码集合，为 null 时按连续页码截断
     */
    private void deleteExcessImages(UniFile downloadDir, int newPages, @Nullable int[] keepOriginalPages) {
        if (downloadDir == null || !downloadDir.isDirectory()) {
            return;
        }
        
        try {
            // 获取目录中的所有文件
            UniFile[] files = downloadDir.listFiles();
            if (files == null) {
                return;
            }

            Set<Integer> keepOneBased = null;
            if (keepOriginalPages != null) {
                keepOneBased = new HashSet<>(keepOriginalPages.length);
                for (int orig : keepOriginalPages) {
                    if (orig >= 0) {
                        keepOneBased.add(orig + 1);
                    }
                }
            }
            
            // 支持的图片扩展名
            String[] supportedExtensions = {".jpg", ".jpeg", ".png", ".gif", ".webp"};
            
            for (UniFile file : files) {
                if (file.isFile()) {
                    String filename = file.getName();
                    if (filename != null) {
                        // 检查文件是否是图片文件
                        boolean isImageFile = false;
                        for (String ext : supportedExtensions) {
                            if (filename.toLowerCase().endsWith(ext)) {
                                isImageFile = true;
                                break;
                            }
                        }
                        
                        if (isImageFile) {
                            // 尝试从文件名中提取页码
                            try {
                                // 文件名格式为: 00000001.jpg, 00000002.png 等
                                String numberPart = filename.substring(0, 8);
                                int pageNumber = Integer.parseInt(numberPart);
                                
                                // 选页映射模式按保留原页码集合判定，普通模式按页码 > newPages 判定
                                boolean shouldDelete = keepOneBased != null
                                        ? !keepOneBased.contains(pageNumber)
                                        : pageNumber > newPages;
                                if (shouldDelete) {
                                    if (file.delete()) {
                                        Log.i(TAG, "Deleted excess image file: " + filename);
                                    } else {
                                        Log.w(TAG, "Failed to delete excess image file: " + filename);
                                    }
                                }
                            } catch (NumberFormatException | StringIndexOutOfBoundsException e) {
                                // 文件名格式不符合预期，跳过
                                Log.d(TAG, "Skipping file with unexpected name format: " + filename);
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Error deleting excess images", e);
        }
    }

    @Nullable
    private LinkedList<DownloadInfo> getInfoListForLabel(String label) {
        if (label == null) {
            return mDefaultInfoList;
        } else {
            return mMap.get(label);
        }
    }

    public boolean containLabel(String label) {
        if (label == null) {
            return false;
        }

        for (DownloadLabel raw : mLabelList) {
            if (label.equals(raw.getLabel())) {
                return true;
            }
        }

        return false;
    }

    public boolean containDownloadInfo(long gid) {
        return mAllInfoMap.containsKey(gid);
    }

    @NonNull
    public List<DownloadLabel> getLabelList() {
        return mLabelList;
    }

    @Nullable
    public long getLabelCount(String label) {
        try {
            if (mLabelCountMap.containsKey(label)) {
                return mLabelCountMap.get(label);
            } else {
                return 0;
            }
        } catch (NullPointerException e) {
            CrashlyticsUtils.record(e);
            return 0;
        }
    }

    public List<DownloadInfo> getAllDownloadInfoList() {
        return mAllInfoList;
    }

    @NonNull
    public List<DownloadInfo> getDefaultDownloadInfoList() {
        return mDefaultInfoList;
//        List<DownloadInfo> infoList = new ArrayList<>();
//        int i = 0;
//        while (infoList.size() < 30000) {
//            if (i == mDefaultInfoList.size()) {
//                i = 0;
//            }
//            infoList.add(mDefaultInfoList.get(i));
//            i++;
//        }
//        return infoList;
    }

    @Nullable
    public List<DownloadInfo> getLabelDownloadInfoList(String label) {
        return mMap.get(label);
    }

    public List<GalleryInfo> getDownloadInfoList() {
        return new ArrayList<>(mAllInfoList);
    }

    @Nullable
    public DownloadInfo getDownloadInfo(long gid) {
        return mAllInfoMap.get(gid);
    }

    @Nullable
    public DownloadInfo getNoneDownloadInfo(long gid) {
        if (mCurrentTask != null && mCurrentTask.gid == gid) {
            // Stop current
            stopCurrentDownloadInternal();
        } else {
            // Remove wait
            for (Iterator<DownloadInfo> iterator = mWaitList.iterator(); iterator.hasNext(); ) {
                DownloadInfo info = iterator.next();
                if (info.gid == gid) {
                    info.state = DownloadInfo.STATE_NONE;
                    // Remove from wait list
                    iterator.remove();
                    break;
                }
            }
        }
        return mAllInfoMap.get(gid);
    }

    public int getDownloadState(long gid) {
        DownloadInfo info = mAllInfoMap.get(gid);
        if (null != info) {
            return info.state;
        } else {
            return DownloadInfo.STATE_INVALID;
        }
    }

    public void addDownloadInfoListener(@Nullable DownloadInfoListener downloadInfoListener) {
        mDownloadInfoListeners.add(downloadInfoListener);
    }

    public void removeDownloadInfoListener(@Nullable DownloadInfoListener downloadInfoListener) {
        mDownloadInfoListeners.remove(downloadInfoListener);
    }

    public void setDownloadListener(@Nullable DownloadListener listener) {
        mDownloadListener = listener;
    }

    private void ensureDownload() {
        if (mCurrentTask != null) {
            // Only one download
            return;
        }

        // Get download from wait list
        if (!mWaitList.isEmpty()) {
            DownloadInfo info = mWaitList.removeFirst();
            int[] selectedPages = mPendingSelectedPages.remove(info.gid);
            if (selectedPages == null) {
                selectedPages = EhApplication.getSpiderInfoRepository(mContext).getPendingPages(info.gid);
            }
            int endPage = mPendingEndPages.containsKey(info.gid) ? mPendingEndPages.remove(info.gid) : -1;
            mCurrentEndPage = endPage;
            final int ep = endPage;
            new Thread(() -> ensureLocalScaffold(info, ep), "Scaffold-" + info.gid).start();
            SpiderQueen spider = SpiderQueen.obtainSpiderQueen(mContext, info, SpiderQueen.MODE_DOWNLOAD, selectedPages, endPage);
            mCurrentTask = info;
            mCurrentSpider = spider;
            spider.addOnSpiderListener(this);
            info.state = DownloadInfo.STATE_DOWNLOAD;
            // 更新存储位置缓存：下载开始，本地目录已创建
            StorageDetector.updateCache(info.gid, StorageDetector.StorageLocation.LOCAL);
            mDownloadStartTimeMap.put(info.gid, System.currentTimeMillis());
            Integer originState = mOriginStateBeforeWaitMap.remove(info.gid);
            GalleryLogManager.getInstance(mContext).logDownloadStart(info, originState != null ? originState : DownloadInfo.STATE_WAIT, info.finished > 0);
            info.speed = -1;
            info.remaining = -1;
            if (selectedPages != null && selectedPages.length > 0) {
                info.total = selectedPages.length;
            } else {
                info.total = -1;
            }
            info.finished = 0;
            info.downloaded = 0;
            info.legacy = -1;
            // Update in DB
            EhDB.putDownloadInfo(info);
            // Start speed count
            mSpeedReminder.start();
            // Notify start downloading
            if (mDownloadListener != null) {
                mDownloadListener.onStart(info);
            }
            // Notify state update
            List<DownloadInfo> list = getInfoListForLabel(info.label);
            if (list != null) {
                for (DownloadInfoListener l : mDownloadInfoListeners) {
                    l.onUpdate(info, list, mWaitList);
                }
            }
        }
    }

    /**
     * Ensure download directory and a minimal .ehviewer file exist even if the remote gallery is gone.
     * This only relies on stored metadata in DownloadInfo and does not touch the network.
     */
    private void ensureLocalScaffold(@NonNull DownloadInfo info, int endPage) {
        // Without gid/token/pages we can't build a valid spider info file.
        if (info.gid <= 0 || info.token == null || info.pages <= 0) {
            return;
        }

        try {
            SpiderDen spiderDen = new SpiderDen(info);
            // Switch to download mode so the directory is created if missing.
            spiderDen.setMode(SpiderQueen.MODE_DOWNLOAD);

            com.hippo.unifile.UniFile dir = spiderDen.getDownloadDir();
            if (dir == null) {
                return;
            }

            if (dir.findFile(SpiderQueen.SPIDER_INFO_FILENAME) == null) {
                SpiderInfo spiderInfo = new SpiderInfo();
                spiderInfo.gid = info.gid;
                spiderInfo.token = info.token;
                spiderInfo.pages = (endPage > 0) ? endPage : info.pages;
                spiderInfo.previewPages = 0;
                spiderInfo.previewPerPage = 1;
                spiderInfo.pTokenMap = new SparseArray<>(0);
                spiderInfo.startPage = 0;

                // Write both to download dir and to cache for consistency.
                spiderInfo.writeNewSpiderInfoToLocal(spiderDen, mContext);
            }

            // 下载开始即在目录内预存 .thumb，确保暂停或失败的下载项也能保留封面
            DownloadInfo thumbCopy = new DownloadInfo(info);
            thumbCopy.thumb = info.thumb;
            thumbCopy.pages = info.pages;
            if (DownloadGalleryMetaHelper.ensureGalleryThumb(mContext, thumbCopy)
                    && !TextUtils.isEmpty(thumbCopy.thumb)
                    && !TextUtils.equals(info.thumb, thumbCopy.thumb)) {
                final String freshThumb = thumbCopy.thumb;
                SimpleHandler.getInstance().post(() -> {
                    info.thumb = freshThumb;
                    EhDB.putDownloadInfo(info);
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "ensureLocalScaffold failed", t);
        }
    }

    void startDownload(GalleryInfo galleryInfo, @Nullable String label) {
        if (mCurrentTask != null && mCurrentTask.gid == galleryInfo.gid) {
            // It is current task
            return;
        }

        // Do nothing for locally imported archives or albums.
        if (galleryInfo instanceof DownloadInfo downloadInfo) {
            if (downloadInfo.archiveUri != null) {
                return;
            }
        }

        // Check in download list
        DownloadInfo info = mAllInfoMap.get(galleryInfo.gid);

        if (info != null) { // Get it in download list
            if (info.archiveUri != null) {
                return;
            }
            if (info.state != DownloadInfo.STATE_WAIT) {
                mGalleryRetryMap.remove(info.gid);
                m509Gids.remove(info.gid);
                int oldState = info.state;
                mOriginStateBeforeWaitMap.put(info.gid, oldState);
                // Set state DownloadInfo.STATE_WAIT
                info.state = DownloadInfo.STATE_WAIT;
                GalleryLogManager.getInstance(mContext).logDownloadWait(info, oldState, "手动开始");
                // Add to wait list
                mWaitList.add(info);
                // Update in DB
                EhDB.putDownloadInfo(info);
                // Notify state update
                List<DownloadInfo> list = getInfoListForLabel(info.label);
                if (list != null) {
                    for (DownloadInfoListener l : mDownloadInfoListeners) {
                        l.onUpdate(info, list, mWaitList);
                    }
                }
                // Make sure download is running
                ensureDownload();
            }
        } else {
            // 全新添加的普通下载（非选页/非局部下载）需清除历史残留的选页映射，防止误续传旧范围
            if (!mPendingSelectedPages.containsKey(galleryInfo.gid) && !mPendingEndPages.containsKey(galleryInfo.gid)) {
                EhApplication.getSpiderInfoRepository(mContext).clearPageMappings(galleryInfo.gid);
            }
            // It is new download info
            info = new DownloadInfo(galleryInfo);
            // Restore user edits from cache if available (survives remove+re-add)
            DownloadInfo cached = mDeletedInfoCache.remove(galleryInfo.gid);
            if (cached != null) {
                info.title = cached.title;
                info.titleJpn = cached.titleJpn;
                info.uploader = cached.uploader;
                info.rating = cached.rating;
                info.posted = cached.posted;
                info.pages = cached.pages;
            }
            info.label = label;
            info.state = DownloadInfo.STATE_WAIT;
            info.time = System.currentTimeMillis();
            mGalleryRetryMap.remove(info.gid);
            m509Gids.remove(info.gid);

            // Add to label download list
            LinkedList<DownloadInfo> list = getInfoListForLabel(info.label);
            if (list == null) {
                info.label = null;
                label = null;
                list = mDefaultInfoList;
            }
            list.addFirst(info);

            // Add to all download list and map
            mAllInfoList.addFirst(info);
            mAllInfoMap.put(galleryInfo.gid, info);

            // Add to wait list
            mWaitList.add(info);

            // Save to
            EhDB.putDownloadInfo(info);

            // Notify
            for (DownloadInfoListener l : mDownloadInfoListeners) {
                l.onAdd(info, list, 0);
            }
            // Make sure download is running
            ensureDownload();

            // Add it to history
            EhDB.putHistoryInfo(info);

            // 统计：添加下载
            com.hippo.ehviewer.stats.StatsManager.getInstance(mContext).incrementDownloadAdded();
            mOriginStateBeforeWaitMap.put(info.gid, DownloadInfo.STATE_NONE);
            GalleryLogManager.getInstance(mContext).logDownloadAdd(info, "画廊详情");

            // 若日文标题为空且为线上画廊，异步通过 API 补全真实日文标题
            if (TextUtils.isEmpty(info.titleJpn)) {
                fetchTitleJpnAsync(info);
            }
        }
    }

    void startDownload(GalleryInfo galleryInfo, @Nullable String label, int endPage) {
        startDownload(galleryInfo, label, null, endPage);
    }

    void startDownload(GalleryInfo galleryInfo, @Nullable String label, @Nullable int[] selectedPages, int endPage) {
        if (mCurrentTask != null && mCurrentTask.gid == galleryInfo.gid) {
            return;
        }
        DownloadInfo existing = mAllInfoMap.get(galleryInfo.gid);
        if (existing != null && existing.state == DownloadInfo.STATE_WAIT) {
            return;
        }
        if (selectedPages != null && selectedPages.length > 0) {
            mPendingSelectedPages.put(galleryInfo.gid, selectedPages);
            mPendingEndPages.remove(galleryInfo.gid);
            if (existing != null && galleryInfo.pages > existing.pages) {
                existing.pages = galleryInfo.pages;
            }
            int totalPages = galleryInfo.pages > 0 ? galleryInfo.pages : (existing != null ? existing.pages : 0);
            EhApplication.getSpiderInfoRepository(mContext)
                    .savePendingPages(galleryInfo.gid, galleryInfo.token, totalPages, selectedPages);
        } else if (endPage > 0) {
            mPendingSelectedPages.remove(galleryInfo.gid);
            EhApplication.getSpiderInfoRepository(mContext).clearPendingPages(galleryInfo.gid);
        }
        if (endPage > 0) {
            mPendingEndPages.put(galleryInfo.gid, endPage);
        }
        startDownload(galleryInfo, label);
    }

    void startRangeDownload(LongList gidList) {
        boolean update = false;
        boolean downloadOrder = Settings.getDownloadOrder();
        if (downloadOrder) {
            for (int i = 0, n = gidList.size(); i < n; i++) {
                long gid = gidList.get(i);
                DownloadInfo info = mAllInfoMap.get(gid);
                if (null == info) {
                    Log.d(TAG, "Can't get download info with gid: " + gid);
                    continue;
                }
                if (info.archiveUri != null) {
                    continue;
                }

                if (info.state == DownloadInfo.STATE_NONE ||
                        info.state == DownloadInfo.STATE_FAILED ||
                        info.state == DownloadInfo.STATE_FINISH) {
                    mGalleryRetryMap.remove(info.gid);
                    m509Gids.remove(info.gid);
                    update = true;
                    int oldState = info.state;
                    mOriginStateBeforeWaitMap.put(info.gid, oldState);
                    // Set state DownloadInfo.STATE_WAIT
                    info.state = DownloadInfo.STATE_WAIT;
                    GalleryLogManager.getInstance(mContext).logDownloadWait(info, oldState, "批量开始");
                    // Add to wait list
                    mWaitList.add(info);
                    // Update in DB
                    EhDB.putDownloadInfo(info);
                }
            }
        } else {
            for (int i = gidList.size(), n = 0; i > n; i--) {
                long gid = gidList.get(i - 1);
                DownloadInfo info = mAllInfoMap.get(gid);
                if (null == info) {
                    Log.d(TAG, "Can't get download info with gid: " + gid);
                    continue;
                }
                if (info.archiveUri != null) {
                    continue;
                }

                if (info.state == DownloadInfo.STATE_NONE ||
                        info.state == DownloadInfo.STATE_FAILED ||
                        info.state == DownloadInfo.STATE_FINISH) {
                    mGalleryRetryMap.remove(info.gid);
                    m509Gids.remove(info.gid);
                    update = true;
                    int oldState = info.state;
                    mOriginStateBeforeWaitMap.put(info.gid, oldState);
                    // Set state DownloadInfo.STATE_WAIT
                    info.state = DownloadInfo.STATE_WAIT;
                    GalleryLogManager.getInstance(mContext).logDownloadWait(info, oldState, "批量开始");
                    // Add to wait list
                    mWaitList.add(info);
                    // Update in DB
                    EhDB.putDownloadInfo(info);
                }
            }
        }


        if (update) {
            // Notify Listener
            for (DownloadInfoListener l : mDownloadInfoListeners) {
                l.onUpdateAll();
            }
            // Ensure download
            ensureDownload();
        }
    }

    void startAllDownload() {
        boolean update = false;
        mGalleryRetryMap.clear();
        m509Gids.clear();
        // Start all STATE_NONE and STATE_FAILED item
        LinkedList<DownloadInfo> allInfoList = mAllInfoList;
        LinkedList<DownloadInfo> waitList = mWaitList;
        boolean downloadOrder = Settings.getDownloadOrder();
        if (downloadOrder) {
            for (DownloadInfo info : allInfoList) {
                if (info.state == DownloadInfo.STATE_NONE || info.state == DownloadInfo.STATE_FAILED) {
                    update = true;
                    int oldState = info.state;
                    mOriginStateBeforeWaitMap.put(info.gid, oldState);
                    // Set state DownloadInfo.STATE_WAIT
                    info.state = DownloadInfo.STATE_WAIT;
                    GalleryLogManager.getInstance(mContext).logDownloadWait(info, oldState, "全部开始");
                    // Add to wait list
                    waitList.add(info);
                    // Update in DB
                    EhDB.putDownloadInfo(info);
                }
            }
        } else {
            for (DownloadInfo info : allInfoList) {
                if (info.state == DownloadInfo.STATE_NONE || info.state == DownloadInfo.STATE_FAILED) {
                    update = true;
                    int oldState = info.state;
                    mOriginStateBeforeWaitMap.put(info.gid, oldState);
                    // Set state DownloadInfo.STATE_WAIT
                    info.state = DownloadInfo.STATE_WAIT;
                    GalleryLogManager.getInstance(mContext).logDownloadWait(info, oldState, "全部开始");
                    // Add to wait list
                    waitList.addFirst(info);
                    // Update in DB
                    EhDB.putDownloadInfo(info);
                }
            }
        }


        if (update) {
            // Notify Listener
            for (DownloadInfoListener l : mDownloadInfoListeners) {
                l.onUpdateAll();
            }
            // Ensure download
            ensureDownload();
        }
    }

    public void addDownload(List<DownloadInfo> downloadInfoList) {
        for (DownloadInfo info : downloadInfoList) {
            if (containDownloadInfo(info.gid)) {
                // Contain
                continue;
            }

            // Ensure download state
            if (DownloadInfo.STATE_WAIT == info.state ||
                    DownloadInfo.STATE_DOWNLOAD == info.state) {
                info.state = DownloadInfo.STATE_NONE;
            }

            // Add to label download list
            LinkedList<DownloadInfo> list = getInfoListForLabel(info.label);
            if (null == list) {
                // Can't find the label in label list
                list = new LinkedList<>();
                mMap.put(info.label, list);
                if (!containLabel(info.label)) {
                    // Add label to DB and list
                    mLabelList.add(EhDB.addDownloadLabel(info.label));
                }
            }
            list.add(info);
            // Sort
            Collections.sort(list, DATE_DESC_COMPARATOR);

            // Add to all download list and map
            mAllInfoList.add(info);
            mAllInfoMap.put(info.gid, info);

            // Save to
            EhDB.putDownloadInfo(info);
            GalleryLogManager.getInstance(mContext).logDownloadAdd(info, "导入画廊");
        }

        // Sort all download list
        Collections.sort(mAllInfoList, DATE_DESC_COMPARATOR);

        // Notify
        new Handler(Looper.getMainLooper()).post(() -> {
            for (DownloadInfoListener l : mDownloadInfoListeners) {
                l.onReload();
            }
        });
    }

    public void addDownloadLabel(List<DownloadLabel> downloadLabelList) {
        if (downloadLabelList == null || downloadLabelList.isEmpty()) {
            return;
        }
        
        // 保存现有标签对应的下载列表
        Map<String, LinkedList<DownloadInfo>> tempMap = new HashMap<>(mMap);
        
        // 清除现有标签
        mLabelList.clear();
        mMap.clear();
        EhDB.removeAllDownloadLabels();
        
        // 按导入标签的顺序添加标签
        for (DownloadLabel label : downloadLabelList) {
            String labelString = label.getLabel();
            // 使用原始时间戳添加标签，保证排序
            DownloadLabel newLabel = EhDB.addDownloadLabelWithTime(label);
            // 恢复原有标签对应的下载列表，或创建新的空列表
            LinkedList<DownloadInfo> infoList = tempMap.get(labelString);
            if (infoList == null) {
                infoList = new LinkedList<>();
            }
            mMap.put(labelString, infoList);
            mLabelList.add(newLabel);
        }
        
        // 处理没有对应标签的下载项，移动到默认列表
        for (Map.Entry<String, LinkedList<DownloadInfo>> entry : tempMap.entrySet()) {
            if (!mMap.containsKey(entry.getKey())) {
                // 如果原标签不再存在，将其对应的下载项移动到默认列表
                for (DownloadInfo info : entry.getValue()) {
                    info.label = null;
                    mDefaultInfoList.add(info);
                    EhDB.putDownloadInfo(info);
                }
            }
        }
    }

    public boolean addDownload(GalleryInfo galleryInfo, @Nullable String label, int state) {
        if (containDownloadInfo(galleryInfo.gid)) {
            // Contain
            return false;
        }

        // It is new download info
        DownloadInfo info = new DownloadInfo(galleryInfo);
        // Restore user edits from cache if available (survives remove+re-add)
        DownloadInfo cached = mDeletedInfoCache.remove(galleryInfo.gid);
        if (cached != null) {
            info.title = cached.title;
            info.titleJpn = cached.titleJpn;
            info.uploader = cached.uploader;
            info.rating = cached.rating;
            info.posted = cached.posted;
            info.pages = cached.pages;
        }
        info.label = label;
        info.state = state;
        info.time = System.currentTimeMillis();

        // Add to label download list
        LinkedList<DownloadInfo> list = getInfoListForLabel(info.label);
        if (list == null) {
            // 指定标签不存在时，安全回退至默认列表
            info.label = null;
            label = null;
            list = mDefaultInfoList;
        }
        if (!mLabelCountMap.containsKey(label)) {
            mLabelCountMap.put(label, 1L);
        } else {
            long value = mLabelCountMap.get(label) + 1L;
            mLabelCountMap.put(label, value);
        }
        list.addFirst(info);

        // Add to all download list and map
        mAllInfoList.addFirst(info);
        mAllInfoMap.put(galleryInfo.gid, info);

        // Save to
        EhDB.putDownloadInfo(info);

        // Notify
        for (DownloadInfoListener l : mDownloadInfoListeners) {
            l.onAdd(info, list, 0);
        }

        // 统计：添加下载
        com.hippo.ehviewer.stats.StatsManager.getInstance(mContext).incrementDownloadAdded();
        GalleryLogManager.getInstance(mContext).logDownloadAdd(info, null);

        // 若日文标题为空且为线上画廊，异步通过 API 补全真实日文标题
        if (TextUtils.isEmpty(info.titleJpn)) {
            fetchTitleJpnAsync(info);
        }
        return true;
    }

    public boolean addDownload(GalleryInfo galleryInfo, @Nullable String label) {
        return addDownload(galleryInfo, label, DownloadInfo.STATE_NONE);
    }

    public void addDownloadInfo(GalleryInfo galleryInfo, @Nullable String label) {
        if (containDownloadInfo(galleryInfo.gid)) {
            // Contain
            return;
        }

        // It is new download info
        DownloadInfo info = new DownloadInfo(galleryInfo);
        info.label = label;
        info.state = DownloadInfo.STATE_NONE;
        if (info.time == 0) {
            info.time = System.currentTimeMillis();
        }

        // Add to label download list
        LinkedList<DownloadInfo> list = getInfoListForLabel(info.label);
        if (list == null) {
            Log.e(TAG, "Can't find download info list with label: " + label);
            return;
        }
        list.addFirst(info);

        // Save to
        EhDB.putDownloadInfo(info);
        mAllInfoMap.put(galleryInfo.gid, info);

        // 统计：添加下载
        com.hippo.ehviewer.stats.StatsManager.getInstance(mContext).incrementDownloadAdded();
        GalleryLogManager.getInstance(mContext).logDownloadAdd(info, null);

        // 若日文标题为空且为线上画廊，异步通过 API 补全真实日文标题
        if (TextUtils.isEmpty(info.titleJpn)) {
            fetchTitleJpnAsync(info);
        }
    }

    /**
     * 异步通过 gdata API 获取画廊的真实日文标题并更新下载信息
     */
    private void fetchTitleJpnAsync(@NonNull DownloadInfo info) {
        if (info.gid <= 0 || TextUtils.isEmpty(info.token) || info.archiveUri != null) {
            return;
        }
        final long targetGid = info.gid;
        final String targetToken = info.token;
        IoThreadPoolExecutor.getInstance().execute(() -> {
            try {
                GalleryInfo reqGi = new GalleryInfo();
                reqGi.gid = targetGid;
                reqGi.token = targetToken;
                EhEngine.fillGalleryListByApi(null, EhApplication.getOkHttpClient(mContext),
                        Collections.singletonList(reqGi), EhUrl.getReferer());
                String titleJpn = reqGi.titleJpn;
                if (!TextUtils.isEmpty(titleJpn)) {
                    SimpleHandler.getInstance().post(() -> {
                        DownloadInfo current = mAllInfoMap.get(targetGid);
                        if (current != null && current == info && TextUtils.isEmpty(current.titleJpn)) {
                            current.titleJpn = titleJpn;
                            EhDB.putDownloadInfo(current);
                            EhDB.putHistoryInfo(current);
                            List<DownloadInfo> list = getInfoListForLabel(current.label);
                            if (list != null) {
                                for (DownloadInfoListener l : mDownloadInfoListeners) {
                                    l.onUpdate(current, list, mWaitList);
                                }
                            }
                        }
                    });
                }
            } catch (Throwable t) {
                ExceptionUtils.throwIfFatal(t);
                Log.w(TAG, "Failed to fetch titleJpn for gid=" + targetGid, t);
            }
        });
    }


    public void stopDownload(long gid) {
        DownloadInfo info = stopDownloadInternal(gid);
        if (info != null) {
            // Update listener
            List<DownloadInfo> list = getInfoListForLabel(info.label);
            if (list != null) {
                for (DownloadInfoListener l : mDownloadInfoListeners) {
                    l.onUpdate(info, list, mWaitList);
                }
            }
            // Ensure download
            ensureDownload();
        }
    }

    void stopCurrentDownload() {
        DownloadInfo info = stopCurrentDownloadInternal();
        if (info != null) {
            // Update listener
            List<DownloadInfo> list = getInfoListForLabel(info.label);
            if (list != null) {
                for (DownloadInfoListener l : mDownloadInfoListeners) {
                    l.onUpdate(info, list, mWaitList);
                }
            }
            // Ensure download
            ensureDownload();
        }
    }

    public void stopRangeDownload(LongList gidList) {
        stopRangeDownloadInternal(gidList);

        // Update listener
        for (DownloadInfoListener l : mDownloadInfoListeners) {
            l.onUpdateAll();
        }

        // Ensure download
        ensureDownload();
    }

    public void stopAllDownload() {
        mGalleryRetryMap.clear();
        m509Gids.clear();
        // Stop all in wait list
        for (DownloadInfo info : mWaitList) {
            int oldState = info.state;
            mOriginStateBeforeWaitMap.remove(info.gid);
            info.state = DownloadInfo.STATE_NONE;
            // Update in DB
            EhDB.putDownloadInfo(info);
            GalleryLogManager.getInstance(mContext).logDownloadPause(info, oldState, "全部暂停");
        }
        mWaitList.clear();

        // Stop current
        stopCurrentDownloadInternal();

        // Notify mDownloadInfoListener
        for (DownloadInfoListener l : mDownloadInfoListeners) {
            l.onUpdateAll();
        }
    }

    public void failAllDownload() {
        mGalleryRetryMap.clear();
        m509Gids.clear();
        // Mark all in wait list as failed
        for (DownloadInfo info : mWaitList) {
            mOriginStateBeforeWaitMap.remove(info.gid);
            info.state = DownloadInfo.STATE_FAILED;
            EhDB.putDownloadInfo(info);
            GalleryLogManager.getInstance(mContext).logDownloadFailed(info, "全部失败");
        }
        mWaitList.clear();

        // Stop current and mark as failed
        if (mCurrentTask != null) {
            DownloadInfo currentTask = mCurrentTask;
            stopCurrentDownloadInternal();
            // stopCurrentDownloadInternal resets state to STATE_NONE,
            // so we need to set it to STATE_FAILED after stopping
            currentTask.state = DownloadInfo.STATE_FAILED;
            EhDB.putDownloadInfo(currentTask);
        }

        // Notify mDownloadInfoListener
        for (DownloadInfoListener l : mDownloadInfoListeners) {
            l.onUpdateAll();
        }
    }

    public void deleteDownload(long gid) {
        deleteDownload(gid, true);
    }

    public void deleteDownload(long gid, boolean cacheDeletedInfo) {
        DownloadInfo info = mAllInfoMap.get(gid);
        int oldState = info != null ? info.state : DownloadInfo.STATE_NONE;
        stopDownloadInternal(gid);
        mGalleryRetryMap.remove(gid);
        m509Gids.remove(gid);
        mOriginStateBeforeWaitMap.remove(gid);
        mPendingEndPages.remove(gid);
        mPendingSelectedPages.remove(gid);
        if (info != null) {
            GalleryLogManager.getInstance(mContext).logItemDelete(info.gid, info.title, oldState, "从下载列表移除");
            // Cache info before deletion so user edits survive remove+re-add;
            // skip during gallery version replacement to avoid leaking or overwriting new metadata.
            if (cacheDeletedInfo) {
                mDeletedInfoCache.put(info.gid, info);
            } else {
                mDeletedInfoCache.remove(info.gid);
            }

            // Remove from DB
            EhDB.removeDownloadInfo(info.gid);
            EhApplication.getSpiderInfoRepository(mContext).clearPageMappings(info.gid);
            mPendingEndPages.remove(gid);
            mPendingSelectedPages.remove(gid);
            FavCountStore.remove(info.gid);
            NewVersionStore.remove(info.gid);
            com.hippo.ehviewer.smb.SmbStorageTracker.INSTANCE.markLocal(info.gid);
            // 更新存储位置缓存：删除后状态未知
            StorageDetector.updateCache(info.gid, StorageDetector.StorageLocation.UNKNOWN);

            // Remove all list and map
            mAllInfoList.remove(info);
            mAllInfoMap.remove(info.gid);

            // Remove label list
            LinkedList<DownloadInfo> list = getInfoListForLabel(info.label);
            if (list != null) {
                int index = list.indexOf(info);
                if (index >= 0) {
                    list.remove(info);
                    // Update listener
                    for (DownloadInfoListener l : mDownloadInfoListeners) {
                        l.onRemove(info, list, index);
                    }
                }
            }

            // Ensure download
            ensureDownload();
        }
    }

    public void deleteRangeDownload(LongList gidList) {
        HashMap<Long, Integer> oldStates = new HashMap<>();
        for (int i = 0, n = gidList.size(); i < n; i++) {
            long gid = gidList.get(i);
            DownloadInfo info = mAllInfoMap.get(gid);
            if (info != null) {
                oldStates.put(gid, info.state);
            }
        }
        stopRangeDownloadInternal(gidList);

        for (int i = 0, n = gidList.size(); i < n; i++) {
            long gid = gidList.get(i);
            DownloadInfo info = mAllInfoMap.get(gid);
            if (null == info) {
                Log.d(TAG, "Can't get download info with gid: " + gid);
                continue;
            }
            mOriginStateBeforeWaitMap.remove(gid);
            int oldState = oldStates.getOrDefault(gid, info.state);
            GalleryLogManager.getInstance(mContext).logItemDelete(info.gid, info.title, oldState, "批量移除下载");

            // Cache info before deletion so user edits survive remove+re-add
            mDeletedInfoCache.put(info.gid, info);

            // Remove from DB
            EhDB.removeDownloadInfo(info.gid);
            EhApplication.getSpiderInfoRepository(mContext).clearPageMappings(info.gid);
            mPendingEndPages.remove(gid);
            mPendingSelectedPages.remove(gid);
            com.hippo.ehviewer.smb.SmbStorageTracker.INSTANCE.markLocal(info.gid);
            // 更新存储位置缓存：删除后状态未知
            StorageDetector.updateCache(info.gid, StorageDetector.StorageLocation.UNKNOWN);

            // Remove from all info map
            mAllInfoList.remove(info);
            mAllInfoMap.remove(info.gid);

            // Remove from label list
            LinkedList<DownloadInfo> list = getInfoListForLabel(info.label);
            if (list != null) {
                list.remove(info);
            }
        }

        // 批量移除收藏数缓存与新版本缓存
        FavCountStore.removeRange(gidList);
        NewVersionStore.removeRange(gidList);

        // Update listener
        for (DownloadInfoListener l : mDownloadInfoListeners) {
            l.onReload();
        }

        // Ensure download
        ensureDownload();
    }

    @SuppressLint("StaticFieldLeak")
    public void resetAllReadingProgress() {
        resetAllReadingProgress(null);
    }

    @SuppressLint("StaticFieldLeak")
    public void resetAllReadingProgress(@Nullable Runnable onComplete) {
        LinkedList<DownloadInfo> list = new LinkedList<>(mAllInfoList);

        // Keep an already running reader in sync with the persisted reset.
        for (DownloadInfo downloadInfo : list) {
            SpiderQueen.resetReadingProgress(downloadInfo.gid);
        }

        new AsyncTask<Void, Void, Void>() {
            @Override
            protected Void doInBackground(Void... voids) {
                GalleryInfo galleryInfo = new GalleryInfo();
                for (DownloadInfo downloadInfo : list) {
                    galleryInfo.gid = downloadInfo.gid;
                    galleryInfo.token = downloadInfo.token;
                    galleryInfo.title = downloadInfo.title;
                    galleryInfo.thumb = downloadInfo.thumb;
                    galleryInfo.category = downloadInfo.category;
                    galleryInfo.posted = downloadInfo.posted;
                    galleryInfo.uploader = downloadInfo.uploader;
                    galleryInfo.rating = downloadInfo.rating;

                    UniFile downloadDir = SpiderDen.getGalleryDownloadDir(galleryInfo);
                    if (downloadDir == null) {
                        continue;
                    }
                    UniFile file = downloadDir.findFile(".ehviewer");
                    if (file == null) {
                        continue;
                    }
                    SpiderInfo spiderInfo = SpiderInfo.read(file);
                    if (spiderInfo == null) {
                        continue;
                    }
                    spiderInfo.startPage = 0;

                    // Keep the download file and the spider-info cache in sync.
                    spiderInfo.writeNewSpiderInfoToLocal(new SpiderDen(galleryInfo), mContext);
                }
                return null;
            }

            @Override
            protected void onPostExecute(Void unused) {
                if (onComplete != null) {
                    onComplete.run();
                }
            }
        }.executeOnExecutor(IoThreadPoolExecutor.Companion.getInstance());
    }

    // Update in DB
    // Update listener
    // No ensureDownload
    private DownloadInfo stopDownloadInternal(long gid) {
        mGalleryRetryMap.remove(gid);
        m509Gids.remove(gid);
        mOriginStateBeforeWaitMap.remove(gid);
        // Check current task
        if (mCurrentTask != null && mCurrentTask.gid == gid) {
            // Stop current
            return stopCurrentDownloadInternal();
        }

        for (Iterator<DownloadInfo> iterator = mWaitList.iterator(); iterator.hasNext(); ) {
            DownloadInfo info = iterator.next();
            if (info.gid == gid) {
                // Remove from wait list
                iterator.remove();
                int oldState = info.state;
                // Update state
                info.state = DownloadInfo.STATE_NONE;
                // Update in DB
                EhDB.putDownloadInfo(info);
                mDownloadStartTimeMap.remove(info.gid);
                GalleryLogManager.getInstance(mContext).logDownloadPause(info, oldState, "手动暂停");
                return info;
            }
        }
        return null;
    }

    // Update in DB
    // Update mDownloadListener
    private DownloadInfo stopCurrentDownloadInternal() {
        DownloadInfo info = mCurrentTask;
        SpiderQueen spider = mCurrentSpider;
        // Release spider
        if (spider != null) {
            spider.removeOnSpiderListener(DownloadManager.this);
            SpiderQueen.releaseSpiderQueen(spider, SpiderQueen.MODE_DOWNLOAD);
        }
        mCurrentTask = null;
        mCurrentSpider = null;
        // Stop speed reminder
        mSpeedReminder.stop();
        if (info == null) {
            return null;
        }

        mGalleryRetryMap.remove(info.gid);
        m509Gids.remove(info.gid);
        mOriginStateBeforeWaitMap.remove(info.gid);

        int oldState = info.state;
        // Update state
        info.state = DownloadInfo.STATE_NONE;
        // Update in DB
        EhDB.putDownloadInfo(info);
        mDownloadStartTimeMap.remove(info.gid);
        GalleryLogManager.getInstance(mContext).logDownloadPause(info, oldState, "手动暂停");
        // Listener
        if (mDownloadListener != null) {
            mDownloadListener.onCancel(info);
        }
        return info;
    }

    // Update in DB
    // Update mDownloadListener
    private void stopRangeDownloadInternal(LongList gidList) {
        // Two way
        if (gidList.size() < mWaitList.size()) {
            for (int i = 0, n = gidList.size(); i < n; i++) {
                stopDownloadInternal(gidList.get(i));
            }
        } else {
            // Check current task
            if (mCurrentTask != null && gidList.contains(mCurrentTask.gid)) {
                // Stop current
                stopCurrentDownloadInternal();
            }

            // Check all in wait list
            for (Iterator<DownloadInfo> iterator = mWaitList.iterator(); iterator.hasNext(); ) {
                DownloadInfo info = iterator.next();
                if (gidList.contains(info.gid)) {
                    // Remove from wait list
                    iterator.remove();
                    // Update state
                    info.state = DownloadInfo.STATE_NONE;
                    // Update in DB
                    EhDB.putDownloadInfo(info);
                }
            }
        }
    }

    /**
     * @param label Not allow new label
     */
    public void changeLabel(List<DownloadInfo> list, String label) {
        if (null != label && !containLabel(label)) {
            Log.e(TAG, "Not exits label: " + label);
            return;
        }

        List<DownloadInfo> dstList = getInfoListForLabel(label);
        if (dstList == null) {
            Log.e(TAG, "Can't find label with label: " + label);
            return;
        }

        for (DownloadInfo info : list) {
            if (ObjectUtils.equal(info.label, label)) {
                continue;
            }

            List<DownloadInfo> srcList = getInfoListForLabel(info.label);
            if (srcList == null) {
                Log.e(TAG, "Can't find label with label: " + info.label);
                continue;
            }

            String oldLabel = info.label;
            srcList.remove(info);
            dstList.add(info);
            info.label = label;
            Collections.sort(dstList, DATE_DESC_COMPARATOR);

            // Save to DB
            EhDB.putDownloadInfo(info);
            GalleryLogManager.getInstance(mContext).logItemLabelChange(info.gid, info.title, oldLabel, label);
        }

        for (DownloadInfoListener l : mDownloadInfoListeners) {
            l.onReload();
        }
    }

    /**
     * 将指定的下载项移动到目标标签的最新位置（首位）
     */
    public void moveToLatest(@NonNull DownloadInfo info, @Nullable String targetLabel) {
        if (null != targetLabel && !containLabel(targetLabel)) {
            Log.e(TAG, "Not exits label: " + targetLabel);
            return;
        }

        List<DownloadInfo> dstList = getInfoListForLabel(targetLabel);
        if (dstList == null) {
            Log.e(TAG, "Can't find label with label: " + targetLabel);
            return;
        }

        long maxTime = System.currentTimeMillis();
        if (!dstList.isEmpty()) {
            long firstTime = dstList.get(0).time;
            if (firstTime >= maxTime) {
                maxTime = firstTime + 1;
            }
        }
        info.time = maxTime;

        boolean labelChanged = !ObjectUtils.equal(info.label, targetLabel);
        if (labelChanged) {
            List<DownloadInfo> srcList = getInfoListForLabel(info.label);
            if (srcList != null) {
                srcList.remove(info);
            }
            dstList.add(info);
            String oldLabel = info.label;
            info.label = targetLabel;
            GalleryLogManager.getInstance(mContext).logItemLabelChange(info.gid, info.title, oldLabel, targetLabel);
            GalleryLogManager.getInstance(mContext).logItemReorder(info.gid, info.title, "移动到标签 [" + (targetLabel != null ? targetLabel : "默认") + "] 首位");
        } else {
            if (!dstList.contains(info)) {
                dstList.add(info);
            }
            GalleryLogManager.getInstance(mContext).logItemReorder(info.gid, info.title, "置顶到列表首位");
        }

        Collections.sort(dstList, DATE_DESC_COMPARATOR);
        Collections.sort(mAllInfoList, DATE_DESC_COMPARATOR);
        EhDB.putDownloadInfo(info);

        notifyReload();
    }

    public void sortLabel(@Nullable String label) {
        List<DownloadInfo> list = getInfoListForLabel(label);
        if (list != null) {
            Collections.sort(list, DATE_DESC_COMPARATOR);
        }
        Collections.sort(mAllInfoList, DATE_DESC_COMPARATOR);
        notifyReload();
    }

    private void notifyReload() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            for (DownloadInfoListener l : mDownloadInfoListeners) {
                l.onReload();
            }
        } else {
            new Handler(Looper.getMainLooper()).post(() -> {
                for (DownloadInfoListener l : mDownloadInfoListeners) {
                    l.onReload();
                }
            });
        }
    }

    public void addLabel(String label) {
        if (label == null || containLabel(label)) {
            return;
        }

        mLabelList.add(EhDB.addDownloadLabel(label));
        mMap.put(label, new LinkedList<>());

        for (DownloadInfoListener l : mDownloadInfoListeners) {
            l.onUpdateLabels();
        }
    }

    public void addLabelInSyncThread(String label) {
        if (label == null || containLabel(label)) {
            return;
        }

        mLabelList.add(EhDB.addDownloadLabel(label));
        mMap.put(label, new LinkedList<>());
    }

    public void moveLabel(int fromPosition, int toPosition) {
        final DownloadLabel item = mLabelList.remove(fromPosition);
        mLabelList.add(toPosition, item);
        EhDB.moveDownloadLabel(fromPosition, toPosition);

        for (DownloadInfoListener l : mDownloadInfoListeners) {
            l.onUpdateLabels();
        }
    }

    public void renameLabel(@NonNull String from, @NonNull String to) {
        // Find in label list
        boolean found = false;
        for (DownloadLabel raw : mLabelList) {
            if (from.equals(raw.getLabel())) {
                found = true;
                raw.setLabel(to);
                // Update in DB
                EhDB.updateDownloadLabel(raw);
                break;
            }
        }
        if (!found) {
            return;
        }

        LinkedList<DownloadInfo> list = mMap.remove(from);
        if (list == null) {
            return;
        }

        // Update info label
        for (DownloadInfo info : list) {
            info.label = to;
            // Update in DB
            EhDB.putDownloadInfo(info);
        }
        // Put list back with new label
        mMap.put(to, list);

        // Notify listener
        for (DownloadInfoListener l : mDownloadInfoListeners) {
            l.onRenameLabel(from, to);
        }
    }

    public void deleteLabel(@NonNull String label) {
        // Find in label list and remove
        boolean found = false;
        for (Iterator<DownloadLabel> iterator = mLabelList.iterator(); iterator.hasNext(); ) {
            DownloadLabel raw = iterator.next();
            if (label.equals(raw.getLabel())) {
                found = true;
                iterator.remove();
                EhDB.removeDownloadLabel(raw);
                break;
            }
        }
        if (!found) {
            return;
        }

        LinkedList<DownloadInfo> list = mMap.remove(label);
        if (list == null) {
            return;
        }

        // Update info label
        for (DownloadInfo info : list) {
            info.label = null;
            // Update in DB
            EhDB.putDownloadInfo(info);
            mDefaultInfoList.add(info);
        }

        // Sort
        Collections.sort(mDefaultInfoList, DATE_DESC_COMPARATOR);

        // Notify listener
        for (DownloadInfoListener l : mDownloadInfoListeners) {
            l.onChange();
        }
    }

    public boolean isIdle() {
        return mCurrentTask == null && mWaitList.isEmpty();
    }

    @Override
    public void onGetPages(int pages) {
        NotifyTask task = mNotifyTaskPool.pop();
        if (task == null) {
            task = new NotifyTask();
        }
        task.setOnGetPagesData(pages);
        SimpleHandler.getInstance().post(task);
    }

    @Override
    public void onGet509(int index) {
        NotifyTask task = mNotifyTaskPool.pop();
        if (task == null) {
            task = new NotifyTask();
        }
        task.setOnGet509Data(index);
        SimpleHandler.getInstance().post(task);
    }

    @Override
    public void onPageDownload(int index, long contentLength, long receivedSize, int bytesRead) {
        NotifyTask task = mNotifyTaskPool.pop();
        if (task == null) {
            task = new NotifyTask();
        }
        task.setOnPageDownloadData(index, contentLength, receivedSize, bytesRead);
        SimpleHandler.getInstance().post(task);
    }

    @Override
    public void onPageSuccess(int index, int finished, int downloaded, int total) {
        NotifyTask task = mNotifyTaskPool.pop();
        if (task == null) {
            task = new NotifyTask();
        }
        task.setOnPageSuccessData(index, finished, downloaded, total);
        SimpleHandler.getInstance().post(task);
    }

    @Override
    public void onPageFailure(int index, String error, int finished, int downloaded, int total) {
        NotifyTask task = mNotifyTaskPool.pop();
        if (task == null) {
            task = new NotifyTask();
        }
        task.setOnPageFailureDate(index, error, finished, downloaded, total);
        SimpleHandler.getInstance().post(task);
    }

    @Override
    public void onFinish(int finished, int downloaded, int total) {
        NotifyTask task = mNotifyTaskPool.pop();
        if (task == null) {
            task = new NotifyTask();
        }
        task.setOnFinishDate(finished, downloaded, total);
        SimpleHandler.getInstance().post(task);
    }

    @Override
    public void onGetImageSuccess(int index, Image image) {
        // Ignore
    }

    @Override
    public void onGetImageFailure(int index, String error) {
        // Ignore
    }

    private class NotifyTask implements Runnable {

        public static final int TYPE_ON_GET_PAGES = 0;
        public static final int TYPE_ON_GET_509 = 1;
        public static final int TYPE_ON_PAGE_DOWNLOAD = 2;
        public static final int TYPE_ON_PAGE_SUCCESS = 3;
        public static final int TYPE_ON_PAGE_FAILURE = 4;
        public static final int TYPE_ON_FINISH = 5;

        private int mType;
        private int mPages;
        private int mIndex;
        private long mContentLength;
        private long mReceivedSize;
        private int mBytesRead;
        @SuppressWarnings("unused")
        private String mError;
        private int mFinished;
        private int mDownloaded;
        private int mTotal;

        public void setOnGetPagesData(int pages) {
            mType = TYPE_ON_GET_PAGES;
            mPages = pages;
        }

        public void setOnGet509Data(int index) {
            mType = TYPE_ON_GET_509;
            mIndex = index;
        }

        public void setOnPageDownloadData(int index, long contentLength, long receivedSize, int bytesRead) {
            mType = TYPE_ON_PAGE_DOWNLOAD;
            mIndex = index;
            mContentLength = contentLength;
            mReceivedSize = receivedSize;
            mBytesRead = bytesRead;
        }

        public void setOnPageSuccessData(int index, int finished, int downloaded, int total) {
            mType = TYPE_ON_PAGE_SUCCESS;
            mIndex = index;
            mFinished = finished;
            mDownloaded = downloaded;
            mTotal = total;
        }

        public void setOnPageFailureDate(int index, String error, int finished, int downloaded, int total) {
            mType = TYPE_ON_PAGE_FAILURE;
            mIndex = index;
            mError = error;
            mFinished = finished;
            mDownloaded = downloaded;
            mTotal = total;
        }

        public void setOnFinishDate(int finished, int downloaded, int total) {
            mType = TYPE_ON_FINISH;
            mFinished = finished;
            mDownloaded = downloaded;
            mTotal = total;
        }

        @Override
        public void run() {
            switch (mType) {
                case TYPE_ON_GET_PAGES: {
                    DownloadInfo info = mCurrentTask;
                    if (info == null) {
                        Log.e(TAG, "Current task is null, but it should not be");
                    } else {
                        if (mCurrentSpider != null && mCurrentSpider.hasSelectedPages()) {
                            info.total = mCurrentSpider.getSelectedPagesCount();
                        } else {
                            info.total = (mCurrentEndPage > 0) ? Math.min(mPages, mCurrentEndPage) : mPages;
                        }
                        List<DownloadInfo> list = getInfoListForLabel(info.label);
                        if (list != null) {
                            for (DownloadInfoListener l : mDownloadInfoListeners) {
                                l.onUpdate(info, list, mWaitList);
                            }
                        }
                    }
                    break;
                }
                case TYPE_ON_GET_509: {
                    if (mCurrentTask != null) {
                        m509Gids.add(mCurrentTask.gid);
                    }
                    if (mDownloadListener != null) {
                        mDownloadListener.onGet509();
                    }
                    break;
                }
                case TYPE_ON_PAGE_DOWNLOAD: {
                    mSpeedReminder.onDownload(mIndex, mContentLength, mReceivedSize, mBytesRead);
                    break;
                }
                case TYPE_ON_PAGE_SUCCESS: {
                    mSpeedReminder.onDone(mIndex);
                    DownloadInfo info = mCurrentTask;
                    if (info == null) {
                        Log.e(TAG, "Current task is null, but it should not be");
                    } else {
                        info.finished = mFinished;
                        info.downloaded = mDownloaded;
                        info.total = mTotal;
                        if (mDownloadListener != null) {
                            mDownloadListener.onGetPage(info);
                        }
                        List<DownloadInfo> list = getInfoListForLabel(info.label);
                        if (list != null) {
                            for (DownloadInfoListener l : mDownloadInfoListeners) {
                                l.onUpdate(info, list, mWaitList);
                            }
                        }
                    }
                    break;
                }
                case TYPE_ON_PAGE_FAILURE: {
                    mSpeedReminder.onDone(mIndex);
                    DownloadInfo info = mCurrentTask;
                    if (info == null) {
                        Log.e(TAG, "Current task is null, but it should not be");
                    } else {
                        info.finished = mFinished;
                        info.downloaded = mDownloaded;
                        info.total = mTotal;
                        List<DownloadInfo> list = getInfoListForLabel(info.label);
                        if (list != null) {
                            for (DownloadInfoListener l : mDownloadInfoListeners) {
                                l.onUpdate(info, list, mWaitList);
                            }
                        }
                    }
                    break;
                }
                case TYPE_ON_FINISH: {
                    mSpeedReminder.onFinish();
                    // Save endPage before clearing
                    int endPage = mCurrentEndPage;
                    mCurrentEndPage = -1;
                    // Download done
                    DownloadInfo info = mCurrentTask;
                    mCurrentTask = null;
                    SpiderQueen spider = mCurrentSpider;
                    mCurrentSpider = null;
                    // Check null
                    if (info == null || spider == null) {
                        if (spider != null) {
                            spider.removeOnSpiderListener(DownloadManager.this);
                            SpiderQueen.releaseSpiderQueen(spider, SpiderQueen.MODE_DOWNLOAD);
                        }
                        Log.e(TAG, "Current stuff is null, but it should not be");
                        break;
                    }
                    // Stop speed count
                    mSpeedReminder.stop();
                    // Update state
                    info.finished = mFinished;
                    info.downloaded = mDownloaded;
                    info.total = mTotal;
                    info.legacy = mTotal - mFinished;
                    // For partial downloads, treat as complete if all requested pages downloaded
                    if (spider.hasSelectedPages()) {
                        if (mFinished >= spider.getSelectedPagesCount()) {
                            info.legacy = 0;
                            info.total = spider.getSelectedPagesCount();
                        }
                    } else if (info.legacy > 0 && endPage > 0 && mFinished >= endPage) {
                        info.legacy = 0;
                        info.pages = endPage;
                        info.total = endPage;
                    }
                    boolean autoRetry = false;
                    SpiderQueen.SelectedPagesCompletionSnapshot completionSnapshot = null;
                    int originalTotalForCacheCleanup = 0;
                    boolean clearStaleMappingsOnFullFinish = false;
                    if (info.legacy == 0) {
                        if (spider.hasSelectedPages()) {
                            int count = spider.getSelectedPagesCount();
                            SpiderInfo sInfo = spider.getSpiderInfo();
                            int originalTotal = sInfo != null && sInfo.pages > 0 ? sInfo.pages : spider.size();
                            if (originalTotal <= 0) {
                                originalTotal = info.pages;
                            }
                            originalTotalForCacheCleanup = originalTotal;
                            info.pages = count;
                            info.total = count;
                            info.finished = count;
                            mPendingSelectedPages.remove(info.gid);

                            // 仅在内存完成页数裁剪与映射切换，避免阻塞主线程
                            completionSnapshot = spider.applySelectedPagesCompletionInMemory(mContext);
                        } else if (endPage <= 0) {
                            clearStaleMappingsOnFullFinish = true;
                        }
                        mGalleryRetryMap.remove(info.gid);
                        mOriginStateBeforeWaitMap.remove(info.gid);
                        info.state = DownloadInfo.STATE_FINISH;
                        // 统计：下载完成
                        com.hippo.ehviewer.stats.StatsManager.getInstance(mContext).incrementDownloadCompleted();
                        Long startTime = mDownloadStartTimeMap.remove(info.gid);
                        long costTimeMs = startTime != null ? System.currentTimeMillis() - startTime : -1;
                        GalleryLogManager.getInstance(mContext).logDownloadFinish(info, costTimeMs);
                    } else {
                        boolean got509 = m509Gids.remove(info.gid);
                        int retryCount = mGalleryRetryMap.getOrDefault(info.gid, 0);
                        if (!got509 && retryCount < MAX_AUTO_RETRY_COUNT) {
                            mGalleryRetryMap.put(info.gid, retryCount + 1);
                            mOriginStateBeforeWaitMap.put(info.gid, DownloadInfo.STATE_DOWNLOAD);
                            info.state = DownloadInfo.STATE_WAIT;
                            if (spider.hasSelectedPages()) {
                                mPendingSelectedPages.put(info.gid, spider.getSelectedPages());
                            }
                            if (endPage > 0) {
                                mPendingEndPages.put(info.gid, endPage);
                            }
                            mWaitList.addLast(info);
                            autoRetry = true;
                            Log.i(TAG, "Auto-retrying download for gid=" + info.gid + " (attempt " + (retryCount + 1) + "/" + MAX_AUTO_RETRY_COUNT + ")");
                            GalleryLogManager.getInstance(mContext).logDownloadRetry(info, retryCount + 1, MAX_AUTO_RETRY_COUNT, null);
                        } else {
                            mGalleryRetryMap.remove(info.gid);
                            mOriginStateBeforeWaitMap.remove(info.gid);
                            info.state = DownloadInfo.STATE_FAILED;
                            mDownloadStartTimeMap.remove(info.gid);
                            GalleryLogManager.getInstance(mContext).logDownloadFailed(info, got509 ? "509 Bandwidth Exceeded" : "未完成页数: " + info.legacy);
                        }
                    }

                    // Release spider AFTER in-memory post-processing is complete
                    spider.removeOnSpiderListener(DownloadManager.this);
                    SpiderQueen.releaseSpiderQueen(spider, SpiderQueen.MODE_DOWNLOAD);
                    // Update in DB
                    EhDB.putDownloadInfo(info);
                    // Notify
                    if (mDownloadListener != null && !autoRetry) {
                        mDownloadListener.onFinish(info);
                    }
                    List<DownloadInfo> list = getInfoListForLabel(info.label);
                    if (list != null) {
                        for (DownloadInfoListener l : mDownloadInfoListeners) {
                            l.onUpdate(info, list, mWaitList);
                        }
                    }

                    final SpiderQueen.SelectedPagesCompletionSnapshot finalSnapshot = completionSnapshot;
                    final int finalOriginalTotal = originalTotalForCacheCleanup;
                    final boolean finalClearMappings = clearStaleMappingsOnFullFinish;
                    final boolean downloadFinished = info.state == DownloadInfo.STATE_FINISH;
                    final boolean shouldEnsureThumb = downloadFinished || info.state == DownloadInfo.STATE_FAILED;
                    final boolean autoCbzEnabled = downloadFinished && Settings.isAutoCbzAfterDownloadEnabled();
                    if (finalSnapshot != null || finalClearMappings || shouldEnsureThumb) {
                        final DownloadInfo finalInfo = info;
                        IoThreadPoolExecutor.getInstance().execute(() -> {
                            try {
                                if (finalSnapshot != null) {
                                    SpiderQueen.persistSelectedPagesCompletion(mContext, finalInfo, finalSnapshot, true);
                                    SpiderDen.removeAllCacheForGid(finalInfo.gid, finalOriginalTotal);
                                } else if (finalClearMappings) {
                                    EhApplication.getSpiderInfoRepository(mContext).clearPageMappings(finalInfo.gid);
                                }

                                boolean thumbEnsured = false;
                                boolean thumbUrlUpdated = false;
                                if (shouldEnsureThumb) {
                                    String oldThumb = finalInfo.thumb;
                                    thumbEnsured = DownloadGalleryMetaHelper.ensureGalleryThumb(mContext, finalInfo);
                                    thumbUrlUpdated = !TextUtils.equals(oldThumb, finalInfo.thumb);
                                }

                                if (autoCbzEnabled) {
                                    com.hippo.unifile.UniFile dir = SpiderDen.getGalleryDownloadDir(finalInfo);
                                    if (dir != null && dir.isDirectory() && !com.hippo.ehviewer.util.CbzUtils.isCbzMode(dir)) {
                                        boolean ok = com.hippo.ehviewer.util.CbzUtils.createCbzWithComicInfo(
                                                dir,
                                                finalInfo,
                                                finalInfo.total > 0 ? finalInfo.total : finalInfo.pages,
                                                finalInfo.simpleTags,
                                                true
                                        );
                                        GalleryLogManager.getInstance(mContext).logArchiveCbz(finalInfo.gid, finalInfo.title, ok, ok ? "下载后自动打包" : "自动打包失败");
                                        if (!ok) {
                                            new Handler(Looper.getMainLooper()).post(() -> {
                                                android.widget.Toast.makeText(mContext, mContext.getString(R.string.auto_cbz_failed), android.widget.Toast.LENGTH_SHORT).show();
                                            });
                                        }
                                    }
                                }

                                if (thumbEnsured || thumbUrlUpdated) {
                                    final boolean persistThumbUrl = thumbUrlUpdated;
                                    SimpleHandler.getInstance().post(() -> {
                                        if (persistThumbUrl) {
                                            EhDB.putDownloadInfo(finalInfo);
                                        }
                                        List<DownloadInfo> currentList = getInfoListForLabel(finalInfo.label);
                                        if (currentList != null) {
                                            for (DownloadInfoListener l : mDownloadInfoListeners) {
                                                l.onUpdate(finalInfo, currentList, mWaitList);
                                            }
                                        }
                                    });
                                }
                            } catch (Throwable ignore) {}
                        });
                    }
                    // Start next download
                    if (autoRetry && !mWaitList.isEmpty() && mWaitList.peekFirst() == info) {
                        SimpleHandler.getInstance().postDelayed(DownloadManager.this::ensureDownload, 2000);
                    } else {
                        ensureDownload();
                    }
                    break;
                }
            }

            mNotifyTaskPool.push(this);
        }
    }


    class SpeedReminder implements Runnable {

        private boolean mStop = true;

        private long mBytesRead;
        private long oldSpeed = -1;

        private final SparseIJArray mContentLengthMap = new SparseIJArray();
        private final SparseIJArray mReceivedSizeMap = new SparseIJArray();

        public void start() {
            if (mStop) {
                mStop = false;
                SimpleHandler.getInstance().post(this);
            }
        }

        public void stop() {
            if (!mStop) {
                mStop = true;
                mBytesRead = 0;
                oldSpeed = -1;
                mContentLengthMap.clear();
                mReceivedSizeMap.clear();
                SimpleHandler.getInstance().removeCallbacks(this);
            }
        }

        public void onDownload(int index, long contentLength, long receivedSize, int bytesRead) {
            mContentLengthMap.put(index, contentLength);
            mReceivedSizeMap.put(index, receivedSize);
            mBytesRead += bytesRead;
        }

        public void onDone(int index) {
            mContentLengthMap.delete(index);
            mReceivedSizeMap.delete(index);
        }

        public void onFinish() {
            mContentLengthMap.clear();
            mReceivedSizeMap.clear();
        }

        @Override
        public void run() {
            DownloadInfo info = mCurrentTask;
            if (info != null) {
                long newSpeed = mBytesRead / 2;
                if (oldSpeed != -1) {
                    newSpeed = (long) MathUtils.lerp(oldSpeed, newSpeed, 0.75f);
                }
                oldSpeed = newSpeed;
                info.speed = newSpeed;

                // Calculate remaining
                if (info.total <= 0) {
                    info.remaining = -1;
                } else if (newSpeed == 0) {
                    info.remaining = 300L * 24L * 60L * 60L * 1000L; // 300 days
                } else {
                    int downloadingCount = 0;
                    long downloadingContentLengthSum = 0;
                    long totalSize = 0;
                    for (int i = 0, n = Math.max(mContentLengthMap.size(), mReceivedSizeMap.size()); i < n; i++) {
                        long contentLength = mContentLengthMap.valueAt(i);
                        long receivedSize = mReceivedSizeMap.valueAt(i);
                        downloadingCount++;
                        downloadingContentLengthSum += contentLength;
                        totalSize += contentLength - receivedSize;
                    }
                    if (downloadingCount != 0) {
                        totalSize += downloadingContentLengthSum * (info.total - info.downloaded - downloadingCount) / downloadingCount;
                        info.remaining = totalSize / newSpeed * 1000;
                    }
                }
                if (mDownloadListener != null) {
                    mDownloadListener.onDownload(info);
                }
                List<DownloadInfo> list = getInfoListForLabel(info.label);
                if (list != null) {
                    for (DownloadInfoListener l : mDownloadInfoListeners) {
                        l.onUpdate(info, list, mWaitList);
                    }
                }
            }

            mBytesRead = 0;

            if (!mStop) {
                SimpleHandler.getInstance().postDelayed(this, 2000);
            }
        }
    }

    private static final Comparator<DownloadInfo> DATE_DESC_COMPARATOR = new Comparator<>() {
        @Override
        public int compare(DownloadInfo lhs, DownloadInfo rhs) {
            long dif = lhs.time - rhs.time;
            if (dif > 0) {
                return -1;
            } else if (dif < 0) {
                return 1;
            } else {
                return 0;
            }
//            return  > 0 ? -1 : 1;
        }
    };

    public interface DownloadInfoListener {

        /**
         * Add the special info to the special position
         */
        void onAdd(@NonNull DownloadInfo info, @NonNull List<DownloadInfo> list, int position);

        /**
         * delete Old replace new
         */
        void onReplace(@NonNull DownloadInfo newInfo, @NonNull DownloadInfo oldInfo);

        /**
         * The special info is changed
         */
        void onUpdate(@NonNull DownloadInfo info, @NonNull List<DownloadInfo> list, LinkedList<DownloadInfo> mWaitList);

        /**
         * Maybe all data is changed, but size is the same
         */
        void onUpdateAll();

        /**
         * Maybe all data is changed, maybe list is changed
         */
        void onReload();

        /**
         * The list is gone, use default list please
         */
        void onChange();

        /**
         * Rename label
         */
        void onRenameLabel(String from, String to);

        /**
         * Remove the special info from the special position
         */
        void onRemove(@NonNull DownloadInfo info, @NonNull List<DownloadInfo> list, int position);

        void onUpdateLabels();
    }

    public interface DownloadListener {

        /**
         * Get 509 error
         */
        void onGet509();

        /**
         * Start download
         */
        void onStart(DownloadInfo info);

        /**
         * Update download speed
         */
        void onDownload(DownloadInfo info);

        /**
         * Update page downloaded
         */
        void onGetPage(DownloadInfo info);

        /**
         * Download done
         */
        void onFinish(DownloadInfo info);

        /**
         * Download done
         */
        void onCancel(DownloadInfo info);
    }

}
