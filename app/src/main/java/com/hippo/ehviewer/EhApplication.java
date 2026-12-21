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

package com.hippo.ehviewer;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ComponentCallbacks2;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Bundle;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.text.method.LinkMovementMethod;
import android.util.Log;
import android.view.View;
import android.webkit.CookieManager;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.collection.LruCache;

import com.hippo.Native;
//import com.gu.toolargetool.TooLargeTool;
import com.hippo.a7zip.A7Zip;
import com.hippo.beerbelly.SimpleDiskCache;
import com.hippo.conaco.Conaco;
import com.hippo.content.RecordingApplication;
import com.hippo.ehviewer.client.EhClient;
import com.hippo.ehviewer.client.EhCookieStore;
import com.hippo.ehviewer.client.EhHosts;
import com.hippo.ehviewer.client.EhEngine;
import com.hippo.ehviewer.client.EhTagDatabase;
import com.hippo.ehviewer.util.ChineseConverterHelper;
import com.hippo.ehviewer.client.data.EhNewsDetail;
import com.hippo.ehviewer.client.data.GalleryDetail;
import com.hippo.ehviewer.client.data.userTag.UserTagList;
import com.hippo.ehviewer.download.ArchiverDownloader;
import com.hippo.ehviewer.download.DownloadManager;
import com.hippo.ehviewer.spider.SpiderDen;
import com.hippo.ehviewer.spider.SpiderInfoRepository;
import com.hippo.ehviewer.ui.CommonOperations;
import com.hippo.ehviewer.ui.EhActivity;
import com.hippo.lib.image.Image;
//import com.hippo.lib.image.Image1;
//import com.hippo.lib.image.ImageBitmap;
import com.hippo.network.EhSSLSocketFactory;
import com.hippo.network.EhSSLSocketFactoryLowSDK;
import com.hippo.network.EhX509TrustManager;
import com.hippo.network.StatusCodeException;
import com.hippo.text.Html;
import com.hippo.unifile.UniFile;
import com.hippo.util.AppHelper;
import com.hippo.util.BitmapUtils;
import com.hippo.util.ExceptionUtils;
import com.hippo.util.IoThreadPoolExecutor;
import com.hippo.util.ReadableTime;
import com.hippo.lib.yorozuya.FileUtils;
import com.hippo.lib.yorozuya.IntIdGenerator;
import com.hippo.lib.yorozuya.OSUtils;
import com.hippo.lib.yorozuya.SimpleHandler;

import org.conscrypt.Conscrypt;

import java.io.File;
import java.security.KeyStore;
import java.security.Security;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

import okhttp3.Cache;
import okhttp3.ConnectionPool;
import okhttp3.ConnectionSpec;
import okhttp3.OkHttpClient;
import okhttp3.Response;

import com.hippo.ehviewer.backup.BackupScheduler;

public class EhApplication extends RecordingApplication {

    private static final String TAG = EhApplication.class.getSimpleName();
    private static final String KEY_GLOBAL_STUFF_NEXT_ID = "global_stuff_next_id";

    public static final boolean BETA = false;

    private static final boolean DEBUG_CONACO = false;
    private static final boolean DEBUG_PRINT_NATIVE_MEMORY = false;
    private static final boolean DEBUG_PRINT_IMAGE_COUNT = false;
    private static final long DEBUG_PRINT_INTERVAL = 3000L;

    private static EhApplication instance;

    private final IntIdGenerator mIdGenerator = new IntIdGenerator();
    private final HashMap<Integer, Object> mGlobalStuffMap = new HashMap<>();

    private final HashMap<String, Object> mTempCacheMap = new HashMap<>();

    private EhCookieStore mEhCookieStore;
    private EhClient mEhClient;
    private EhProxySelector mEhProxySelector;
    private OkHttpClient mOkHttpClient;
    private OkHttpClient mImageOkHttpClient;
    private Cache mOkHttpCache;
    private ImageBitmapHelper mImageBitmapHelper;
    private Conaco<Image> mConaco;
    private volatile Conaco<Image> mThumbConaco;
    private LruCache<Long, GalleryDetail> mGalleryDetailCache;
    private SimpleDiskCache mSpiderInfoCache;
    private com.hippo.ehviewer.spider.SpiderInfoRepository mSpiderInfoRepository;
    // volatile: DownloadManager 可能在 deferred 后台线程预初始化，
    // 随后由主线程读取，必须保证安全发布
    private volatile DownloadManager mDownloadManager;
    // DownloadManager 就绪前登记的回调，预初始化完成后在主线程统一触发
    private final List<Runnable> mDownloadManagerReadyCallbacks = new ArrayList<>();
    private Hosts mHosts;
    private FavouriteStatusRouter mFavouriteStatusRouter;
    @Nullable
    private UserTagList userTagList;
    @Nullable
    private EhNewsDetail ehNewsDetail;

