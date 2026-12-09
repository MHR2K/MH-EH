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

package com.hippo.ehviewer.spider;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.BitmapFactory;
import android.os.AsyncTask;
import android.os.Looper;
import android.os.Process;
import android.text.TextUtils;
import android.util.Log;
import android.util.SparseArray;
import android.webkit.MimeTypeMap;

import androidx.annotation.IntDef;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;

import com.hippo.beerbelly.SimpleDiskCache;
import com.hippo.ehviewer.Analytics;
import com.hippo.ehviewer.EhApplication;
import com.hippo.ehviewer.GetText;
import com.hippo.ehviewer.R;
import com.hippo.ehviewer.Settings;
import com.hippo.ehviewer.client.EhEngine;
import com.hippo.ehviewer.client.EhRequestBuilder;
import com.hippo.ehviewer.client.EhUrl;
import com.hippo.ehviewer.smb.Client;
import com.hippo.ehviewer.smb.SmbPathResolver;
import com.hippo.ehviewer.smb.SmbFileHelper;
import com.hippo.ehviewer.smb.SmbStorageTracker;
import com.hippo.ehviewer.client.data.GalleryInfo;
import com.hippo.ehviewer.client.data.PreviewSet;
import com.hippo.ehviewer.client.exception.Image509Exception;
import com.hippo.ehviewer.client.exception.ParseException;
import com.hippo.ehviewer.client.parser.GalleryDetailParser;
import com.hippo.ehviewer.client.parser.GalleryPageApiParser;
import com.hippo.ehviewer.client.parser.GalleryPageParser;
import com.hippo.ehviewer.client.parser.GalleryPageUrlParser;
import com.hippo.ehviewer.gallery.GalleryProvider2;
import com.hippo.lib.glgallery.GalleryPageView;
import com.hippo.lib.glgallery.GalleryProvider;
import com.hippo.lib.image.Image;
//import com.hippo.lib.image.Image1;
import com.hippo.streampipe.InputStreamPipe;
import com.hippo.streampipe.OutputStreamPipe;
import com.hippo.unifile.UniFile;
import com.hippo.util.ExceptionUtils;
import com.hippo.util.IoThreadPoolExecutor;
import com.hippo.lib.yorozuya.IOUtils;
import com.hippo.lib.yorozuya.MathUtils;
import com.hippo.lib.yorozuya.OSUtils;
import com.hippo.lib.yorozuya.StringUtils;
import com.hippo.lib.yorozuya.Utilities;
import com.hippo.lib.yorozuya.collect.SparseJLArray;
import com.hippo.lib.yorozuya.thread.PriorityThread;
import com.hippo.lib.yorozuya.thread.PriorityThreadFactory;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Queue;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

public final class SpiderQueen implements Runnable {

    public static final int MODE_READ = 0;
    public static final int MODE_DOWNLOAD = 1;
    public static final int STATE_NONE = 0;
    public static final int STATE_DOWNLOADING = 1;
    public static final int STATE_FINISHED = 2;
    public static final int STATE_FAILED = 3;
    public static final int DECODE_THREAD_NUM = 2;
    public static final String SPIDER_INFO_FILENAME = ".ehviewer";

    public static final String SPIDER_INFO_BACKUP_DIR = "backupDir";
    private static final String TAG = SpiderQueen.class.getSimpleName();
    private static final AtomicInteger sIdGenerator = new AtomicInteger();
    private static final boolean DEBUG_LOG = false;
    private static final boolean DEBUG_PTOKEN = true;
    private static final String[] URL_509_SUFFIX_ARRAY = {
            "/509.gif",
            "/509s.gif"
    };
    private static final SparseJLArray<SpiderQueen> sQueenMap = new SparseJLArray<>();
    @NonNull
    private final OkHttpClient mHttpClient;
    @NonNull
    private final OkHttpClient mHttpImageClient;
    @NonNull
    private final SimpleDiskCache mSpiderInfoCache;
    @NonNull
    private final GalleryInfo mGalleryInfo;
    @NonNull
    private final SpiderDen mSpiderDen;
    private final Object mQueenLock = new Object();
    private final Thread[] mDecodeThreadArray = new Thread[DECODE_THREAD_NUM];
    private final int[] mDecodeIndexArray = new int[DECODE_THREAD_NUM];
    private final Queue<Integer> mDecodeRequestQueue = new LinkedList<>();
    private final Object mWorkerLock = new Object();
    private final Object mPTokenLock = new Object();
    private final AtomicReference<SpiderInfo> mSpiderInfo = new AtomicReference<>();
    private final Queue<Integer> mRequestPTokenQueue = new ConcurrentLinkedQueue<>();
    private final Object mPageStateLock = new Object();
    // Store request page. The index may be invalid
    private final Queue<Integer> mRequestPageQueue = new LinkedList<>();
    // Store preload page. The index may be invalid
    private final Queue<Integer> mRequestPageQueue2 = new LinkedList<>();
    // Store force request page. The index may be invalid
    private final Queue<Integer> mForceRequestPageQueue = new LinkedList<>();
    private final AtomicInteger mDownloadedPages = new AtomicInteger(0);
    private final AtomicInteger mFinishedPages = new AtomicInteger(0);
    private final Object showKeyLock = new Object();
    // Store page error
    private final ConcurrentHashMap<Integer, String> mPageErrorMap = new ConcurrentHashMap<>();
    // Store page download percent
    private final ConcurrentHashMap<Integer, Float> mPagePercentMap = new ConcurrentHashMap<>();
    private final List<OnSpiderListener> mSpiderListeners = new ArrayList<>();
    private final int mWorkerMaxCount;
    private final int mPreloadNumber;
    private final int mDownloadDelay;
    private int mReadReference = 0;
    private int mDownloadReference = 0;
    // It mQueenThread is null, failed or stopped
    @Nullable
    private volatile Thread mQueenThread;
    private ThreadPoolExecutor mWorkerPoolExecutor;
    private int mWorkerCount;
    private volatile int[] mPageStateArray;
    // For download, when it go to mPageStateArray.size(), done
    private volatile int mDownloadPage = -1;
    // For partial downloads: stop downloading at this page index. -1 = download all.
    private int mEndPage = -1;
    // For selected pages download: only download pages at these 0-based indices. null = download sequentially.
    @Nullable
    private int[] mSelectedPages = null;
    private int mSelectedPageIndex = 0;
    private final AtomicReference<String> showKey = new AtomicReference<>();
    private volatile boolean mGot509 = false;
    private final AtomicInteger mRetryPassCount = new AtomicInteger(0);

    private final int downloadTimeout;

    private long receiveBytesBefore;

    private SpiderQueen(EhApplication application, @NonNull GalleryInfo galleryInfo) {
        mHttpClient = EhApplication.getOkHttpClient(application);
        mHttpImageClient = EhApplication.getImageOkHttpClient(application);
        mSpiderInfoCache = EhApplication.getSpiderInfoCache(application);
        mGalleryInfo = galleryInfo;
        mSpiderDen = new SpiderDen(mGalleryInfo);

        mWorkerMaxCount = MathUtils.clamp(Settings.getMultiThreadDownload(), 1, 10);
        mPreloadNumber = MathUtils.clamp(Settings.getPreloadImage(), 0, 100);

        for (int i = 0; i < DECODE_THREAD_NUM; i++) {
            mDecodeIndexArray[i] = GalleryPageView.INVALID_INDEX;
        }

        mWorkerPoolExecutor = new ThreadPoolExecutor(mWorkerMaxCount, mWorkerMaxCount,
                0, TimeUnit.SECONDS, new LinkedBlockingDeque<>(),
                new PriorityThreadFactory(SpiderWorker.class.getSimpleName(), Process.THREAD_PRIORITY_BACKGROUND));
        mDownloadDelay = Settings.getDownloadDelay();
        downloadTimeout = Settings.getDownloadTimeout();
    }

    @UiThread
    public static SpiderQueen obtainSpiderQueen(@NonNull Context context,
                                                @NonNull GalleryInfo galleryInfo, @Mode int mode) {
        return obtainSpiderQueen(context, galleryInfo, mode, -1);
    }

    @UiThread
    public static SpiderQueen obtainSpiderQueen(@NonNull Context context,
                                                @NonNull GalleryInfo galleryInfo, @Mode int mode, int endPage) {
        return obtainSpiderQueen(context, galleryInfo, mode, null, endPage);
    }

    @UiThread
    public static SpiderQueen obtainSpiderQueen(@NonNull Context context,
                                                @NonNull GalleryInfo galleryInfo, @Mode int mode,
                                                @Nullable int[] selectedPages, int endPage) {
        OSUtils.checkMainLoop();

        SpiderQueen queen = sQueenMap.get(galleryInfo.gid);
        if (queen != null && mode == MODE_DOWNLOAD
                && selectedPages != null && selectedPages.length > 0
                && queen.mReadReference == 0 && queen.mDownloadReference == 0) {
            // 释放处于 3s 延迟窗口内、无任何引用的旧阅读实例，避免复用裁剪后的旧 SpiderInfo
            queen.stop();
            sQueenMap.remove(galleryInfo.gid);
            queen = null;
        }
        if (queen == null) {
            EhApplication application = (EhApplication) context.getApplicationContext();
            queen = new SpiderQueen(application, galleryInfo);
            queen.mSelectedPages = selectedPages;
            queen.mEndPage = endPage;
            if (selectedPages != null && selectedPages.length > 0) {
                queen.mSpiderDen.setPageMapping(false, null);
            }
            sQueenMap.put(galleryInfo.gid, queen);
            // Set mode
            queen.setMode(mode);
            queen.tryToEnsureWorkers();
            queen.start();
        } else {
            boolean needAsyncRefreshForSelected = false;
            if (selectedPages != null && selectedPages.length > 0) {
                queen.mSelectedPages = selectedPages;
                queen.mSelectedPageIndex = 0;
                queen.mSpiderDen.setPageMapping(false, null);
                SpiderInfo existingInfo = queen.mSpiderInfo.get();
                int maxSelected = selectedPages[selectedPages.length - 1];
                if (mode == MODE_DOWNLOAD && (existingInfo == null
                        || existingInfo.originalPages != null
                        || existingInfo.pages <= maxSelected
                        || (galleryInfo.pages > 0 && existingInfo.pages != galleryInfo.pages))) {
                    needAsyncRefreshForSelected = true;
                }
            }
            if (endPage > 0) {
                queen.mEndPage = endPage;
            }
            // Set mode（若需刷新完整 SpiderInfo，先置空 mPageStateArray 避免 updateMode 提前以旧长度拉起 Worker）
            if (needAsyncRefreshForSelected) {
                synchronized (queen.mPageStateLock) {
                    queen.mPageStateArray = null;
                }
            }
            queen.setMode(mode);
            if (needAsyncRefreshForSelected) {
                queen.refreshFullSpiderInfoForSelectedPagesAsync(selectedPages);
            } else {
                queen.tryToEnsureWorkers();
            }
            if (mode == MODE_READ) {
                IoThreadPoolExecutor.getInstance().execute(queen::reloadSpiderInfoIfChanged);
            }
        }
        return queen;
    }

    public boolean hasSelectedPages() {
        return mSelectedPages != null && mSelectedPages.length > 0;
    }

    public int getSelectedPagesCount() {
        return mSelectedPages != null ? mSelectedPages.length : 0;
    }

    @Nullable
    public int[] getSelectedPages() {
        return mSelectedPages;
    }

    /**
     * 获取已存在的 SpiderQueen 实例（如果不存在则返回 null）
     * 用于更新内存中的 SpiderInfo 而不创建新实例
     */
    @Nullable
    public static SpiderQueen obtainSpiderQueenIfExists(long gid) {
        return sQueenMap.get(gid);
    }

    public int getEndPage() {
        return mEndPage;
    }

    @Nullable
    public SpiderInfo getSpiderInfo() {
        return mSpiderInfo.get();
    }

    public int getOriginalPage(int index) {
        SpiderInfo info = mSpiderInfo.get();
        if (info != null && info.originalPages != null) {
            if (index >= 0 && index < info.originalPages.length) {
                return info.originalPages[index];
            }
        }
        return -1;
    }

    private void syncPageMappingFlag(@Nullable SpiderInfo spiderInfo) {
        boolean useMapping = mSelectedPages == null
                && spiderInfo != null
                && spiderInfo.originalPages != null
                && spiderInfo.pages == spiderInfo.originalPages.length;
        mSpiderDen.setPageMapping(useMapping, useMapping ? spiderInfo.originalPages : null);
    }

    public static final class SelectedPagesCompletionSnapshot {
        @NonNull
        public final SpiderInfo spiderInfo;
        @NonNull
        public final int[] completedSelectedPages;

        SelectedPagesCompletionSnapshot(@NonNull SpiderInfo spiderInfo, @NonNull int[] completedSelectedPages) {
            this.spiderInfo = spiderInfo;
            this.completedSelectedPages = completedSelectedPages;
        }
    }

    @Nullable
    public synchronized SelectedPagesCompletionSnapshot applySelectedPagesCompletionInMemory(@NonNull Context context) {
        if (mSelectedPages == null) {
            return null;
        }
        int[] completedSelectedPages = mSelectedPages;
        int count = completedSelectedPages.length;
        SpiderInfo spiderInfo = mSpiderInfo.get();
        SelectedPagesCompletionSnapshot snapshot = null;
        if (spiderInfo != null) {
            spiderInfo.pages = count;
            spiderInfo.originalPages = completedSelectedPages;
            spiderInfo.pendingPages = null;

            // 重新映射 pTokenMap 到连续 0-based 局部索引
            SparseArray<String> oldTokens = spiderInfo.pTokenMap;
            SparseArray<String> newTokens = new SparseArray<>(count);
            if (oldTokens != null) {
                for (int i = 0; i < count; i++) {
                    String token = oldTokens.get(completedSelectedPages[i]);
                    if (token != null) {
                        newTokens.put(i, token);
                    }
                }
            }
            spiderInfo.pTokenMap = newTokens;

            SpiderInfo copy = new SpiderInfo();
            copy.startPage = spiderInfo.startPage;
            copy.gid = spiderInfo.gid;
            copy.token = spiderInfo.token;
            copy.pages = spiderInfo.pages;
            copy.previewPages = spiderInfo.previewPages;
            copy.previewPerPage = spiderInfo.previewPerPage;
            copy.pTokenMap = newTokens.clone();
            copy.originalPages = completedSelectedPages.clone();
            copy.pendingPages = null;
            snapshot = new SelectedPagesCompletionSnapshot(copy, completedSelectedPages.clone());

            // 同步更新仓库内存缓存，确保紧接着进入阅读器立即生效
            EhApplication.getSpiderInfoRepository(context).saveCompletedPageMappingInMemoryOnly(copy, snapshot.completedSelectedPages);
        }
        mSelectedPages = null;
        mSelectedPageIndex = 0;
        syncPageMappingFlag(spiderInfo);
        if (mReadReference > 0 && spiderInfo != null) {
            synchronized (mPageStateLock) {
                mPageStateArray = new int[count];
            }
            notifyGetPages(count);
        }
        return snapshot;
    }

    public static void persistSelectedPagesCompletion(@NonNull Context context,
                                                      @NonNull GalleryInfo galleryInfo,
                                                      @NonNull SelectedPagesCompletionSnapshot snapshot,
                                                      boolean persistMappingToDb) {
        UniFile downloadDir = SpiderDen.getGalleryDownloadDir(galleryInfo);
        if (downloadDir != null && downloadDir.isDirectory()) {
            UniFile file = downloadDir.createFile(SPIDER_INFO_FILENAME);
            if (file != null) {
                try {
                    snapshot.spiderInfo.write(file.openOutputStream());
                } catch (Throwable e) {
                    Log.e(TAG, "Failed to write " + SPIDER_INFO_FILENAME + " in downloadDir", e);
                }
            }
            // 若此前下载过更多页，清理不在本次选定范围内的旧散图，保持文件夹/CBZ与映射一致
            if (!com.hippo.ehviewer.util.CbzUtils.isCbzMode(downloadDir)) {
                pruneUnselectedImageFiles(downloadDir, snapshot.completedSelectedPages);
            }
        }

        writeSpiderInfoToCache(context, galleryInfo.gid, snapshot.spiderInfo);
        if (persistMappingToDb) {
            EhApplication.getSpiderInfoRepository(context)
                    .saveCompletedPageMapping(snapshot.spiderInfo, snapshot.completedSelectedPages);
        }
    }

    private static void pruneUnselectedImageFiles(@NonNull UniFile downloadDir, @NonNull int[] selectedPages) {
        Set<Integer> keepOneBased = new HashSet<>(selectedPages.length);
        for (int idx : selectedPages) {
            if (idx >= 0) {
                keepOneBased.add(idx + 1);
            }
        }
        UniFile[] files = downloadDir.listFiles();
        if (files == null) {
            return;
        }
        for (UniFile file : files) {
            if (file == null || !file.isFile()) {
                continue;
            }
            String name = file.getName();
            if (name == null || name.length() <= 8) {
                continue;
            }
            String lower = name.toLowerCase(java.util.Locale.US);
            if (!StringUtils.endsWith(lower, GalleryProvider2.SUPPORT_IMAGE_EXTENSIONS)) {
                continue;
            }
            try {
                int pageNum = Integer.parseInt(name.substring(0, 8));
                if (!keepOneBased.contains(pageNum)) {
                    file.delete();
                }
            } catch (NumberFormatException ignored) {
            }
        }
    }

    public synchronized void postProcessSelectedPagesCompletion(@Nullable UniFile downloadDir) {
        EhApplication app = EhApplication.getInstance();
        SelectedPagesCompletionSnapshot snapshot = applySelectedPagesCompletionInMemory(app);
        if (snapshot != null) {
            persistSelectedPagesCompletion(app, mGalleryInfo, snapshot, true);
        }
    }

    private void refreshFullSpiderInfoForSelectedPagesAsync(@NonNull int[] selectedPages) {
        IoThreadPoolExecutor.getInstance().execute(() -> {
            if (mQueenThread == null || Thread.currentThread().isInterrupted()) {
                return;
            }
            SpiderInfo fresh = readSpiderInfoFromInternet();
            if (fresh != null) {
                fresh.originalPages = null;
                fresh.pendingPages = selectedPages;
                mSpiderInfo.set(fresh);
                syncPageMappingFlag(fresh);
                writeSpiderInfoToLocal(fresh);
                synchronized (mPageStateLock) {
                    mPageStateArray = new int[fresh.pages];
                    mDownloadedPages.set(0);
                    mFinishedPages.set(0);
                    mPageErrorMap.clear();
                    mPagePercentMap.clear();
                }
                notifyGetPages(fresh.pages);
                ensureWorkers();
                return;
            }
            SpiderInfo fallback = mSpiderInfo.get();
            if (fallback != null && fallback.pages > 0) {
                synchronized (mPageStateLock) {
                    mPageStateArray = new int[fallback.pages];
                    mDownloadedPages.set(0);
                    mFinishedPages.set(0);
                    mPageErrorMap.clear();
                    mPagePercentMap.clear();
                }
                ensureWorkers();
            } else {
                notifyFinish();
            }
        });
    }

    /**
     * 更新内存中 SpiderInfo 的 pages 和 startPage 字段
     * 用于防止后续写入时覆盖已更新的页数和阅读进度
     */
    public synchronized void updateSpiderInfoPages(int newPages, int newStartPage) {
        SpiderInfo spiderInfo = mSpiderInfo.get();
        if (spiderInfo != null) {
            spiderInfo.pages = newPages;
            spiderInfo.startPage = newStartPage;
            if (spiderInfo.originalPages != null && spiderInfo.originalPages.length > newPages && newPages >= 0) {
                spiderInfo.originalPages = Arrays.copyOf(spiderInfo.originalPages, newPages);
                syncPageMappingFlag(spiderInfo);
            }
            Log.d(TAG, "Updated SpiderInfo in memory: pages=" + newPages + ", startPage=" + newStartPage + " for gid=" + mGalleryInfo.gid);

            // 异步写入到本地文件，确保持久化
            new AsyncTask<Void, Void, Void>() {
                @Override
                protected Void doInBackground(Void... params) {
                    writeSpiderInfoToLocal(spiderInfo);
                    return null;
                }
            }.executeOnExecutor(IoThreadPoolExecutor.getInstance());
        }
    }

    /**
     * Reset the in-memory reading progress for an existing gallery reader.
     * The caller runs on the main thread, alongside the queen map lifecycle.
     */
    @UiThread
    public static void resetReadingProgress(long gid) {
        SpiderQueen queen = sQueenMap.get(gid);
        if (queen == null) {
            return;
        }
        SpiderInfo spiderInfo = queen.mSpiderInfo.get();
        if (spiderInfo != null) {
            spiderInfo.startPage = 0;
        }
    }