    private final List<Activity> mActivityList = new ArrayList<>();

    private final List<String> torrentList = new ArrayList<>();

    private boolean initialized = false;
    private boolean deferredInitialized = false;

    private final ExecutorService executorService = Executors.newCachedThreadPool();
    private com.hippo.ehviewer.network.NetworkStateMonitor networkStateMonitor;

    public static EhApplication getInstance() {
        return instance;
    }

    /**
     * VPN 切换后调用：清空连接池并置空 client，下次请求时自动重建。
     * 同时刷新 EhProxySelector 的系统代理引用。
     */
    public static void resetOkHttpClients() {
        EhApplication app = instance;
        if (app == null) return;
        if (app.mOkHttpClient != null) {
            app.mOkHttpClient.connectionPool().evictAll();
            app.mOkHttpClient = null;
        }
        if (app.mImageOkHttpClient != null) {
            app.mImageOkHttpClient.connectionPool().evictAll();
            app.mImageOkHttpClient = null;
        }
        if (app.mEhProxySelector != null) {
            app.mEhProxySelector.refreshAlternative();
        }
        // 更新 EhClient 缓存的 OkHttpClient 引用
        if (app.mEhClient != null) {
            app.mEhClient.refreshClients();
        }
    }

    @SuppressLint("StaticFieldLeak")
    @Override
    public void onCreate() {
        instance = this;

        Thread.UncaughtExceptionHandler handler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                // Always save crash file if onCreate() is not done
                if (!initialized || Settings.getSaveCrashLog()) {
                    Crash.saveCrashLog(instance, e);
                }
            } catch (Throwable ignored) {
            }

            if (handler != null) {
                handler.uncaughtException(t, e);
            }
        });

        super.onCreate();