    public static int findStartPage(@NonNull Context context, @NonNull GalleryInfo galleryInfo) {
        SpiderInfo fromCache = readSpiderInfoFromCache(context, galleryInfo.gid);
        int startPage = 0;
        if (isValidSpiderInfo(fromCache, galleryInfo)) {
            startPage = fromCache.startPage;
        }

        try {
            boolean isOnSmb = SmbStorageTracker.INSTANCE.isOnSmb(galleryInfo.gid);
            SpiderInfo fromRepo = EhApplication.getSpiderInfoRepository(context).get(galleryInfo, isOnSmb);
            if (isValidSpiderInfo(fromRepo, galleryInfo)) {
                startPage = Math.max(startPage, fromRepo.startPage);
                if (fromCache == null && startPage > 0) {
                    writeSpiderInfoToCache(context, galleryInfo.gid, fromRepo);
                }
            }
        } catch (Throwable e) {
            ExceptionUtils.throwIfFatal(e);
        }

        return startPage;
    }

    private static void writeSpiderInfoToCache(@NonNull Context context, long gid, @NonNull SpiderInfo spiderInfo) {
        try {
            EhApplication application = (EhApplication) context.getApplicationContext();
            SimpleDiskCache cache = EhApplication.getSpiderInfoCache(application);
            OutputStreamPipe pipe = cache.getOutputStreamPipe(Long.toString(gid));
            pipe.obtain();
            try {
                spiderInfo.write(pipe.open());
            } finally {
                pipe.close();
                pipe.release();
            }
        } catch (Throwable e) {
            ExceptionUtils.throwIfFatal(e);
        }
    }

    @Nullable
    private static SpiderInfo readSpiderInfoFromCache(@NonNull Context context, long gid) {
        EhApplication application = (EhApplication) context.getApplicationContext();
        SimpleDiskCache cache = EhApplication.getSpiderInfoCache(application);
        InputStreamPipe pipe = cache.getInputStreamPipe(Long.toString(gid));
        if (pipe == null) {
            return null;
        }
        try {
            pipe.obtain();
            return SpiderInfo.read(pipe.open());
        } catch (IOException ignore) {
            return null;
        } finally {
            pipe.close();
            pipe.release();
        }
    }

    private static boolean isValidSpiderInfo(@Nullable SpiderInfo spiderInfo,
            @NonNull GalleryInfo galleryInfo) {
        if (spiderInfo == null || spiderInfo.gid != galleryInfo.gid || spiderInfo.pages <= 0) {
            return false;
        }
        if (TextUtils.isEmpty(galleryInfo.token) || TextUtils.isEmpty(spiderInfo.token)) {
            return true;
        }
        return TextUtils.equals(spiderInfo.token, galleryInfo.token);
    }

    @UiThread
    public static void releaseSpiderQueen(@NonNull SpiderQueen queen, @Mode int mode) {
        OSUtils.checkMainLoop();

        // Sync progress to SMB before releasing read mode
        if (mode == MODE_READ) {
            queen.syncProgressToSmb();
        }

        // Clear mode
        queen.clearMode(mode);

        if (queen.mReadReference == 0 && queen.mDownloadReference == 0) {
            // Stop and remove if there is no reference
            queen.stop();
            sQueenMap.remove(queen.mGalleryInfo.gid);
        }
    }

    public static boolean contain(int[] array, int value) {
        for (int v : array) {
            if (v == value) {
                return true;
            }
        }
        return false;
    }

    public void addOnSpiderListener(OnSpiderListener listener) {
        synchronized (mSpiderListeners) {
            mSpiderListeners.add(listener);
        }
    }

    public void removeOnSpiderListener(OnSpiderListener listener) {
        synchronized (mSpiderListeners) {
            mSpiderListeners.remove(listener);
        }
    }

    private void notifyGetPages(int pages) {
        synchronized (mSpiderListeners) {
            for (OnSpiderListener listener : mSpiderListeners) {
                listener.onGetPages(pages);
            }
        }
    }

    private void notifyGet509(int index) {
        mGot509 = true;
        synchronized (mSpiderListeners) {
            for (OnSpiderListener listener : mSpiderListeners) {
                listener.onGet509(index);
            }
        }
    }

    private void notifyPageDownload(int index, long contentLength, long receivedSize, int bytesRead) {
        synchronized (mSpiderListeners) {
            for (OnSpiderListener listener : mSpiderListeners) {
                listener.onPageDownload(index, contentLength, receivedSize, bytesRead);
            }
        }
    }

    private int getSelectedPagesFinishedCount() {
        int[] sp = mSelectedPages;
        int[] pa = mPageStateArray;
        if (sp == null || pa == null) return 0;
        int count = 0;
        synchronized (mPageStateLock) {
            for (int idx : sp) {
                if (idx >= 0 && idx < pa.length && pa[idx] == STATE_FINISHED) {
                    count++;
                }
            }
        }
        return count;
    }

    private int getSelectedPagesDownloadedCount() {
        int[] sp = mSelectedPages;
        int[] pa = mPageStateArray;
        if (sp == null || pa == null) return 0;
        int count = 0;
        synchronized (mPageStateLock) {
            for (int idx : sp) {
                if (idx >= 0 && idx < pa.length && isStateDone(pa[idx])) {
                    count++;
                }
            }
        }
        return count;
    }

    private void notifyPageSuccess(int index) {
        int size = -1;
        int finished;
        int downloaded;
        if (mSelectedPages != null) {
            size = mSelectedPages.length;
            finished = getSelectedPagesFinishedCount();
            downloaded = getSelectedPagesDownloadedCount();
        } else {
            int[] temp = mPageStateArray;
            if (temp != null) {
                size = temp.length;
            }
            finished = mFinishedPages.get();
            downloaded = mDownloadedPages.get();
        }
        synchronized (mSpiderListeners) {
            for (OnSpiderListener listener : mSpiderListeners) {
                listener.onPageSuccess(index, finished, downloaded, size);
            }
        }
    }

    private void notifyPageFailure(int index, String error) {
        int size = -1;
        int finished;
        int downloaded;
        if (mSelectedPages != null) {
            size = mSelectedPages.length;
            finished = getSelectedPagesFinishedCount();
            downloaded = getSelectedPagesDownloadedCount();
        } else {
            int[] temp = mPageStateArray;
            if (temp != null) {
                size = temp.length;
            }
            finished = mFinishedPages.get();
            downloaded = mDownloadedPages.get();
        }
        synchronized (mSpiderListeners) {
            for (OnSpiderListener listener : mSpiderListeners) {
                listener.onPageFailure(index, error, finished, downloaded, size);
            }
        }
    }

    private void notifyFinish() {
        int size = -1;
        int finished;
        int downloaded;
        if (mSelectedPages != null) {
            size = mSelectedPages.length;
            finished = getSelectedPagesFinishedCount();
            downloaded = getSelectedPagesDownloadedCount();
        } else {
            int[] temp = mPageStateArray;
            if (temp != null) {
                size = temp.length;
            }
            finished = mFinishedPages.get();
            downloaded = mDownloadedPages.get();
        }
        synchronized (mSpiderListeners) {
            for (OnSpiderListener listener : mSpiderListeners) {
                listener.onFinish(finished, downloaded, size);
            }
        }
    }

    private void notifyGetImageSuccess(int index, Image image) {
        synchronized (mSpiderListeners) {
            for (OnSpiderListener listener : mSpiderListeners) {
                listener.onGetImageSuccess(index, image);
            }
        }
    }

    private void notifyGetImageFailure(int index, String error) {
        if (error == null) {
            error = GetText.getString(R.string.error_unknown);
        }
        synchronized (mSpiderListeners) {
            for (OnSpiderListener listener : mSpiderListeners) {
                listener.onGetImageFailure(index, error);
            }
        }
    }

    private void updateMode() {
        int mode;
        if (mDownloadReference > 0) {
            mode = MODE_DOWNLOAD;
        } else {
            mode = MODE_READ;
        }

        mSpiderDen.setMode(mode);

        // Update download page
        boolean intoDownloadMode = false;
        synchronized (mRequestPageQueue) {
            if (mode == MODE_DOWNLOAD) {
                if (mDownloadPage < 0) {
                    mDownloadPage = 0;
                    intoDownloadMode = true;
                }
            } else {
                mDownloadPage = -1;
            }
        }

        if (intoDownloadMode && mPageStateArray != null) {
            mRetryPassCount.set(0);
            mGot509 = false;
            // Clear download state
            synchronized (mPageStateLock) {
                int[] temp = mPageStateArray;
                for (int i = 0, n = temp.length; i < n; i++) {
                    int oldState = temp[i];
                    if (STATE_DOWNLOADING != oldState) {
                        temp[i] = STATE_NONE;
                    }
                }
                mDownloadedPages.lazySet(0);
                mFinishedPages.lazySet(0);
                mPageErrorMap.clear();
                mPagePercentMap.clear();
            }
            // Ensure download workers
            ensureWorkers();
        }
    }

    private void setMode(@Mode int mode) {
        switch (mode) {
            case MODE_READ:
                mReadReference++;
                break;
            case MODE_DOWNLOAD:
                mDownloadReference++;
                break;
        }

        if (mDownloadReference > 1) {
            throw new IllegalStateException("mDownloadReference can't more than 0");
        }

        updateMode();
    }

    private void clearMode(@Mode int mode) {
        switch (mode) {
            case MODE_READ:
                mReadReference--;
                break;
            case MODE_DOWNLOAD:
                mDownloadReference--;
                break;
        }

        if (mReadReference < 0 || mDownloadReference < 0) {
            throw new IllegalStateException("Mode reference < 0");
        }

        updateMode();
    }

    private void start() {
        Thread queenThread = new PriorityThread(this, TAG + '-' + sIdGenerator.incrementAndGet(),
                Process.THREAD_PRIORITY_BACKGROUND);
        mQueenThread = queenThread;
        queenThread.start();
    }

    private void stop() {
        Thread queenThread = mQueenThread;
        if (queenThread != null) {
            queenThread.interrupt();
            mQueenThread = null;
        }
        // 释放本地 CBZ 随机访问句柄
        try {
            mSpiderDen.closeCbzZipFile();
        } catch (Throwable ignore) {
            // Ignore
        }
    }

    public int size() {
        if (mQueenThread == null) {
            return GalleryProvider.STATE_ERROR;
        } else if (mPageStateArray == null) {
            return GalleryProvider.STATE_WAIT;
        } else {
            return mPageStateArray.length;
        }
    }

    private volatile String mInitError;

    public String getError() {
        if (mQueenThread == null) {
            return mInitError != null ? mInitError : "Error";
        } else {
            return null;
        }
    }

    public Object forceRequest(int index) {
        return request(index, true, true, false);
    }

    public Object request(int index) {
        return request(index, true, false, true);
    }

    private int getPageState(int index) {
        synchronized (mPageStateLock) {
            if (mPageStateArray != null && index >= 0 && index < mPageStateArray.length) {
                return mPageStateArray[index];
            } else {
                return STATE_NONE;
            }
        }
    }

    private void tryToEnsureWorkers() {
        boolean startWorkers = false;
        synchronized (mRequestPageQueue) {
            if (mPageStateArray != null &&
                    (!mForceRequestPageQueue.isEmpty() ||
                            !mRequestPageQueue.isEmpty() ||
                            !mRequestPageQueue2.isEmpty() ||
                            (mSelectedPages != null && mSelectedPageIndex < mSelectedPages.length) ||
                            (mSelectedPages == null && mDownloadPage >= 0 && mDownloadPage < mPageStateArray.length
                            && (mEndPage < 0 || mDownloadPage < mEndPage)))) {
                startWorkers = true;
            }
        }

        if (startWorkers) {
            ensureWorkers();
        }
    }

    public void cancelRequest(int index) {
        if (mQueenThread == null) {
            return;
        }

        synchronized (mRequestPageQueue) {
            mRequestPageQueue.remove(index);
        }
        synchronized (mDecodeRequestQueue) {
            mDecodeRequestQueue.remove(index);
        }
    }

    /**
     * @return String for error<br>
     * Float for download percent<br>
     * null for wait
     */
    private Object request(int index, boolean ignoreError, boolean force, boolean addNeighbor) {
        if (mQueenThread == null) {
            return null;
        }

        // Get page state
        int state = getPageState(index);

        // Fix state for force
        if ((force && (state == STATE_FINISHED || state == STATE_FAILED)) ||
                (ignoreError && state == STATE_FAILED)) {
            // Update state to none at once
            updatePageState(index, STATE_NONE);
            state = STATE_NONE;
        }

        // Add to request
        synchronized (mRequestPageQueue) {
            if (state == STATE_NONE) {
                if (force) {
                    mForceRequestPageQueue.add(index);
                } else {
                    mRequestPageQueue.add(index);
                }
            }

            // Add next some pages to request queue
            if (addNeighbor) {
                mRequestPageQueue2.clear();
                int[] pageStateArray = mPageStateArray;
                int size;
                if (pageStateArray != null) {
                    size = pageStateArray.length;
                } else {
                    size = Integer.MAX_VALUE;
                }
                for (int i = index + 1, n = index + 1 + mPreloadNumber; i < n && i < size; i++) {
                    if (STATE_NONE == getPageState(i)) {
                        mRequestPageQueue2.add(i);
                    }
                }
            }
        }

        Object result;

        switch (state) {
            default:
            case STATE_NONE:
                result = null;
                break;
            case STATE_DOWNLOADING:
                result = mPagePercentMap.get(index);
                break;
            case STATE_FAILED:
                String error = mPageErrorMap.get(index);
                if (error == null) {
                    error = GetText.getString(R.string.error_unknown);
                }
                result = error;
                break;
            case STATE_FINISHED:
                synchronized (mDecodeRequestQueue) {
                    if (!contain(mDecodeIndexArray, index) && !mDecodeRequestQueue.contains(index)) {
                        mDecodeRequestQueue.add(index);
                        mDecodeRequestQueue.notify();
                    }
                }
                result = null;
                break;
        }

        tryToEnsureWorkers();

        return result;
    }

    private void ensureWorkers() {
        synchronized (mWorkerLock) {
            if (null == mWorkerPoolExecutor) {
                Log.e(TAG, "Try to start worker after stopped");
                return;
            }

            try {
                for (; mWorkerCount < mWorkerMaxCount; mWorkerCount++) {
                    mWorkerPoolExecutor.execute(new SpiderWorker());
                }
            } catch (OutOfMemoryError outOfMemoryError) {
                Analytics.recordException(outOfMemoryError);
                notifyFinish();
            }
        }
    }

    public boolean save(int index, @NonNull UniFile file) {
        int state = getPageState(index);
        if (STATE_FINISHED != state) {
            return false;
        }

        InputStreamPipe pipe = mSpiderDen.openInputStreamPipe(index);
        if (null == pipe) {
            return false;
        }

        OutputStream os = null;
        try {
            os = file.openOutputStream();
            pipe.obtain();
            IOUtils.copy(pipe.open(), os);
            return true;
        } catch (IOException e) {
            return false;
        } finally {
            pipe.close();
            pipe.release();
            IOUtils.closeQuietly(os);
        }
    }

    @Nullable
    public UniFile save(int index, @NonNull UniFile dir, @NonNull String filename) {
        int state = getPageState(index);
        if (STATE_FINISHED != state) {
            return null;
        }

        InputStreamPipe pipe = mSpiderDen.openInputStreamPipe(index);
        if (null == pipe) {
            return null;
        }

        OutputStream os = null;
        try {
            pipe.obtain();

            // Get dst file
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(pipe.open(), null, options);
            pipe.close();
            String extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(options.outMimeType);
            UniFile dst = dir.subFile(null != extension ? filename + "." + extension : filename);
            if (null == dst) {
                return null;
            }

            // Copy
            os = dst.openOutputStream();
            IOUtils.copy(pipe.open(), os);
            return dst;
        } catch (IOException e) {
            return null;
        } finally {
            pipe.close();
            pipe.release();
            IOUtils.closeQuietly(os);
        }
    }

    @Nullable
    public String getExtension(int index) {
        int state = getPageState(index);
        if (STATE_FINISHED != state) {
            return null;
        }

        InputStreamPipe pipe = mSpiderDen.openInputStreamPipe(index);
        if (null == pipe) {
            return null;
        }

        OutputStream os = null;
        try {
            pipe.obtain();

            // Get dst file
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(pipe.open(), null, options);
            pipe.close();

            return MimeTypeMap.getSingleton().getExtensionFromMimeType(options.outMimeType);
        } catch (IOException e) {
            return null;
        } finally {
            pipe.close();
            pipe.release();
            IOUtils.closeQuietly(os);
        }
    }

    public int getStartPage() {
        SpiderInfo spiderInfo = readSpiderInfoFromLocal();
        if (spiderInfo != null) {
            mSpiderInfo.lazySet(spiderInfo);
            return spiderInfo.startPage;
        } else {
            return 0;
        }
    }

    @SuppressLint("StaticFieldLeak")
    public void putStartPage(int page) {
        SpiderInfo spiderInfo = mSpiderInfo.get();
        if (spiderInfo == null) {
            spiderInfo = readSpiderInfoFromLocal();
            if (spiderInfo != null) {
                mSpiderInfo.lazySet(spiderInfo);
            }
        }
        if (spiderInfo != null) {
            spiderInfo.startPage = page;
            final SpiderInfo infoToWrite = spiderInfo;
            new AsyncTask<Void, Void, Void>() {
                @Override
                protected Void doInBackground(Void... params) {
                    writeSpiderInfoToLocal(infoToWrite);
                    return null;
                }
            }.executeOnExecutor(IoThreadPoolExecutor.Companion.getInstance());
        }
    }

    private synchronized SpiderInfo readSpiderInfoFromLocal() {
        return readSpiderInfoFromLocal(false);
    }

    private synchronized SpiderInfo readSpiderInfoFromLocal(boolean forceReload) {
        if (!forceReload) {
            SpiderInfo spiderInfo = mSpiderInfo.get();
            if (spiderInfo != null) {
                return spiderInfo;
            }
        }

        SpiderInfo fromDownload = null;
        UniFile downloadDir = mSpiderDen.getDownloadDir();
        if (downloadDir != null) {
            UniFile file = downloadDir.findFile(SPIDER_INFO_FILENAME);
            if (file == null) {
                file = downloadDir.subFile(SPIDER_INFO_FILENAME);
                if (!file.exists()) {
                    file = null;
                }
            }
            if (file != null) {
                SpiderInfo read = SpiderInfo.read(file);
                if (isValidSpiderInfo(read, mGalleryInfo)) {
                    fromDownload = read;
                }
            }
        }

        SpiderInfo fromCache = readSpiderInfoFromCache(mGalleryInfo.gid);
        if (!isValidSpiderInfo(fromCache, mGalleryInfo)) {
            fromCache = null;
        }

        // Read from SMB (.ehviewer file in the SMB-mapped directory)
        // 关键防护：绝不能在 Android 主线程执行 SMB 网络请求，否则触发 NetworkOnMainThreadException 或导致 ANR
        SpiderInfo fromSmb = null;
        if (Looper.myLooper() != Looper.getMainLooper() && SmbStorageTracker.INSTANCE.isOnSmb(mGalleryInfo.gid)) {
            fromSmb = readSpiderInfoFromSmb();
            if (!isValidSpiderInfo(fromSmb, mGalleryInfo)) {
                fromSmb = null;
            }
        }

        // Layer 2.5: database fallback when local file is missing
        SpiderInfo fromDb = null;
        if (fromDownload == null && fromCache == null) {
            fromDb = EhApplication.getSpiderInfoRepository(EhApplication.getInstance())
                    .getFromDbOnly(mGalleryInfo.gid);
            if (!isValidSpiderInfo(fromDb, mGalleryInfo)) {
                fromDb = null;
            }
        }

        // Merge: prefer download dir, supplement with cache startPage, fallback to DB then SMB
        SpiderInfo best = fromDownload;
        if (best == null) {
            best = fromCache;
        } else if (fromCache != null) {
            best.startPage = Math.max(best.startPage, fromCache.startPage);
        }
        if (best == null) {
            best = fromDb;
        }
        if (best == null) {
            best = fromSmb;
        }
        if (best != null && best.originalPages == null) {
            int[] dbOriginalPages = EhApplication.getSpiderInfoRepository(EhApplication.getInstance())
                    .getOriginalPages(mGalleryInfo.gid);
            if (dbOriginalPages != null && best.pages == dbOriginalPages.length) {
                best.originalPages = dbOriginalPages;
            }
        }
        return best;
    }