//        if(BuildConfig.DEBUG){
//            TooLargeTool.startLogging(this);
//        }

        // ===== CRITICAL STARTUP: Must run synchronously =====
        GetText.initialize(this);
        StatusCodeException.initialize(this);
        Settings.initialize(this);
        AppConfig.initialize(this);
        com.hippo.ehviewer.util.FavCountStore.init(this);
        com.hippo.ehviewer.util.NewVersionStore.init(this);
        com.hippo.ehviewer.util.GalleryParentStore.init(this);
        ArchiverDownloader.resumePending(this);
        ReadableTime.initialize(this);
        Html.initialize(this);

        // Best-effort Firebase init (will no-op if config is absent)
        try {
            com.hippo.ehviewer.util.CrashlyticsUtils.initIfPossible(this);
        } catch (Throwable ignored) {}

        // 数据库基础初始化（必须同步，因为 DownloadManager 等立即需要）
        EhDB.initialize(this);

        // ===== DEFERRED INITIALIZATION: Run asynchronously =====
        initializeDeferredServicesAsync();

        // Do io tasks in new thread
        new AsyncTask<Void, Void, Void>() {
            @Override
            protected Void doInBackground(Void... voids) {
                // Check no media file
                try {
                    UniFile downloadLocation = Settings.getDownloadLocation();
                    if (Settings.getMediaScan()) {
                        CommonOperations.removeNoMediaFile(downloadLocation);
                    } else {
                        CommonOperations.ensureNoMediaFile(downloadLocation);
                    }
                } catch (Throwable t) {
                    ExceptionUtils.throwIfFatal(t);
                }

                // Clear temp files
                try {
                    clearTempDir();
                } catch (Throwable t) {
                    ExceptionUtils.throwIfFatal(t);
                }

                try{
                    AppConfig.deleteOldParseErrorFiles();
                } catch (Throwable ignored) {
                }

                return null;
            }
        }.executeOnExecutor(IoThreadPoolExecutor.Companion.getInstance());

        // Check app update
        update();

        // Update version code
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            Settings.putVersionCode(pi.versionCode);
        } catch (PackageManager.NameNotFoundException e) {
            // Ignore
        }

        mIdGenerator.setNextId(Settings.getInt(KEY_GLOBAL_STUFF_NEXT_ID, 0));

        if (DEBUG_PRINT_NATIVE_MEMORY || DEBUG_PRINT_IMAGE_COUNT) {
            debugPrint();
        }

        // 监听 VPN/网络变化，切换 VPN 时自动重建 OkHttp client
        networkStateMonitor = new com.hippo.ehviewer.network.NetworkStateMonitor(this);
        networkStateMonitor.start();

        // 追踪 App 前台使用时间
        setupForegroundTimeTracking();

        initialized = true;
    }

    // ========== 前台时间追踪 ==========

    private static final long IDLE_TIMEOUT_MS = 180_000; // 180秒（3分钟）无操作算空闲
    private static final long FOREGROUND_HEARTBEAT_INTERVAL_MS = 60_000; // 每60秒心跳落盘一次

    private int mActivityRefCount = 0;
    private long mForegroundStartTime = 0;
    private long mForegroundAccumulatedMs = 0;
    private boolean mAppIdle = false;
    private final Handler mIdleHandler = new Handler(Looper.getMainLooper());

    private final Runnable mHeartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mAppIdle && mForegroundStartTime > 0 && mActivityRefCount > 0) {
                flushForegroundTime(false);
            }
            mIdleHandler.postDelayed(this, FOREGROUND_HEARTBEAT_INTERVAL_MS);
        }
    };

    private void startHeartbeat() {
        mIdleHandler.removeCallbacks(mHeartbeatRunnable);
        mIdleHandler.postDelayed(mHeartbeatRunnable, FOREGROUND_HEARTBEAT_INTERVAL_MS);
    }

    private void stopHeartbeat() {
        mIdleHandler.removeCallbacks(mHeartbeatRunnable);
    }

    private final Runnable mIdleRunnable = () -> {
        // 3分钟无操作，记录已累积的前台时间，进入空闲状态
        stopHeartbeat();
        flushForegroundTime();
        mAppIdle = true;
    };

    private void flushForegroundTime() {
        flushForegroundTime(true);
    }

    private void flushForegroundTime(boolean stopTiming) {
        if (mForegroundStartTime > 0) {
            long now = System.currentTimeMillis();
            mForegroundAccumulatedMs += (now - mForegroundStartTime);
            mForegroundStartTime = stopTiming ? 0 : now;
        }
        long seconds = mForegroundAccumulatedMs / 1000;
        if (seconds > 0) {
            com.hippo.ehviewer.stats.StatsManager.getInstance(this).addTotalTime(seconds);
            mForegroundAccumulatedMs %= 1000;
        }
    }

    private void resetIdleTimer() {
        mIdleHandler.removeCallbacks(mIdleRunnable);
        mIdleHandler.postDelayed(mIdleRunnable, IDLE_TIMEOUT_MS);
    }

    public void onUserInteraction() {
        if (mAppIdle) {
            // 空闲后恢复操作，重新开始计时
            mForegroundStartTime = System.currentTimeMillis();
            mAppIdle = false;
            startHeartbeat();
        } else if (mForegroundStartTime == 0 && mActivityRefCount > 0) {
            mForegroundStartTime = System.currentTimeMillis();
            startHeartbeat();
        }
        resetIdleTimer();
    }

    private void setupForegroundTimeTracking() {
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
            @Override
            public void onActivityResumed(@NonNull Activity activity) {
                if (mActivityRefCount == 0) {
                    // App 从后台回到前台
                    mForegroundStartTime = System.currentTimeMillis();
                    mAppIdle = false;
                    resetIdleTimer();
                    startHeartbeat();
                } else if (mAppIdle) {
                    // 空闲后恢复操作，重新开始计时
                    mForegroundStartTime = System.currentTimeMillis();
                    mAppIdle = false;
                    resetIdleTimer();
                    startHeartbeat();
                }
                mActivityRefCount++;
            }

            @Override
            public void onActivityPaused(@NonNull Activity activity) {
                mActivityRefCount--;
                if (mActivityRefCount <= 0) {
                    mActivityRefCount = 0;
                    // App 进入后台，取消空闲与心跳计时器，记录已累积的时间
                    mIdleHandler.removeCallbacks(mIdleRunnable);
                    stopHeartbeat();
                    flushForegroundTime();
                    mAppIdle = false;
                }
            }

            @Override
            public void onActivityCreated(@NonNull Activity activity, Bundle savedInstanceState) {}
            @Override
            public void onActivityStarted(@NonNull Activity activity) {}
            @Override
            public void onActivityStopped(@NonNull Activity activity) {}
            @Override
            public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {}
            @Override
            public void onActivityDestroyed(@NonNull Activity activity) {}
        });
    }

    /**
     * 后台初始化重型服务，不阻塞首帧
     */
    private void initializeDeferredServicesAsync() {
        executorService.execute(() -> {
            try {
                // 尽早触发标签翻译库加载与后台更新，避免首屏或进程恢复时未就绪
                EhTagDatabase.update(EhActivity.createLocaleContext(EhApplication.this));

                // 最先预初始化 DownloadManager：十万条下载时构造需数秒，
                // 必须放在后台线程完成；主线程改用 peekDownloadManager() 非阻塞获取
                try {
                    long diagT0 = System.currentTimeMillis();
                    getDownloadManager(EhApplication.this);
                    Log.i(TAG, "DownloadManager pre-initialized in "
                            + (System.currentTimeMillis() - diagT0) + "ms");
                    notifyDownloadManagerReady();
                } catch (Throwable t) {
                    Log.e(TAG, "DownloadManager pre-init failed", t);
                }

                // Initialize SpiderDen
                SpiderDen.initialize(EhApplication.this);

                // Initialize ArchiveStreamPageCache for SMB CBZ streaming
                com.hippo.ehviewer.smb.ArchiveStreamPageCache.INSTANCE.init(EhApplication.this);

                // Initialize Chinese converter
                ChineseConverterHelper.init();

                // Check and merge old database asynchronously (数据库已在主线程初始化)
                if (EhDB.needMerge()) {
                    EhDB.mergeOldDBAsync(EhApplication.this);
                }

                // Initialize image and drawing libraries
                BitmapUtils.initialize(EhApplication.this);
                Image.initialize(EhApplication.this);

                // Initialize native code
                Native.initialize();

                // Initialize 7z compression
                A7Zip.initialize(EhApplication.this);

                // Initialize EhEngine
                EhEngine.initialize();

                // Initialize SMB server store
                com.hippo.ehviewer.smb.SmbServerStore.INSTANCE.init(EhApplication.this);
                com.hippo.ehviewer.smb.SmbStorageTracker.INSTANCE.init(EhApplication.this);
                com.hippo.ehviewer.smb.Client.INSTANCE.setAuthenticator(
                        com.hippo.ehviewer.smb.SmbServerAuthenticator.INSTANCE
                );

                // Initialize analytics
                if (Settings.getEnableAnalytics()) {
                    Analytics.start(EhApplication.this);
                }

                // Schedule auto backup using WorkManager (不在启动时执行)
                BackupScheduler.scheduleAutoBackup(EhApplication.this);

                deferredInitialized = true;
                Log.i(TAG, "Deferred initialization completed");
            } catch (Throwable t) {
                ExceptionUtils.throwIfFatal(t);
                Log.e(TAG, "Error during deferred initialization", t);
            }
        });
    }

    /**
     * 等待延迟初始化完成（如果需要）
     */
    public void ensureDeferredInitialized() {
        if (deferredInitialized) {
            return;
        }
        // 注意：这会阻塞，仅在必要时调用（如首次访问 EhDB、下载等功能）
        synchronized (this) {
            while (!deferredInitialized) {
                try {
                    this.wait(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private void clearTempDir() {
        File dir = AppConfig.getTempDir();
        if (null != dir) {
            FileUtils.deleteContent(dir);
        }
        dir = AppConfig.getExternalTempDir();
        if (null != dir) {
            FileUtils.deleteContent(dir);
        }

        // Add .nomedia to external temp dir
        CommonOperations.ensureNoMediaFile(UniFile.fromFile(AppConfig.getExternalTempDir()));
    }

    public EhCookieStore getmEhCookieStore() {
        return mEhCookieStore;
    }

    private void update() {
        int version = Settings.getVersionCode();
        if (version < 52) {
            Settings.putGuideGallery(true);
        }
    }

    public void clearMemoryCache() {
        if (null != mConaco) {
            mConaco.getBeerBelly().clearMemory();
        }
        if (null != mGalleryDetailCache) {
            mGalleryDetailCache.evictAll();
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);

        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            clearMemoryCache();
        }
    }

    private void debugPrint() {
        new Runnable() {
            @Override
            public void run() {
                if (DEBUG_PRINT_NATIVE_MEMORY) {
                    Log.i(TAG, "Native memory: " + FileUtils.humanReadableByteCount(
                            Debug.getNativeHeapAllocatedSize(), false));
                }
                SimpleHandler.getInstance().postDelayed(this, DEBUG_PRINT_INTERVAL);
            }
        }.run();
    }

    public int putGlobalStuff(@NonNull Object o) {
        int id = mIdGenerator.nextId();
        mGlobalStuffMap.put(id, o);
        Settings.putInt(KEY_GLOBAL_STUFF_NEXT_ID, mIdGenerator.nextId());
        return id;
    }

    public boolean containGlobalStuff(int id) {
        return mGlobalStuffMap.containsKey(id);
    }

    public Object getGlobalStuff(int id) {
        return mGlobalStuffMap.get(id);
    }

    public Object removeGlobalStuff(int id) {
        return mGlobalStuffMap.remove(id);
    }

    public String putTempCache(@NonNull String key,@NonNull Object o) {
        mTempCacheMap.put(key, o);
        return key;
    }

    public boolean containTempCache(@NonNull String key) {
        return mTempCacheMap.containsKey(key);
    }

    public Object getTempCache(@NonNull String key) {
        return mTempCacheMap.get(key);
    }

    public Object removeTempCache(@NonNull String key) {
        return mTempCacheMap.remove(key);
    }

    public void removeGlobalStuff(Object o) {
        mGlobalStuffMap.values().removeAll(Collections.singleton(o));
    }

    public static EhCookieStore getEhCookieStore(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        if (application.mEhCookieStore == null) {
            application.mEhCookieStore = new EhCookieStore(context);
        }
        return application.mEhCookieStore;
    }

    @NonNull
    public static EhClient getEhClient(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        if (application.mEhClient == null) {
            application.mEhClient = new EhClient(application);
        }
        return application.mEhClient;
    }

    @NonNull
    public static EhProxySelector getEhProxySelector(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        if (application.mEhProxySelector == null) {
            application.mEhProxySelector = new EhProxySelector();
        }
        return application.mEhProxySelector;
    }

    @NonNull
    public static OkHttpClient getOkHttpClient(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        if (application.mOkHttpClient == null) {
//            Dispatcher dispatcher = new Dispatcher();
//            dispatcher.setMaxRequestsPerHost(4);
            
            // 创建优化的连接池 - 针对后台下载优化
            // 最多保持 10 个连接，每个连接保持 5 分钟，适合后台长时间下载
            ConnectionPool connectionPool = new ConnectionPool(
                    10,  // 最大空闲连接数
                    5,   // 连接保活时间（分钟）
                    TimeUnit.MINUTES
            );
            
            OkHttpClient.Builder builder = new OkHttpClient.Builder()
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.SECONDS)
                    .writeTimeout(10, TimeUnit.SECONDS)
//                    .callTimeout(10, TimeUnit.SECONDS)
                    .connectionPool(connectionPool)  // 添加优化的连接池
                    .retryOnConnectionFailure(true)  // 连接失败时重试
                    .cookieJar(getEhCookieStore(application))
                    .cache(getOkHttpCache(application))
//                    .hostnameVerifier((hostname, session) -> true)
//                    .dispatcher(dispatcher)
                    .dns(new EhHosts(application))
                    .addNetworkInterceptor(sprocket -> {
                        try {
                            return sprocket.proceed(sprocket.request());
                        } catch (NullPointerException e) {
                            throw new NullPointerException(e.getMessage());
                        }
                    })
                    .addNetworkInterceptor(chain -> {
                        Response response = chain.proceed(chain.request());
                        // 同步Cookie到WebView
                        if (response.headers("Set-Cookie") != null) {
                            try {
                                CookieManager cookieManager = CookieManager.getInstance();
                                String url = chain.request().url().toString();
                                for (String header : response.headers("Set-Cookie")) {
                                    cookieManager.setCookie(url, header);
                                }
                                cookieManager.flush();
                            } catch (Throwable t) {
                                Log.e(TAG, "CookieManager/WebView sync skipped", t);
                            }
                        }
                        return response;
                    })
                    .proxySelector(getEhProxySelector(application));
            if (Settings.getDF() && AppHelper.checkVPN(context)) {
                if (Build.VERSION.SDK_INT < 29) {
                    Security.insertProviderAt(Conscrypt.newProvider(), 1);
                    builder.connectionSpecs(Collections.singletonList(ConnectionSpec.MODERN_TLS));
                    try {
                        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(
                                TrustManagerFactory.getDefaultAlgorithm());
                        trustManagerFactory.init((KeyStore) null);
                        TrustManager[] trustManagers = trustManagerFactory.getTrustManagers();
                        if (trustManagers.length != 1 || !(trustManagers[0] instanceof X509TrustManager)) {
                            throw new IllegalStateException("Unexpected default trust managers:" + Arrays.toString(trustManagers));
                        }
                        X509TrustManager trustManager = (X509TrustManager) trustManagers[0];
//                        X509TrustManager tm = Conscrypt.getDefaultX509TrustManager();
                        SSLContext sslContext = SSLContext.getInstance("TLS", "Conscrypt");
                        sslContext.init(null, trustManagers, null);
                        builder.sslSocketFactory(new EhSSLSocketFactoryLowSDK(sslContext.getSocketFactory()), trustManager);
                    } catch (Exception e) {
                        e.printStackTrace();
                        builder.sslSocketFactory(new EhSSLSocketFactoryLowSDK(new EhSSLSocketFactory()), new EhX509TrustManager());
                    }
                } else {
                    try {
                        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(
                                TrustManagerFactory.getDefaultAlgorithm());
                        trustManagerFactory.init((KeyStore) null);
                        TrustManager[] trustManagers = trustManagerFactory.getTrustManagers();
                        if (trustManagers.length != 1 || !(trustManagers[0] instanceof X509TrustManager)) {
                            throw new IllegalStateException("Unexpected default trust managers:" + Arrays.toString(trustManagers));
                        }
                        X509TrustManager trustManager = (X509TrustManager) trustManagers[0];
                        builder.sslSocketFactory(new EhSSLSocketFactory(), trustManager);
                    } catch (Exception e) {
                        e.printStackTrace();
                        builder.sslSocketFactory(new EhSSLSocketFactory(), new EhX509TrustManager());
                    }
                }
            }
            application.mOkHttpClient = builder.build();
        }

        return application.mOkHttpClient;
    }

    @NonNull
    public static OkHttpClient getImageOkHttpClient(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        if (application.mImageOkHttpClient == null) {
            OkHttpClient.Builder builder = new OkHttpClient.Builder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .connectTimeout(20, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .writeTimeout(20, TimeUnit.SECONDS)
                    .callTimeout(20, TimeUnit.SECONDS)
                    .cookieJar(getEhCookieStore(application))
                    .cache(getOkHttpCache(application))
//                    .hostnameVerifier((hostname, session) -> true)
                    .dns(new EhHosts(application))
                    .addNetworkInterceptor(sprocket -> {
                        try {
                            return sprocket.proceed(sprocket.request());
                        } catch (NullPointerException e) {
                            throw new NullPointerException(e.getMessage());
                        }
                    })
                    .proxySelector(getEhProxySelector(application));
            if (Settings.getDF() && AppHelper.checkVPN(context)) {
                if (Build.VERSION.SDK_INT < 29) {
                    Security.insertProviderAt(Conscrypt.newProvider(), 1);
                    builder.connectionSpecs(Collections.singletonList(ConnectionSpec.MODERN_TLS));
                    try {
                        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(
                                TrustManagerFactory.getDefaultAlgorithm());
                        trustManagerFactory.init((KeyStore) null);
                        TrustManager[] trustManagers = trustManagerFactory.getTrustManagers();
                        if (trustManagers.length != 1 || !(trustManagers[0] instanceof X509TrustManager)) {
                            throw new IllegalStateException("Unexpected default trust managers:" + Arrays.toString(trustManagers));
                        }
                        X509TrustManager trustManager = (X509TrustManager) trustManagers[0];
                        SSLContext sslContext = SSLContext.getInstance("TLS", "Conscrypt");
                        sslContext.init(null, trustManagers, null);
                        builder.sslSocketFactory(new EhSSLSocketFactoryLowSDK(sslContext.getSocketFactory()), trustManager);
                    } catch (Exception e) {
                        e.printStackTrace();
                        builder.sslSocketFactory(new EhSSLSocketFactoryLowSDK(new EhSSLSocketFactory()), new EhX509TrustManager());
                    }
                } else {
                    try {
                        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(
                                TrustManagerFactory.getDefaultAlgorithm());
                        trustManagerFactory.init((KeyStore) null);
                        TrustManager[] trustManagers = trustManagerFactory.getTrustManagers();
                        if (trustManagers.length != 1 || !(trustManagers[0] instanceof X509TrustManager)) {
                            throw new IllegalStateException("Unexpected default trust managers:" + Arrays.toString(trustManagers));
                        }
                        X509TrustManager trustManager = (X509TrustManager) trustManagers[0];
                        builder.sslSocketFactory(new EhSSLSocketFactory(), trustManager);
                    } catch (Exception e) {
                        e.printStackTrace();
                        builder.sslSocketFactory(new EhSSLSocketFactory(), new EhX509TrustManager());
                    }
                }
            }
            application.mImageOkHttpClient = builder.build();
        }

        return application.mImageOkHttpClient;
    }

    @NonNull
    public static ImageBitmapHelper getImageBitmapHelper(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        if (application.mImageBitmapHelper == null) {
            application.mImageBitmapHelper = new ImageBitmapHelper();
        }
        return application.mImageBitmapHelper;
    }

    private static int getMemoryCacheMaxSize() {
        return Math.min(20 * 1024 * 1024, (int) OSUtils.getAppMaxMemory());
    }

    private static int getThumbMemoryCacheMaxSize() {
        long maxMemory = OSUtils.getAppMaxMemory();
        int quarter = (int) Math.min(48L * 1024L * 1024L, maxMemory / 4L);
        return Math.max(getMemoryCacheMaxSize(), quarter);
    }

    @NonNull
    public static Conaco<Image> getConaco(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        if (application.mConaco == null) {
            synchronized (application) {
                if (application.mConaco == null) {
                    Conaco.Builder<Image> builder = new Conaco.Builder<>();
                    builder.hasMemoryCache = true;
                    builder.memoryCacheMaxSize = getMemoryCacheMaxSize();
                    builder.hasDiskCache = true;
                    builder.diskCacheDir = new File(application.getCacheDir(), "thumb");
                    builder.diskCacheMaxSize = 192 * 1024 * 1024; // 192MB 专供预览与正文插图
                    builder.okHttpClient = getOkHttpClient(application);
                    builder.objectHelper = getImageBitmapHelper(application);
                    builder.debug = DEBUG_CONACO;
                    application.mConaco = builder.build();
                }
            }
        }
        return application.mConaco;
    }

    /**
     * 封面专用 Conaco 实例：与预览图/雪碧图隔离内存与临时缓存，避免预览大图挤掉最近浏览封面。
     */
    @NonNull
    public static Conaco<Image> getThumbConaco(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        Conaco<Image> thumbConaco = application.mThumbConaco;
        if (thumbConaco == null) {
            synchronized (application) {
                thumbConaco = application.mThumbConaco;
                if (thumbConaco == null) {
                    Conaco.Builder<Image> builder = new Conaco.Builder<>();
                    builder.hasMemoryCache = true;
                    builder.memoryCacheMaxSize = getThumbMemoryCacheMaxSize();
                    builder.hasDiskCache = true;
                    builder.diskCacheDir = new File(application.getCacheDir(), "thumb_cover");
                    builder.diskCacheMaxSize = 128 * 1024 * 1024; // 128MB 临时封面缓存
                    builder.okHttpClient = getOkHttpClient(application);
                    builder.objectHelper = getImageBitmapHelper(application);
                    builder.debug = DEBUG_CONACO;
                    thumbConaco = builder.build();
                    application.mThumbConaco = thumbConaco;
                }
            }
        }
        return thumbConaco;
    }


    @NonNull
    public static LruCache<Long, GalleryDetail> getGalleryDetailCache(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        if (application.mGalleryDetailCache == null) {
            // Max size 25, 3 min timeout
            application.mGalleryDetailCache = new LruCache<>(25);
            getFavouriteStatusRouter().addListener((gid, slot) -> {
                GalleryDetail gd = application.mGalleryDetailCache.get(gid);
                if (gd != null) {
                    gd.favoriteSlot = slot;
                }
            });
        }
        return application.mGalleryDetailCache;
    }

    @NonNull
    public static SimpleDiskCache getSpiderInfoCache(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        if (null == application.mSpiderInfoCache) {
            application.mSpiderInfoCache = new SimpleDiskCache(
                    new File(context.getCacheDir(), "spider_info"), 5 * 1024 * 1024); // 5M
        }
        return application.mSpiderInfoCache;
    }

    @NonNull
    public static SpiderInfoRepository getSpiderInfoRepository(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        if (application.mSpiderInfoRepository == null) {
            application.mSpiderInfoRepository = new SpiderInfoRepository(application);
        }
        return application.mSpiderInfoRepository;
    }

    @NonNull
    public static DownloadManager getDownloadManager() {
        return getDownloadManager(instance);
    }

    @NonNull
    public static DownloadManager getDownloadManager(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        DownloadManager manager = application.mDownloadManager;
        if (manager == null) {
            // 双重检查锁：DownloadManager 可能被后台预初始化线程与调用线程同时构造，
            // 必须保证只构造一次并安全发布
            synchronized (application) {
                manager = application.mDownloadManager;
                if (manager == null) {
                    manager = new DownloadManager(application);
                    application.mDownloadManager = manager;
                }
            }
        }
        return manager;
    }

    /**
     * 非阻塞获取 DownloadManager：只返回已构造好的实例，未就绪返回 null，
     * 绝不构造、绝不等待。主线程应使用本方法，避免十万条下载时阻塞 UI。
     * 需要数据就绪时配合 {@link #whenDownloadManagerReady}。
     */
    @Nullable
    public static DownloadManager peekDownloadManager(@NonNull Context context) {
        return ((EhApplication) context.getApplicationContext()).mDownloadManager;
    }

    /**
     * 若 DownloadManager 已就绪则立即执行 callback，否则登记等预初始化完成后触发。
     * 调用方应在主线程调用；登记后的回调由预初始化线程 post 回主线程执行。
     */
    public static void whenDownloadManagerReady(@NonNull Context context, @NonNull Runnable callback) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        boolean runNow;
        synchronized (application.mDownloadManagerReadyCallbacks) {
            runNow = application.mDownloadManager != null;
            if (!runNow) {
                application.mDownloadManagerReadyCallbacks.add(callback);
            }
        }
        if (runNow) {
            callback.run();
        }
    }

    /** 预初始化完成后，切回主线程触发所有等待 DownloadManager 的回调 */
    private void notifyDownloadManagerReady() {
        final List<Runnable> callbacks;
        synchronized (mDownloadManagerReadyCallbacks) {
            if (mDownloadManagerReadyCallbacks.isEmpty()) {
                return;
            }
            callbacks = new ArrayList<>(mDownloadManagerReadyCallbacks);
            mDownloadManagerReadyCallbacks.clear();
        }
        new Handler(Looper.getMainLooper()).post(() -> {
            for (Runnable callback : callbacks) {
                try {
                    callback.run();
                } catch (Throwable t) {
                    Log.e(TAG, "DownloadManager ready callback failed", t);
                }
            }
        });
    }

    @NonNull
    public static Hosts getHosts(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        if (application.mHosts == null) {
            application.mHosts = new Hosts(application, "hosts.db");
        }
        return application.mHosts;
    }

    @NonNull
    public static FavouriteStatusRouter getFavouriteStatusRouter() {
        return getFavouriteStatusRouter(getInstance());
    }

    @NonNull
    public static FavouriteStatusRouter getFavouriteStatusRouter(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        if (application.mFavouriteStatusRouter == null) {
            application.mFavouriteStatusRouter = new FavouriteStatusRouter();
        }
        return application.mFavouriteStatusRouter;
    }

    @NonNull
    public static String getDeveloperEmail() {
        return "xiaojieonly$foxmail.com".replace('$', '@');
    }

    public void registerActivity(Activity activity) {
        mActivityList.add(activity);
    }

    public void unregisterActivity(Activity activity) {
        mActivityList.remove(activity);
    }

    @Nullable
    public Activity getTopActivity() {
        if (!mActivityList.isEmpty()) {
            return mActivityList.get(mActivityList.size() - 1);
        } else {
            return null;
        }
    }

    @NonNull
    public static Cache getOkHttpCache(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        if (application.mOkHttpCache == null) {
            application.mOkHttpCache = new Cache(new File(application.getCacheDir(), "http_cache"), 50L * 1024L * 1024L);
        }
        return application.mOkHttpCache;
    }

    // Avoid crash on some "energy saving" devices
    @Override
    public ComponentName startService(Intent service) {
        try {
            return super.startService(service);
        } catch (Throwable t) {
            ExceptionUtils.throwIfFatal(t);
            return null;
        }
    }

    // Avoid crash on some "energy saving" devices
    @Override
    public boolean bindService(Intent service, ServiceConnection conn, int flags) {
        try {
            return super.bindService(service, conn, flags);
        } catch (Throwable t) {
            ExceptionUtils.throwIfFatal(t);
            return false;
        }
    }

    // Avoid crash on some "energy saving" devices
    @Override
    public void unbindService(ServiceConnection conn) {
        try {
            super.unbindService(conn);
        } catch (Throwable t) {
            ExceptionUtils.throwIfFatal(t);
        }
    }

    public static boolean addDownloadTorrent(@NonNull Context context, String url) {
        EhApplication application = ((EhApplication) context.getApplicationContext());

        if (application.torrentList.contains(url)) {
            return false;
        }

        application.torrentList.add(url);
        return true;
    }

    public static void removeDownloadTorrent(@NonNull Context context, String url) {
        EhApplication application = ((EhApplication) context.getApplicationContext());

        application.torrentList.remove(url);
    }

    /**
     * 将用户订阅标签列表存入内存缓存
     *
     */
    public static void saveUserTagList(@NonNull Context context, UserTagList userTagList) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        application.userTagList = userTagList;
    }

    /**
     * 从内存缓存中获取用户订阅标签列表
     *
     */
    public static UserTagList getUserTagList(@NonNull Context context) {
        EhApplication application = ((EhApplication) context.getApplicationContext());
        return application.userTagList;
    }

    public void showEventPane(String html){
        if (!Settings.getShowEhEvents()){
            return;
        }
        if (html==null){
            return;
        }
        Activity activity = getTopActivity();
        if (activity != null) {
            activity.runOnUiThread(() -> {
                AlertDialog dialog = new AlertDialog.Builder(activity)
                        .setMessage(Html.fromHtml(html))
                        .setPositiveButton(android.R.string.ok, null)
                        .create();
                dialog.setOnShowListener(d -> {
                    final View messageView = dialog.findViewById(android.R.id.message);
                    if (messageView instanceof TextView) {
                        ((TextView) messageView).setMovementMethod(LinkMovementMethod.getInstance());
                    }
                });
                try {
                    dialog.show();
                } catch (Throwable t) {
                    // ignore
                }
            });
        }
    }

    /**
     * 显示eh事件
     *
     */
    public void showEventPane(EhNewsDetail result) {
        ehNewsDetail = result;
        String html = result.getEventPane();
        showEventPane(html);
    }

    @Nullable
    public EhNewsDetail getEhNewsDetail(){
        return ehNewsDetail;
    }

    public static ExecutorService getExecutorService(@NonNull Context context){
        EhApplication application = ((EhApplication) context.getApplicationContext());
        return  application.executorService;
    }

}