    public synchronized void reloadSpiderInfoIfChanged() {
        SpiderInfo latest = readSpiderInfoFromLocal(true);
        if (latest != null) {
            SpiderInfo current = mSpiderInfo.get();
            boolean changed = current == null
                    || latest.pages != current.pages
                    || !Arrays.equals(latest.originalPages, current.originalPages);
            if (changed) {
                mSpiderInfo.set(latest);
                syncPageMappingFlag(latest);
                synchronized (mPageStateLock) {
                    if (mPageStateArray == null || mPageStateArray.length != latest.pages) {
                        mPageStateArray = new int[latest.pages];
                    }
                }
                notifyGetPages(latest.pages);
            }
        }
    }

    @Nullable
    private SpiderInfo readSpiderInfoFromCache(long gid) {
        InputStreamPipe pipe = mSpiderInfoCache.getInputStreamPipe(Long.toString(gid));
        if (pipe == null) {
            return null;
        }
        try {
            pipe.obtain();
            return SpiderInfo.read(pipe.open());
        } catch (IOException e) {
            return null;
        } finally {
            pipe.close();
            pipe.release();
        }
    }

    /**
     * 尝试从 SMB 上的映射目录读取 .ehviewer 文件
     */
    @Nullable
    private SpiderInfo readSpiderInfoFromSmb() {
        Client.Target dirTarget = SmbPathResolver.resolve(mGalleryInfo.gid);
        if (dirTarget == null) {
            if (DEBUG_LOG) {
                Log.d(TAG, "SMB SpiderInfo: no path resolved for gid=" + mGalleryInfo.gid);
            }
            return null;
        }
        String base = dirTarget.getPathInShare();
        String rel = base.isEmpty() ? SPIDER_INFO_FILENAME : (base + "\\" + SPIDER_INFO_FILENAME);
        Client.Target target = new Client.Target(dirTarget.getAuthority(), dirTarget.getShare(), rel);
        try {
            java.io.InputStream is = Client.INSTANCE.openInputStream(target);
            try {
                SpiderInfo info = SpiderInfo.read(is);
                if (isValidSpiderInfo(info, mGalleryInfo)) {
                    Log.i(TAG, "SpiderInfo loaded from SMB for gid=" + mGalleryInfo.gid);
                    return info;
                }
            } finally {
                com.hippo.lib.yorozuya.IOUtils.closeQuietly(is);
            }
        } catch (Throwable e) {
            Log.w(TAG, "SMB SpiderInfo read failed for gid=" + mGalleryInfo.gid + ": " + e.getMessage());
        }
        return null;
    }

    private void readPreviews(String body, int index, SpiderInfo spiderInfo) throws ParseException {
        spiderInfo.pages = GalleryDetailParser.parsePages(body);
        spiderInfo.previewPages = GalleryDetailParser.parsePreviewPages(body);
        PreviewSet previewSet = GalleryDetailParser.parsePreviewSet(body);

        if (previewSet.size() > 0) {
            if (index == 0) {
                spiderInfo.previewPerPage = previewSet.size();
            } else {
                spiderInfo.previewPerPage = previewSet.getPosition(0) / index;
            }
        }

        for (int i = 0, n = previewSet.size(); i < n; i++) {
            GalleryPageUrlParser.Result result = GalleryPageUrlParser.parse(previewSet.getPageUrlAt(i));
            if (result != null) {
                synchronized (mPTokenLock) {
                    spiderInfo.pTokenMap.put(result.page, result.pToken);
                }
            }
        }
    }

    private SpiderInfo readSpiderInfoFromInternet() {
        for (int attempt = 0; attempt < 3; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                return null;
            }
            try {
                SpiderInfo spiderInfo = new SpiderInfo();
                spiderInfo.gid = mGalleryInfo.gid;
                spiderInfo.token = mGalleryInfo.token;

                Request request = new EhRequestBuilder(EhUrl.getGalleryDetailUrl(
                        mGalleryInfo.gid, mGalleryInfo.token, 0, false), EhUrl.getReferer()).build();
                Response response = mHttpClient.newCall(request).execute();
                String body = response.body().string();

                spiderInfo.pages = GalleryDetailParser.parsePages(body);
                spiderInfo.pTokenMap = new SparseArray<>(spiderInfo.pages);
                readPreviews(body, 0, spiderInfo);
                return spiderInfo;
            } catch (Throwable e) {
                ExceptionUtils.throwIfFatal(e);
                Log.w(TAG, "readSpiderInfoFromInternet attempt " + (attempt + 1) + " failed for gid=" + mGalleryInfo.gid, e);
                if (attempt < 2 && !Thread.currentThread().isInterrupted()) {
                    try {
                        Thread.sleep(1500);
                    } catch (InterruptedException ie) {
                        return null;
                    }
                } else {
                    Analytics.recordException(e);
                }
            }
        }
        return null;
    }

    private String getPTokenFromInternet(int index) {
        SpiderInfo spiderInfo = mSpiderInfo.get();
        if (spiderInfo == null) {
            return null;
        }

        // Check previewIndex
        int previewIndex;
        if (spiderInfo.previewPerPage > 0) {
            previewIndex = index / spiderInfo.previewPerPage;
        } else {
            previewIndex = 0;
        }
        if (spiderInfo.previewPages > 0) {
            previewIndex = Math.min(previewIndex, spiderInfo.previewPages - 1);
        }

        try {
            String url = EhUrl.getGalleryDetailUrl(
                    mGalleryInfo.gid, mGalleryInfo.token, previewIndex, false);
            String referer = EhUrl.getReferer();
            if (DEBUG_PTOKEN) {
                Log.d(TAG, "index " + index + ", previewIndex " + previewIndex +
                        ", previewPerPage " + spiderInfo.previewPerPage + ", url " + url);
            }
            Request request = new EhRequestBuilder(url, referer).build();
            Response response = mHttpClient.newCall(request).execute();
            String body = response.body().string();
            readPreviews(body, previewIndex, spiderInfo);
            // Re-cap pages after readPreviews overwrites it (partial download fix)
            if (mEndPage > 0 && spiderInfo.pages > mEndPage) {
                spiderInfo.pages = mEndPage;
            } else if (mSelectedPages == null && spiderInfo.originalPages != null && spiderInfo.pages > spiderInfo.originalPages.length) {
                spiderInfo.pages = spiderInfo.originalPages.length;
            }

            // Save to local
            writeSpiderInfoToLocal(spiderInfo);

            String pToken;
            synchronized (mPTokenLock) {
                pToken = spiderInfo.pTokenMap.get(index);
            }
            return pToken;
        } catch (Throwable e) {
            ExceptionUtils.throwIfFatal(e);
            return null;
        }
    }

    private synchronized void writeSpiderInfoToLocal(@NonNull SpiderInfo spiderInfo) {
        // Sync reading progress into an existing download folder; does not create one.
        UniFile downloadDir = mSpiderDen.getDownloadDir();
        if (downloadDir != null) {
            UniFile file = downloadDir.createFile(SPIDER_INFO_FILENAME);
            try {
                spiderInfo.write(file.openOutputStream());
            } catch (Throwable e) {
                ExceptionUtils.throwIfFatal(e);
                // Ignore
            }
        }

        // Write to cache
        OutputStreamPipe pipe = mSpiderInfoCache.getOutputStreamPipe(Long.toString(mGalleryInfo.gid));
        try {
            pipe.obtain();
            spiderInfo.write(pipe.open());
        } catch (IOException e) {
            // Ignore
        } finally {
            pipe.close();
            pipe.release();
        }

        // Persist to repository database to keep list progress in sync
        try {
            EhApplication.getSpiderInfoRepository(EhApplication.getInstance()).save(spiderInfo, "LOCAL");
        } catch (Throwable ignore) {
            // ignore persistence errors
        }
    }

    /**
     * Sync current reading progress to the SMB .ehviewer file.
     * Called once when exiting the reader, not on every page turn,
     * to avoid frequent SMB writes during reading.
     */
    public void syncProgressToSmb() {
        if (!SmbStorageTracker.INSTANCE.isOnSmb(mGalleryInfo.gid)) {
            return;
        }
        SpiderInfo spiderInfo = mSpiderInfo.get();
        if (spiderInfo == null) {
            return;
        }
        new AsyncTask<Void, Void, Void>() {
            @Override
            protected Void doInBackground(Void... params) {
                try {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    spiderInfo.write(baos);
                    SmbFileHelper.writeSmbFile(mGalleryInfo.gid, SPIDER_INFO_FILENAME, baos.toByteArray());
                } catch (Throwable ignore) {
                    // SMB write failure is non-critical
                }
                return null;
            }
        }.executeOnExecutor(IoThreadPoolExecutor.Companion.getInstance());
    }

    private void runInternal() {
        // Read spider info
        SpiderInfo spiderInfo = readSpiderInfoFromLocal();

        // 若当前为选页下载，且本地 .ehviewer 来自之前的局部下载或信息不完整，需重新拉取完整画廊信息
        if (mSelectedPages != null && mSelectedPages.length > 0 && spiderInfo != null) {
            int maxSelected = mSelectedPages[mSelectedPages.length - 1];
            boolean needsRefresh = spiderInfo.originalPages != null
                    || spiderInfo.pages <= maxSelected
                    || (mGalleryInfo.pages > 0 && spiderInfo.pages != mGalleryInfo.pages)
                    || spiderInfo.pTokenMap == null
                    || spiderInfo.pTokenMap.size() == 0;
            if (needsRefresh) {
                SpiderInfo fresh = readSpiderInfoFromInternet();
                if (fresh != null) {
                    spiderInfo = fresh;
                } else if (spiderInfo.pages <= maxSelected) {
                    spiderInfo = null;
                }
            }
            if (spiderInfo != null) {
                spiderInfo.originalPages = null;
                spiderInfo.pendingPages = mSelectedPages;
            }
        } else if (mSelectedPages == null && mEndPage <= 0 && mDownloadReference > 0 && spiderInfo != null) {
            spiderInfo.originalPages = null;
            spiderInfo.pendingPages = null;
        }

        // Check interrupted
        if (Thread.currentThread().isInterrupted()) {
            return;
        }

        // Spider info from internet
        if (spiderInfo == null) {
            spiderInfo = readSpiderInfoFromInternet();
            if (spiderInfo != null && mSelectedPages != null && mSelectedPages.length > 0) {
                spiderInfo.pendingPages = mSelectedPages;
            }
        }

        // Error! Can't get spiderInfo
        if (spiderInfo == null) {
            mInitError = "无法获取漫画信息(SpiderInfo)，请检查网络连接或SMB配置";
            Log.e(TAG, "Failed to obtain SpiderInfo for gid=" + mGalleryInfo.gid
                    + ", token=" + mGalleryInfo.token + ". Thread will exit.");
            return;
        }
        // For partial downloads, cap pages to endPage before writing and initializing
        if (mEndPage > 0 && spiderInfo.pages > mEndPage) {
            spiderInfo.pages = mEndPage;
        }
        mSpiderInfo.lazySet(spiderInfo);
        syncPageMappingFlag(spiderInfo);

        // Check interrupted
        if (Thread.currentThread().isInterrupted()) {
            return;
        }

        // Write spider info to file
        writeSpiderInfoToLocal(spiderInfo);

        // Check interrupted
        if (Thread.currentThread().isInterrupted()) {
            return;
        }

        // Setup page state
        synchronized (mPageStateLock) {
            mPageStateArray = new int[spiderInfo.pages];
        }

        // Notify get pages
        notifyGetPages(spiderInfo.pages);

        // Ensure worker
        tryToEnsureWorkers();

        // Start decoder
        for (int i = 0; i < DECODE_THREAD_NUM; i++) {
            Thread decoderThread = new PriorityThread(new SpiderDecoder(i),
                    "SpiderDecoder-" + i, Process.THREAD_PRIORITY_DEFAULT);
            mDecodeThreadArray[i] = decoderThread;
            decoderThread.start();
        }

        // handle pToken request
        while (!Thread.currentThread().isInterrupted()) {
            Integer index = mRequestPTokenQueue.poll();

            if (index == null) {
                // No request index, wait here
                synchronized (mQueenLock) {
                    try {
                        mQueenLock.wait();
                    } catch (InterruptedException e) {
                        break;
                    }
                }
                continue;
            }

            // Check it in spider info
            String pToken;
            synchronized (mPTokenLock) {
                pToken = spiderInfo.pTokenMap.get(index);
            }
            if (pToken != null) {
                // Get pToken from spider info, notify worker
                synchronized (mWorkerLock) {
                    mWorkerLock.notifyAll();
                }
                continue;
            }

            // Get pToken from internet
            pToken = getPTokenFromInternet(index);
            if (null == pToken) {
                // Preview size may changed, so try to get pToken twice
                pToken = getPTokenFromInternet(index);
            }

            if (null == pToken) {
                // If failed, set the pToken "failed"
                synchronized (mPTokenLock) {
                    spiderInfo.pTokenMap.put(index, SpiderInfo.TOKEN_FAILED);
                }
            }

            // Notify worker
            synchronized (mWorkerLock) {
                mWorkerLock.notifyAll();
            }
        }
    }

    @Override
    public void run() {
        if (DEBUG_LOG) {
            Log.i(TAG, Thread.currentThread().getName() + ": start");
        }

        runInternal();

        // Set mQueenThread null
        mQueenThread = null;

        // Interrupt decoder
        for (Thread decoderThread : mDecodeThreadArray) {
            if (decoderThread != null) {
                decoderThread.interrupt();
            }
        }

        // Interrupt all workers
        synchronized (mWorkerLock) {
            if (mWorkerPoolExecutor != null) {
                mWorkerPoolExecutor.shutdownNow();
                mWorkerPoolExecutor = null;
            }
        }
        notifyFinish();

        if (DEBUG_LOG) {
            Log.i(TAG, Thread.currentThread().getName() + ": end");
        }
    }

    private void updatePageState(int index, @State int state) {
        updatePageState(index, state, null);
    }

    private boolean isStateDone(int state) {
        return state == STATE_FINISHED || state == STATE_FAILED;
    }

    private void updatePageState(int index, @State int state, String error) {
        int oldState;
        synchronized (mPageStateLock) {
            if (mPageStateArray == null || index < 0 || index >= mPageStateArray.length) {
                return;
            }
            oldState = mPageStateArray[index];
            mPageStateArray[index] = state;

            if (!isStateDone(oldState) && isStateDone(state)) {
                mDownloadedPages.incrementAndGet();
            } else if (isStateDone(oldState) && !isStateDone(state)) {
                mDownloadedPages.decrementAndGet();
            }
            if (oldState != STATE_FINISHED && state == STATE_FINISHED) {
                mFinishedPages.incrementAndGet();
            } else if (oldState == STATE_FINISHED && state != STATE_FINISHED) {
                mFinishedPages.decrementAndGet();
            }

            // Clear
            if (state == STATE_DOWNLOADING || state == STATE_NONE) {
                mPageErrorMap.remove(index);
            } else if (state == STATE_FINISHED || state == STATE_FAILED) {
                mPagePercentMap.remove(index);
            }

            // Get default error
            if (state == STATE_FAILED) {
                if (error == null) {
                    error = GetText.getString(R.string.error_unknown);
                }
                mPageErrorMap.put(index, error);
            }
        }

        // Notify listeners
        if (state == STATE_FAILED) {
            notifyPageFailure(index, error);
        } else if (state == STATE_FINISHED) {
            notifyPageSuccess(index);
        }
    }

    @IntDef({MODE_READ, MODE_DOWNLOAD})
    @Retention(RetentionPolicy.SOURCE)
    public @interface Mode {
    }

    @IntDef({STATE_NONE, STATE_DOWNLOADING, STATE_FINISHED, STATE_FAILED})
    @Retention(RetentionPolicy.SOURCE)
    public @interface State {
    }

    public interface OnSpiderListener {

        void onGetPages(int pages);

        void onGet509(int index);

        /**
         * @param contentLength -1 for unknown
         */
        void onPageDownload(int index, long contentLength, long receivedSize, int bytesRead);

        void onPageSuccess(int index, int finished, int downloaded, int total);

        void onPageFailure(int index, String error, int finished, int downloaded, int total);

        /**
         * All workers end
         */
        void onFinish(int finished, int downloaded, int total);

        void onGetImageSuccess(int index, Image image);

        void onGetImageFailure(int index, String error);
    }

    private static class AutoCloseInputStream extends InputStream {

        private final InputStreamPipe mPipe;
        private final InputStream mIs;

        public AutoCloseInputStream(InputStreamPipe pipe, InputStream is) {
            mPipe = pipe;
            mIs = is;
        }

        @Override
        public int read() throws IOException {
            return mIs.read();
        }

        @Override
        public int read(@NonNull byte[] buffer, int byteOffset, int byteCount) throws IOException {
            return mIs.read(buffer, byteOffset, byteCount);
        }

        @Override
        public void close() throws IOException {
            mPipe.close();
            mPipe.release();
        }
    }

    private class SpiderWorker implements Runnable {
        private Timer downloadSpeedZeroTimeCount;

        private boolean cancelDownload = false;

        private final long mGid;

        public SpiderWorker() {
            mGid = mGalleryInfo.gid;
        }

        private String getPageUrl(long gid, int index, String pToken,
                                  String oldPageUrl, String skipHathKey) {
            String pageUrl;
            if (oldPageUrl != null) {
                pageUrl = oldPageUrl;
            } else {
                pageUrl = EhUrl.getPageUrl(gid, index, pToken);
            }
            // Add skipHathKey
            if (skipHathKey != null) {
                if (pageUrl.contains("?")) {
                    pageUrl += "&nl=" + skipHathKey;
                } else {
                    pageUrl += "?nl=" + skipHathKey;
                }
            }
            return pageUrl;
        }

        private GalleryPageParser.Result fetchPageResultFromHtml(int index, String pageUrl) throws Throwable {
            GalleryPageParser.Result result = EhEngine.getGalleryPage(null, mHttpClient, pageUrl, mGalleryInfo.gid, mGalleryInfo.token);
            if (StringUtils.endsWith(result.imageUrl, URL_509_SUFFIX_ARRAY)) {
                // Get 509
                // Notify listeners
                notifyGet509(index);
                throw new Image509Exception();
            }

            return result;
        }

        private GalleryPageApiParser.Result fetchPageResultFromApi(long gid, int index, String pToken, String showKey, String previousPToken) throws Throwable {
            GalleryPageApiParser.Result result = EhEngine.getGalleryPageApi(null, mHttpClient, gid, index, pToken, showKey, previousPToken);
            if (StringUtils.endsWith(result.imageUrl, URL_509_SUFFIX_ARRAY)) {
                // Get 509
                // Notify listeners
                notifyGet509(index);
                throw new Image509Exception();
            }

            return result;
        }

        // false for stop
        private boolean downloadImage(long gid, int index, String pToken, String previousPToken, boolean force) {
            String skipHathKey = null;
            List<String> skipHathKeys = new ArrayList<>(5);
            String originImageUrl = null;
            String pageUrl = null;
            String error = null;
            boolean forceHtml = false;
            boolean interrupt = false;
            boolean leakSkipHathKey = false;

            for (int i = 0; i < 5; i++) {
                String imageUrl = null;
                String localShowKey;

                // Check show key
                synchronized (showKeyLock) {
                    localShowKey = showKey.get();
                    if (localShowKey == null || forceHtml) {
                        if (leakSkipHathKey) {
                            break;
                        }

                        // Try to get show key
                        pageUrl = getPageUrl(gid, index, pToken, pageUrl, skipHathKey);
                        try {
                            GalleryPageParser.Result result = fetchPageResultFromHtml(index, pageUrl);
                            imageUrl = result.imageUrl;
                            skipHathKey = result.skipHathKey;
                            originImageUrl = result.originImageUrl;
                            localShowKey = result.showKey;

                            if (!TextUtils.isEmpty(skipHathKey)) {
                                if (skipHathKeys.contains(skipHathKey)) {
                                    // Duplicate skip hath key
                                    leakSkipHathKey = true;
                                } else {
                                    skipHathKeys.add(skipHathKey);
                                }
                            } else {
                                leakSkipHathKey = true;
                            }

                            showKey.lazySet(result.showKey);
                        } catch (Image509Exception e) {
                            error = GetText.getString(R.string.error_509);
                            break;
                        } catch (Throwable e) {
                            ExceptionUtils.throwIfFatal(e);
                            error = ExceptionUtils.getReadableString(e);
                            forceHtml = true;
                            if (i < 4 && !Thread.currentThread().isInterrupted()) {
                                try {
                                    Thread.sleep(1000);
                                } catch (InterruptedException ie) {
                                    interrupt = true;
                                    break;
                                }
                                continue;
                            }
                            break;
                        }

                        // Check interrupted
                        if (Thread.currentThread().isInterrupted()) {
                            error = "Interrupted";
                            interrupt = true;
                            break;
                        }
                    }
                }
                if (imageUrl == null) {
                    if (localShowKey == null) {
                        error = "ShowKey error";
                        break;
                    }

                    try {
                        GalleryPageApiParser.Result result = fetchPageResultFromApi(gid, index, pToken, localShowKey, previousPToken);
                        if (result.imageUrl != null) {
                            imageUrl = result.imageUrl;
                        } else {
                            imageUrl = result.otherImageUrl;
                        }
                        skipHathKey = result.skipHathKey;
                        originImageUrl = result.originImageUrl;
                    } catch (Image509Exception e) {
                        error = GetText.getString(R.string.error_509);
                        break;
                    } catch (Throwable e) {
                        if (e instanceof ParseException && "Key mismatch".equals(e.getMessage())) {
                            // Show key is wrong, enter a new loop to get the new show key
                            showKey.compareAndSet(localShowKey, null);
                            continue;
                        } else {
                            ExceptionUtils.throwIfFatal(e);
                            error = ExceptionUtils.getReadableString(e);
                            forceHtml = true;
                            if (i < 4 && !Thread.currentThread().isInterrupted()) {
                                try {
                                    Thread.sleep(500);
                                } catch (InterruptedException ie) {
                                    interrupt = true;
                                    break;
                                }
                                continue;
                            }
                            break;
                        }
                    }

                    // Check interrupted
                    if (Thread.currentThread().isInterrupted()) {
                        error = "Interrupted";
                        interrupt = true;
                        break;
                    }
                }

                String targetImageUrl;
                String referer;
                referer = EhUrl.getPageUrl(gid, index, pToken);
                if (Settings.getDownloadOriginImage() && !TextUtils.isEmpty(originImageUrl)) {
                    targetImageUrl = originImageUrl;
//                    String refNew;
//                    if (targetImageUrl.contains("?")) {
//                        refNew = referer + "&nl=" + skipHathKey;
//                    } else {
//                        refNew = referer + "?nl=" + skipHathKey;
//                    }
                    if (targetImageUrl.contains("?")) {
                        targetImageUrl = targetImageUrl + "&nl=" + skipHathKey;
                    } else {
                        targetImageUrl = targetImageUrl + "?nl=" + skipHathKey;
                    }

                    Call call = mHttpImageClient.newBuilder()
                            .callTimeout(30, TimeUnit.SECONDS).build()
                            .newCall(new EhRequestBuilder(targetImageUrl, referer).build());
                    Response response;
                    try {
                        response = call.execute();
                        targetImageUrl = response.header("location");
                    } catch (IOException | NoSuchElementException e) {
                        error = "GP不足/Insufficient GP";
                        IOException ioException = new IOException("原图链接获取失败", e);
                        Analytics.recordException(ioException);
                        break;
                    }
                } else {
                    targetImageUrl = imageUrl;
                }

                if (targetImageUrl == null) {
                    error = "GP不足/Insufficient GP";
                    break;
                }
                if (DEBUG_LOG) {
                    Log.d(TAG, targetImageUrl);
                }

                // Download image
                InputStream is = null;
                try {

                    if (DEBUG_LOG) {
                        Log.d(TAG, "Start download image " + index);
                    }

                    // disable Call Timeout for image-downloading requests
                    Call call = mHttpClient.newBuilder()
                            .callTimeout(downloadTimeout, TimeUnit.SECONDS).build()
                            .newCall(new EhRequestBuilder(targetImageUrl, referer).build());
                    Response response = call.execute();
                    ResponseBody responseBody = response.body();

                    String responseUrl = null;
                    if (response.networkResponse() != null) {
                        responseUrl = response.networkResponse().request().url().toString();
                    } else if (response.cacheResponse() != null) {
                        responseUrl = response.cacheResponse().request().url().toString();
                    }
                    // 反劫持校验
                    if (!targetImageUrl.equals(responseUrl)) {
                        error = "链接疑似被劫持\nThe link is suspected to be hijacked";
                        response.close();
                        forceHtml = true;
                        continue;
                    }

                    if (response.code() >= 400) {
                        // Maybe 404
                        response.close();
                        error = "Bad code: " + response.code();
                        forceHtml = true;
                        continue;
                    }

                    if (responseBody == null) {
                        error = "Empty response body";
                        forceHtml = true;
                        continue;
                    }

                    // Get extension
                    String extension = null;
                    MediaType mediaType = responseBody.contentType();
                    if (mediaType != null) {
                        extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mediaType.toString());
                        if (extension != null&&!extension.contains(".")){
                            extension= "."+extension;
                        }
                    }
                    // Ensure extension
                    if (!Utilities.contain(GalleryProvider2.SUPPORT_IMAGE_EXTENSIONS, extension)) {
                        extension = GalleryProvider2.SUPPORT_IMAGE_EXTENSIONS[0];
                    }

                    OutputStreamPipe osPipe = null;
                    try {
                        // Get out put pipe
                        osPipe = mSpiderDen.openOutputStreamPipe(index, extension);
                        if (osPipe == null) {
                            // Can't get pipe
                            error = GetText.getString(R.string.error_write_failed);
                            response.close();
                            break;
                        }

                        long contentLength = responseBody.contentLength();
                        is = responseBody.byteStream();
                        osPipe.obtain();
                        OutputStream os = osPipe.open();

                        final byte[] data = new byte[1024 * 4];
                        long receivedSize = 0;

                        while (!Thread.currentThread().isInterrupted()) {
                            int bytesRead = is.read(data);
                            if (bytesRead == -1) {
                                response.close();
                                break;
                            }
                            os.write(data, 0, bytesRead);
                            receivedSize += bytesRead;
                            // Update page percent
                            if (contentLength > 0) {
                                mPagePercentMap.put(index, (float) receivedSize / contentLength);
                            }
                            if (receivedSize == receiveBytesBefore) {
                                if (downloadSpeedZeroTimeCount == null) {
                                    try {
                                        downloadSpeedZeroTimeCount = new Timer();
                                        cancelDownload = false;
                                        downloadSpeedZeroTimeCount.schedule(new TimeCount(), 3000);
                                    } catch (Throwable e) {
                                        Analytics.recordException(e);
                                    }
                                }
                                if (cancelDownload) {
                                    cancelTimeCount();
                                    response.close();
                                    break;
                                }
                            } else {
                                cancelTimeCount();
                                receiveBytesBefore = receivedSize;
                            }
                            // Notify listener
                            notifyPageDownload(index, contentLength, receivedSize, bytesRead);
                        }
                        os.flush();

                        // check download size
                        if (contentLength >= 0) {
                            if (receivedSize < contentLength) {
                                Log.e(TAG, "Can't download all of image data");
                                error = "Incomplete";
                                forceHtml = true;
                                continue;
                            } else if (receivedSize > contentLength) {
                                Log.w(TAG, "Received data is more than contentLength");
                            }
                        }
                    } finally {
                        if (osPipe != null) {
                            osPipe.close();
                            osPipe.release();
                        }
                    }

                    InputStreamPipe isPipe = null;
                    try {
                        // Get InputStreamPipe
                        isPipe = mSpiderDen.openInputStreamPipe(index);
                        if (isPipe == null) {
                            // Can't get pipe
                            String smbErr = mSpiderDen.getLastSmbError();
                            error = smbErr != null ? smbErr : GetText.getString(R.string.error_reading_failed);
                            break;
                        }

                        // Check plain txt
                        isPipe.obtain();
                        InputStream inputStream = new BufferedInputStream(isPipe.open());
                        boolean isPlainTxt = true;
                        for (; ; ) {
                            int b = inputStream.read();
                            if (b == -1) {
                                break;
                            }
                            if (b > 126) {
                                isPlainTxt = false;
                                break;
                            }
                        }
                        if (isPlainTxt) {
                            error = GetText.getString(R.string.error_reading_failed);
                            forceHtml = true;
                            continue;
                        }
                    } finally {
                        if (isPipe != null) {
                            isPipe.close();
                            isPipe.release();
                        }
                    }

                    // Check interrupted
                    if (Thread.currentThread().isInterrupted()) {
                        interrupt = true;
                        error = "Interrupted";
                        break;
                    }

                    if (DEBUG_LOG) {
                        Log.d(TAG, "Download image succeed " + index);
                    }

                    // Download finished
                    updatePageState(index, STATE_FINISHED);
                    try {
                        Thread.sleep(mDownloadDelay);
                    } catch (InterruptedException e) {
                        e.printStackTrace();
                    }
                    return true;
                } catch (IOException | NoSuchElementException e) {
                    e.printStackTrace();
                    String smbErr = mSpiderDen.getLastSmbError();
                    error = smbErr != null ? smbErr : GetText.getString(R.string.error_socket);
                    forceHtml = true;
                } finally {
                    IOUtils.closeQuietly(is);

                    if (DEBUG_LOG) {
                        Log.d(TAG, "End download image " + index);
                    }
                }
            }

            // Remove download failed image
            mSpiderDen.remove(index);

            updatePageState(index, STATE_FAILED, error);
            return !interrupt;
        }

        // false for stop
        private boolean runInternal() {
            SpiderInfo spiderInfo = mSpiderInfo.get();
            UniFile downloadDir = mSpiderDen.getDownloadDir();
            SpiderInfo oldInfo;

            if (spiderInfo == null) {
                return false;
            }

            int[] pageStateArray = mPageStateArray;
            if (pageStateArray == null) {
                return false;
            }
            int size = pageStateArray.length;

            // Get request index
            int index;
            // From force request
            boolean force = false;
            synchronized (mRequestPageQueue) {
                if (!mForceRequestPageQueue.isEmpty()) {
                    index = mForceRequestPageQueue.remove();
                    force = true;
                } else if (!mRequestPageQueue.isEmpty()) {
                    index = mRequestPageQueue.remove();
                } else if (!mRequestPageQueue2.isEmpty()) {
                    index = mRequestPageQueue2.remove();
                } else if (mSelectedPages != null) {
                    if (mSelectedPageIndex < mSelectedPages.length) {
                        index = mSelectedPages[mSelectedPageIndex++];
                    } else {
                        // No index any more, stop
                        return false;
                    }
                } else if (mDownloadPage >= 0 && mDownloadPage < size
                        && (mEndPage < 0 || mDownloadPage < mEndPage)) {
                    index = mDownloadPage;
                    mDownloadPage++;
                } else {
                    // No index any more, stop
                    return false;
                }

                // Check out of range
                if (index < 0 || index >= size) {
                    // Invalid index
                    return true;
                }
            }

            synchronized (mPageStateLock) {
                if (mPageStateArray == null || index < 0 || index >= mPageStateArray.length) {
                    return true;
                }
                // Check the page state
                int state = mPageStateArray[index];
                if (state == STATE_DOWNLOADING || (!force && (state == STATE_FINISHED || state == STATE_FAILED))) {
                    return true;
                }

                // Set state downloading
                updatePageState(index, STATE_DOWNLOADING);
            }

            // Check exist for not force request
            if (!force && mSpiderDen.contain(index)) {
                updatePageState(index, STATE_FINISHED);
                return true;
            }

            // 对于 SMB 漫画：若为本地/导入漫画（或无合法 token），文件读取失败后无法也不应向网络请求图片
            if (SmbStorageTracker.INSTANCE.isOnSmb(mGalleryInfo.gid)
                    && (SpiderInfo.LOCAL_TOKEN.equals(spiderInfo.token) || mGalleryInfo.token == null)) {
                String smbErr = mSpiderDen.getLastSmbError();
                updatePageState(index, STATE_FAILED, smbErr != null ? smbErr : GetText.getString(R.string.error_reading_failed));
                return true;
            }

            // Clear TOKEN_FAILED for force request
            if (force) {
                synchronized (mPTokenLock) {
                    int i = spiderInfo.pTokenMap.indexOfKey(index);
                    if (i >= 0) {
                        String pToken = spiderInfo.pTokenMap.valueAt(i);
                        if (SpiderInfo.TOKEN_FAILED.equals(pToken)) {
                            spiderInfo.pTokenMap.remove(i);
                        }
                    }
                }
            }

            String pToken = null;
            // Get token
            while (!Thread.currentThread().isInterrupted()) {
                synchronized (mPTokenLock) {
                    pToken = spiderInfo.pTokenMap.get(index);
                }
                if (pToken == null) {
                    mRequestPTokenQueue.add(index);
                    // Notify Queen
                    synchronized (mQueenLock) {
                        mQueenLock.notify();
                    }
                    // Wait
                    synchronized (mWorkerLock) {
                        try {
                            mWorkerLock.wait();
                        } catch (InterruptedException e) {
                            // Interrupted
                            if (DEBUG_LOG) {
                                Log.d(TAG, Thread.currentThread().getName() + " Interrupted");
                            }
                            break;
                        }
                    }
                } else {
                    break;
                }
            }

            if (pToken == null) {
                // Interrupted
                // Get token failed
                updatePageState(index, STATE_FAILED, "Interrupted");
                return false;
            }

            String previousPToken = null;
            int previousIndex = index - 1;
            // Get token
            while (previousIndex >= 0 && !Thread.currentThread().isInterrupted()) {
                synchronized (mPTokenLock) {
                    previousPToken = spiderInfo.pTokenMap.get(previousIndex);
                }
                if (previousPToken == null) {
                    mRequestPTokenQueue.add(previousIndex);
                    // Notify Queen
                    synchronized (mQueenLock) {
                        mQueenLock.notify();
                    }
                    // Wait
                    synchronized (mWorkerLock) {
                        try {
                            mWorkerLock.wait();
                        } catch (InterruptedException e) {
                            // Interrupted
                            if (DEBUG_LOG) {
                                Log.d(TAG, Thread.currentThread().getName() + " Interrupted");
                            }
                            break;
                        }
                    }
                } else {
                    break;
                }
            }

            if (SpiderInfo.TOKEN_FAILED.equals(pToken)) {
                // Get token failed
                updatePageState(index, STATE_FAILED, GetText.getString(R.string.error_get_ptoken_error));
                return true;
            }

            // Get image url
            return downloadImage(mGid, index, pToken, previousPToken, force);
        }

        private void cancelTimeCount() {
            if (downloadSpeedZeroTimeCount != null) {
                downloadSpeedZeroTimeCount.cancel();
                downloadSpeedZeroTimeCount = null;
            }
            cancelDownload = false;
        }

        @Override
        @SuppressWarnings("StatementWithEmptyBody")
        public void run() {
            if (DEBUG_LOG) {
                Log.i(TAG, Thread.currentThread().getName() + ": start");
            }

            mSpiderDen.prepareDownloadStorage();

            while (mSpiderDen.isReady() && !Thread.currentThread().isInterrupted() && runInternal())
                ;

            boolean finish;
            // Clear in spider worker array
            synchronized (mWorkerLock) {
                mWorkerCount--;
                if (mWorkerCount < 0) {
                    Log.e(TAG, "WTF, mWorkerCount < 0, not thread safe or something wrong");
                    mWorkerCount = 0;
                }
                finish = mWorkerCount <= 0;
            }

            if (finish) {
                if (mDownloadReference > 0 && !mGot509 && mRetryPassCount.compareAndSet(0, 1) && mQueenThread != null) {
                    List<Integer> failedIndices = new ArrayList<>();
                    synchronized (mPageStateLock) {
                        if (mPageStateArray != null) {
                            for (int i = 0; i < mPageStateArray.length; i++) {
                                if (mPageStateArray[i] == STATE_FAILED) {
                                    failedIndices.add(i);
                                }
                            }
                        }
                    }
                    if (!failedIndices.isEmpty()) {
                        Log.i(TAG, "Download completed first pass with " + failedIndices.size()
                                + " failed pages, starting in-gallery retry pass.");
                        for (int idx : failedIndices) {
                            updatePageState(idx, STATE_NONE);
                        }
                        synchronized (mRequestPageQueue) {
                            for (int idx : failedIndices) {
                                mForceRequestPageQueue.add(idx);
                            }
                        }
                        cancelTimeCount();
                        ensureWorkers();
                        return;
                    }
                }
                notifyFinish();
            }
            cancelTimeCount();
            if (DEBUG_LOG) {
                Log.i(TAG, Thread.currentThread().getName() + ": end");
            }
        }

        private class TimeCount extends TimerTask {
            public TimeCount() {

            }

            @Override
            public void run() {
                cancelDownload = true;
            }

        }
    }

    private class SpiderDecoder implements Runnable {

        private final int mThreadIndex;
        // Track consecutive null-pipe failures per index to detect silent loops
        private int mConsecutiveNullPipeFailures = 0;
        private int mLastNullPipeIndex = -1;

        public SpiderDecoder(int index) {
            mThreadIndex = index;
        }

        private void resetDecodeIndex() {
            synchronized (mDecodeRequestQueue) {
                mDecodeIndexArray[mThreadIndex] = GalleryPageView.INVALID_INDEX;
            }
        }

        @Override
        public void run() {
            if (DEBUG_LOG) {
                Log.i(TAG, Thread.currentThread().getName() + ": start");
            }

            while (!Thread.currentThread().isInterrupted()) {
                int index;
                synchronized (mDecodeRequestQueue) {
                    if (mDecodeRequestQueue.isEmpty()) {
                        try {
                            mDecodeRequestQueue.wait();
                        } catch (InterruptedException e) {
                            // Interrupted
                            break;
                        }
                        continue;
                    }
                    index = mDecodeRequestQueue.remove();
                    mDecodeIndexArray[mThreadIndex] = index;
                }

                // Check index valid
                int[] pageStateArray = mPageStateArray;
                if (pageStateArray == null || index < 0 || index >= pageStateArray.length) {
                    resetDecodeIndex();
                    notifyGetImageFailure(index, GetText.getString(R.string.error_out_of_range));
                    continue;
                }

                InputStreamPipe pipe = mSpiderDen.openInputStreamPipe(index);
                if (pipe == null) {
                    resetDecodeIndex();
                    String smbErr = mSpiderDen.getLastSmbError();
                    boolean isSmbConnErr = SpiderDen.isConnectionError(smbErr);
                    // Track consecutive failures to detect silent loops
                    if (index == mLastNullPipeIndex) {
                        mConsecutiveNullPipeFailures++;
                    } else {
                        mConsecutiveNullPipeFailures = 1;
                        mLastNullPipeIndex = index;
                    }
                    if (isSmbConnErr || mConsecutiveNullPipeFailures >= 3) {
                        // After 3 consecutive failures or connection error, report error instead of silent loop
                        Log.e(TAG, "SMB pipe null after " + mConsecutiveNullPipeFailures
                                + " retries for index=" + index + ", reporting failure");
                        mConsecutiveNullPipeFailures = 0;
                        mLastNullPipeIndex = -1;
                        notifyGetImageFailure(index, smbErr != null ? smbErr : GetText.getString(R.string.error_reading_failed));
                    } else {
                        // Can't find the file, it might be removed from cache,
                        // Reset it state and request it
                        updatePageState(index, STATE_NONE, null);
                        request(index, false, false, false);
                    }
                    continue;
                }

                Image image = null;
                String error = null;
                InputStream is;

                pipe.obtain();
                try {
                    is = pipe.open();
                    // Reset failure counter on successful open
                    mConsecutiveNullPipeFailures = 0;
                } catch (IOException e) {
                    // Can't open pipe
                    Log.e(TAG, "Pipe open failed for index=" + index, e);
                    error = GetText.getString(R.string.error_reading_failed);
                    is = null;
                    pipe.close();
                    pipe.release();
                }

                if (is != null) {
                    try {
                        if (is instanceof FileInputStream) {
                            image = Image.decode((FileInputStream) is, false);
                        } else {
                            // SMB 等非文件流，直接用 InputStream 解码，无需磁盘临时文件
                            image = Image.decode(is, false);
                        }
                    } catch (OutOfMemoryError e) {
                        Analytics.recordException(e);
                    } finally {
                        try {
                            is.close();
                        } catch (IOException e) {
                            Log.e(TAG, "解码失败", e);
                            Analytics.recordException(e);
                        }
                    }
                    if (image == null) {
                        error = GetText.getString(R.string.error_decoding_failed);
                    }
                }

                // Notify
                if (image != null) {
                    notifyGetImageSuccess(index, image);
                } else {
                    notifyGetImageFailure(index, error);
                }

                resetDecodeIndex();
            }

            if (DEBUG_LOG) {
                Log.i(TAG, Thread.currentThread().getName() + ": end");
            }
        }
    }
}
