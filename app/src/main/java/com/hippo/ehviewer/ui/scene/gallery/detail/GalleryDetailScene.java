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

package com.hippo.ehviewer.ui.scene.gallery.detail;


import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.util.Pair;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.RatingBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.IntDef;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.PopupMenu;
import androidx.collection.LruCache;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.core.content.res.ResourcesCompat;
import androidx.core.view.ViewCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentTransaction;
import androidx.transition.TransitionInflater;

import com.hippo.android.resource.AttrResources;
import com.hippo.beerbelly.BeerBelly;
import com.hippo.conaco.DataContainer;
import com.hippo.conaco.Unikery;
import com.hippo.drawable.RoundSideRectDrawable;
import com.hippo.drawerlayout.DrawerLayout;
import com.hippo.ehviewer.Analytics;
import com.hippo.ehviewer.AppConfig;
import com.hippo.ehviewer.EhApplication;
import com.hippo.ehviewer.EhDB;
import com.hippo.ehviewer.R;
import com.hippo.ehviewer.Settings;
import com.hippo.ehviewer.UrlOpener;
import com.hippo.ehviewer.client.EhCacheKeyFactory;
import com.hippo.ehviewer.client.EhClient;
import com.hippo.ehviewer.client.EhEngine;
import com.hippo.ehviewer.client.EhFilter;
import com.hippo.ehviewer.client.EhRequest;
import com.hippo.ehviewer.client.EhTagDatabase;
import com.hippo.ehviewer.client.EhUrl;
import com.hippo.ehviewer.client.EhUtils;
import com.hippo.ehviewer.client.data.GalleryComment;
import com.hippo.ehviewer.client.data.GalleryCommentList;
import com.hippo.ehviewer.client.data.GalleryDetail;
import com.hippo.ehviewer.client.data.GalleryInfo;
import com.hippo.ehviewer.client.data.GalleryTagGroup;
import com.hippo.ehviewer.client.data.ListUrlBuilder;
import com.hippo.ehviewer.client.data.PreviewSet;
import com.hippo.ehviewer.client.data.userTag.UserTagList;
import com.hippo.ehviewer.client.exception.NoHAtHClientException;
import com.hippo.ehviewer.client.parser.GalleryDetailUrlParser;
import com.hippo.ehviewer.client.parser.RateGalleryParser;
import com.hippo.ehviewer.dao.DownloadInfo;
import com.hippo.ehviewer.dao.Filter;
import com.hippo.ehviewer.download.DownloadGalleryMetaHelper;
import com.hippo.ehviewer.download.DownloadManager;
import com.hippo.ehviewer.spider.SpiderDen;
import com.hippo.ehviewer.spider.SpiderQueen;
import com.hippo.ehviewer.ui.CommonOperations;
import com.hippo.ehviewer.ui.GalleryActivity;
import com.hippo.ehviewer.ui.MainActivity;
import com.hippo.ehviewer.ui.annotation.WholeLifeCircle;
import com.hippo.ehviewer.ui.dialog.ArchiverDownloadDialog;
import com.hippo.ehviewer.ui.scene.BaseScene;
import com.hippo.ehviewer.ui.scene.EhCallback;
import com.hippo.ehviewer.ui.scene.GalleryCommentsScene;
import com.hippo.ehviewer.ui.scene.GalleryInfoScene;
import com.hippo.ehviewer.ui.scene.GalleryPreviewsScene;
import com.hippo.ehviewer.ui.scene.TransitionNameFactory;
import com.hippo.ehviewer.ui.scene.download.DownloadsScene;
import com.hippo.ehviewer.ui.scene.download.part.DownloadBatchActions;
import com.hippo.ehviewer.ui.scene.download.part.ThumbDataContainer;
import com.hippo.ehviewer.ui.scene.gallery.list.FavoritesScene;
import com.hippo.ehviewer.ui.scene.gallery.list.GalleryListScene;
import com.hippo.ehviewer.ui.scene.gallery.list.GalleryListSceneDialog;
import com.hippo.ehviewer.ui.scene.history.HistoryScene;
import com.hippo.ehviewer.util.ClipboardUtil;
import com.hippo.ehviewer.util.CrashlyticsUtils;
import com.hippo.ehviewer.util.GalleryParentStore;
import com.hippo.ehviewer.widget.ArchiverDownloadProgress;
import com.hippo.ehviewer.widget.GalleryRatingBar;
import com.hippo.lib.yorozuya.AssertUtils;
import com.hippo.lib.yorozuya.IOUtils;
import com.hippo.lib.yorozuya.IntIdGenerator;
import com.hippo.lib.yorozuya.SimpleHandler;
import com.hippo.lib.yorozuya.ViewUtils;
import com.hippo.reveal.ViewAnimationUtils;
import com.hippo.ripple.Ripple;
import com.hippo.scene.Announcer;
import com.hippo.scene.SceneFragment;
import com.hippo.scene.TransitionHelper;
import com.hippo.text.Html;
import com.hippo.text.URLImageGetter;
import com.hippo.util.AppHelper;
import com.hippo.util.DrawableManager;
import com.hippo.util.ExceptionUtils;
import com.hippo.util.ReadableTime;
import com.hippo.view.ViewTransition;
import com.hippo.widget.AutoWrapLayout;
import com.hippo.widget.LoadImageView;
import com.hippo.widget.ObservedTextView;
import com.hippo.widget.ProgressView;
import com.hippo.widget.SimpleGridAutoSpanLayout;

import com.hippo.ehviewer.spider.SpiderDen;
import com.hippo.ehviewer.spider.SpiderInfo;
import com.hippo.ehviewer.util.CbzUtils;
import com.hippo.ehviewer.util.DirectoryOpener;
import okhttp3.OkHttpClient;
import com.hippo.unifile.UniFile;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;

import okhttp3.OkHttpClient;

public class GalleryDetailScene extends BaseScene implements View.OnClickListener,
        com.hippo.ehviewer.download.DownloadManager.DownloadInfoListener,
        View.OnLongClickListener {

    @IntDef({STATE_INIT, STATE_NORMAL, STATE_REFRESH, STATE_REFRESH_HEADER, STATE_FAILED})
    @Retention(RetentionPolicy.SOURCE)
    private @interface State {
    }

    private static final int REQUEST_CODE_COMMENT_GALLERY = 0;
    static final int REQUEST_CODE_VIEW_UPDATE_TARGET_DETAIL = 1;

    private static final int STATE_INIT = -1;
    private static final int STATE_NORMAL = 0;
    private static final int STATE_REFRESH = 1;
    private static final int STATE_REFRESH_HEADER = 2;
    private static final int STATE_FAILED = 3;

    public final static String KEY_ACTION = "action";
    public static final String ACTION_GALLERY_INFO = "action_gallery_info";
    public static final String ACTION_DOWNLOAD_GALLERY_INFO = "action_download_gallery_info";
    public static final String ACTION_GID_TOKEN = "action_gid_token";

    public static final String KEY_GALLERY_INFO = "gallery_info";
    public static final String KEY_GID = "gid";
    public static final String KEY_TOKEN = "token";
    public static final String KEY_PAGE = "page";

    private static final String KEY_GALLERY_DETAIL = "gallery_detail";
    private static final String KEY_REQUEST_ID = "request_id";

    private static final boolean TRANSITION_ANIMATION_DISABLED = true;

    /*---------------
     View life cycle
     ---------------*/
    @Nullable
    private TextView mTip;
    @Nullable
    private ViewTransition mViewTransition;
    // Header
    @Nullable
    private View mHeader;
    @Nullable
    private View mColorBg;
    @Nullable
    private LoadImageView mThumb;
    @Nullable
    private TextView mTitle;
    @Nullable
    private TextView mUploader;
    @Nullable
    private TextView mCategory;
    @Nullable
    private TextView mDownloadLabel;
    @Nullable
    private ImageView mOtherActions;
    @Nullable
    private ViewGroup mActionGroup;
    @Nullable
    private TextView mDownload;
    @Nullable
    private TextView mHaveNewVersion;
    @Nullable
    private TextView mHaveOldVersion;
    public static class OldVersion {
        public long gid;
        public String token;
        public String title;
        public String versionUrl;
        public boolean isDownloaded;
        public String posted;
        public int downloadState = DownloadInfo.STATE_INVALID;
        @Nullable
        public DownloadInfo downloadInfo;
        @Nullable
        public GalleryDetail galleryDetail;
        public boolean isOnSmb;
        @Nullable
        public com.hippo.ehviewer.ui.scene.download.part.StorageDetector.StorageLocation storageLocation;

        public OldVersion copy() {
            OldVersion c = new OldVersion();
            c.gid = this.gid;
            c.token = this.token;
            c.title = this.title;
            c.versionUrl = this.versionUrl;
            c.isDownloaded = this.isDownloaded;
            c.posted = this.posted;
            c.downloadState = this.downloadState;
            c.downloadInfo = this.downloadInfo;
            c.galleryDetail = this.galleryDetail;
            c.isOnSmb = this.isOnSmb;
            c.storageLocation = this.storageLocation;
            return c;
        }
    }

    private static class CachedOldVersionsEntry {
        @Nullable
        final String parentUrl;
        @NonNull
        final List<OldVersion> versions;
        final boolean fullyTraced;

        CachedOldVersionsEntry(@Nullable String parentUrl, @NonNull List<OldVersion> versions, boolean fullyTraced) {
            this.parentUrl = parentUrl;
            this.versions = versions;
            this.fullyTraced = fullyTraced;
        }
    }

    private static final LruCache<Long, CachedOldVersionsEntry> sOldVersionsCache = new LruCache<>(25);

    private static List<OldVersion> copyOldVersionList(@NonNull List<OldVersion> src) {
        List<OldVersion> copy = new ArrayList<>(src.size());
        for (OldVersion ov : src) {
            copy.add(ov.copy());
        }
        return copy;
    }

    public static void fillOldVersionStorageInfo(@NonNull OldVersion ov) {
        if (ov.downloadInfo != null) {
            com.hippo.ehviewer.ui.scene.download.part.StorageDetector.StorageLocation loc =
                    com.hippo.ehviewer.ui.scene.download.part.StorageDetector.detectCached(ov.downloadInfo);
            ov.storageLocation = loc;
            ov.isOnSmb = (loc == com.hippo.ehviewer.ui.scene.download.part.StorageDetector.StorageLocation.SMB
                    || loc == com.hippo.ehviewer.ui.scene.download.part.StorageDetector.StorageLocation.BOTH);
        } else if (ov.gid > 0) {
            boolean smb = com.hippo.ehviewer.smb.SmbStorageTracker.INSTANCE.isOnSmb(ov.gid);
            ov.isOnSmb = smb;
            ov.storageLocation = smb ? com.hippo.ehviewer.ui.scene.download.part.StorageDetector.StorageLocation.SMB
                    : com.hippo.ehviewer.ui.scene.download.part.StorageDetector.StorageLocation.UNKNOWN;
        }
    }

    public static void ensureDownloadInfoPages(@Nullable Context context, @Nullable DownloadInfo di) {
        if (di == null || di.pages > 0 || context == null) {
            return;
        }
        try {
            SpiderInfo si = EhApplication.getSpiderInfoRepository(context).getFromDbOnly(di.gid);
            if (si != null && si.pages > 0) {
                di.pages = si.pages;
                return;
            }
            UniFile dir = SpiderDen.getGalleryDownloadDir(di);
            if (dir != null && dir.isDirectory()) {
                UniFile ehFile = dir.findFile(DownloadManager.DOWNLOAD_INFO_FILENAME);
                if (ehFile != null && ehFile.isFile()) {
                    SpiderInfo diskSi = SpiderInfo.readHeader(ehFile);
                    if (diskSi != null && diskSi.pages > 0) {
                        di.pages = diskSi.pages;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }
    private final List<OldVersion> mOldVersions = new ArrayList<>();
    private long mTracedOldVersionsGid = -1L;
    @Nullable
    private String mTracedOldVersionsParent = null;
    private boolean mOldVersionsFullyTraced = false;
    private volatile long mTracingOldVersionsGid = -1L;
    @Nullable
    private volatile String mTracingOldVersionsParent = null;
    private volatile int mOldVersionsTraceGeneration = 0;
    @Nullable
    private View mRead;
    // Below header
    @Nullable
    private View mBelowHeader;
    // Info
    @Nullable
    private View mInfo;
    @Nullable
    private TextView mLanguage;
    @Nullable
    private TextView mPages;
    @Nullable
    private TextView mSize;
    @Nullable
    private TextView mPosted;
    @Nullable
    private TextView mFavoredTimes;
    // Actions
    @Nullable
    private View mActions;
    @Nullable
    private TextView mRatingText;
    @Nullable
    private RatingBar mRating;
    @Nullable
    private View mHeartGroup;
    @Nullable
    private TextView mHeart;
    @Nullable
    private TextView mHeartOutline;
    @Nullable
    private TextView mTorrent;
    @Nullable
    private TextView mHaH;
    @Nullable
    private TextView mArchiver;
    @Nullable
    private TextView mShare;
    @Nullable
    private TextView mRate;
    @Nullable
    private TextView mSimilar;
    @Nullable
    private TextView mSearchCover;
    // Tags
    @Nullable
    private LinearLayout mTags;
    @Nullable
    private TextView mNoTags;
    // Comments
    @Nullable
    private LinearLayout mComments;
    @Nullable
    private TextView mCommentsText;
    // Previews
    @Nullable
    private View mPreviews;
    @Nullable
    private SimpleGridAutoSpanLayout mGridLayout;
    @Nullable
    private TextView mPreviewText;
    // Progress
    @Nullable
    private View mProgress;
    @Nullable
    private ArchiverDownloadProgress mArchiverDownloadProgress;
    @Nullable
    private ViewTransition mViewTransition2;
    @Nullable
    private PopupMenu mPopupMenu;

    @WholeLifeCircle
    private int mDownloadState;

    @Nullable
    private String mAction;
    @Nullable
    private GalleryInfo mGalleryInfo;
    private DownloadInfo mDownloadInfo;
    private long mGid;
    private String mToken;

    @Nullable
    private GalleryDetail mGalleryDetail;
    private int mRequestId = IntIdGenerator.INVALID_ID;

    @Nullable
    private TorrentDownloadController torrentDownloadController;

    private String mArchiveFormParamOr;
    private Pair<String, String>[] mArchiveList;

    @Nullable
    private Map<String, String> properties;

    @State
    private int mState = STATE_INIT;

    private boolean mModifingFavorites;

    private GalleryUpdateDialog myUpdateDialog;
    private GalleryListSceneDialog tagDialog;

    private boolean useNetWorkLoadThumb = false;

    private Context mContext;
    private MainActivity activity;

    private ExecutorService executorService;
    private EhTagDatabase ehTags;
    private boolean mLastShowTagTranslations;
    private final EhTagDatabase.UpdateListener mTagUpdateListener = db -> {
        if (mGalleryDetail != null && mTags != null && Settings.getShowTagTranslations()) {
            bindTags(mGalleryDetail.tags);
        }
    };

    private final Handler handler = new Handler(Looper.getMainLooper());

    private void handleArgs(Bundle args) {
        synchronized (mOldVersions) {
            mOldVersions.clear();
        }
        mTracedOldVersionsGid = -1L;
        mTracedOldVersionsParent = null;
        mOldVersionsFullyTraced = false;
        mTracingOldVersionsGid = -1L;
        mTracingOldVersionsParent = null;
        mOldVersionsTraceGeneration++;
        if (args == null) {
            return;
        }

        String action = args.getString(KEY_ACTION);
        mAction = action;
        if (ACTION_GALLERY_INFO.equals(action)) {
            mGalleryInfo = args.getParcelable(KEY_GALLERY_INFO);
            // Add history
            if (null != mGalleryInfo) {
                EhDB.putHistoryInfo(mGalleryInfo);
            }
        } else if (ACTION_GID_TOKEN.equals(action)) {
            mGid = args.getLong(KEY_GID);
            mToken = args.getString(KEY_TOKEN);
        } else if (ACTION_DOWNLOAD_GALLERY_INFO.equals(action)) {
            try {
                mDownloadInfo = args.getParcelable(KEY_GALLERY_INFO);
                mGalleryInfo = mDownloadInfo;
                if (null != mGalleryInfo) {
                    EhDB.putHistoryInfo(mGalleryInfo);
                }
            } catch (ClassCastException e) {
                mGalleryInfo = args.getParcelable(KEY_GALLERY_INFO);
                if (null != mGalleryInfo) {
                    EhDB.putHistoryInfo(mGalleryInfo);
                }
            }
            // Add history

        }
    }

    @Nullable
    private String getGalleryDetailUrl() {
        long gid;
        String token;
        if (mGalleryDetail != null) {
            gid = mGalleryDetail.gid;
            token = mGalleryDetail.token;
        } else if (mGalleryInfo != null) {
            gid = mGalleryInfo.gid;
            token = mGalleryInfo.token;
        } else if (ACTION_GID_TOKEN.equals(mAction)) {
            gid = mGid;
            token = mToken;
        } else {
            return null;
        }
        return EhUrl.getGalleryDetailUrl(gid, token, 0, false);
    }

    // -1 for error
    private long getGid() {
        if (mGalleryDetail != null) {
            return mGalleryDetail.gid;
        } else if (mGalleryInfo != null) {
            return mGalleryInfo.gid;
        } else if (ACTION_GID_TOKEN.equals(mAction)) {
            return mGid;
        } else {
            return -1;
        }
    }

    private String getToken() {
        if (mGalleryDetail != null) {
            return mGalleryDetail.token;
        } else if (mGalleryInfo != null) {
            return mGalleryInfo.token;
        } else if (ACTION_GID_TOKEN.equals(mAction)) {
            return mToken;
        } else {
            return null;
        }
    }

    private String getUploader() {
        if (mGalleryDetail != null) {
            return mGalleryDetail.uploader;
        } else if (mGalleryInfo != null) {
            return mGalleryInfo.uploader;
        } else {
            return null;
        }
    }

    // -1 for error
    private int getCategory() {
        if (mGalleryDetail != null) {
            return mGalleryDetail.category;
        } else if (mGalleryInfo != null) {
            return mGalleryInfo.category;
        } else {
            return -1;
        }
    }

    GalleryInfo getGalleryInfo() {
        if (null != mGalleryDetail) {
            return mGalleryDetail;
        } else if (null != mGalleryInfo) {
            return mGalleryInfo;
        } else {
            return null;
        }
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (savedInstanceState == null) {
            onInit();
        } else {
            onRestore(savedInstanceState);
        }

        if (null == properties && mGalleryInfo != null) {

            Date date = new Date();
            @SuppressLint("SimpleDateFormat") DateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
            properties = new HashMap<>();
            properties.put("Title", mGalleryInfo.title);
            properties.put("Time", dateFormat.format(date));
        }

        torrentDownloadController = new TorrentDownloadController(new TorrentDownloadController.Host() {
            @Override
            public @Nullable Context getEHContext() {
                return GalleryDetailScene.this.getEHContext();
            }

            @Override
            public boolean isHostActive() {
                return isAdded() && getActivity() != null;
            }

            @Override
            public void retryTorrentDownload() {
                showTorrentListDialog();
            }
        }, mGid, mToken);
    }

    private void onInit() {
        handleArgs(getArguments());
    }

    private void onRestore(Bundle savedInstanceState) {
        mAction = savedInstanceState.getString(KEY_ACTION);
        mGalleryInfo = savedInstanceState.getParcelable(KEY_GALLERY_INFO);
        mGid = savedInstanceState.getLong(KEY_GID);
        mToken = savedInstanceState.getString(KEY_TOKEN);
        mGalleryDetail = savedInstanceState.getParcelable(KEY_GALLERY_DETAIL);
        mRequestId = savedInstanceState.getInt(KEY_REQUEST_ID);
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);

        if (mAction != null) {
            outState.putString(KEY_ACTION, mAction);
        }
        if (mGalleryInfo != null) {
            outState.putParcelable(KEY_GALLERY_INFO, mGalleryInfo);
        }
        outState.putLong(KEY_GID, mGid);
        if (mToken != null) {
            outState.putString(KEY_TOKEN, mToken);
        }
        if (mGalleryDetail != null) {
            outState.putParcelable(KEY_GALLERY_DETAIL, mGalleryDetail);
        }
        outState.putInt(KEY_REQUEST_ID, mRequestId);
    }

    @Nullable
    @Override
    public View onCreateView2(LayoutInflater inflater, @Nullable ViewGroup container,
                              @Nullable Bundle savedInstanceState) {
        Context context = getEHContext();
        // Get download state
        long gid = getGid();
        if (gid != -1) {
            AssertUtils.assertNotNull(context);
            mDownloadState = EhApplication.getDownloadManager(context).getDownloadState(gid);
        } else {
            mDownloadState = DownloadInfo.STATE_INVALID;
        }

        View view = inflater.inflate(R.layout.scene_gallery_detail, container, false);

        ViewGroup main = (ViewGroup) ViewUtils.$$(view, R.id.main);
        View mainView = ViewUtils.$$(main, R.id.scroll_view);
        View progressView = ViewUtils.$$(main, R.id.progress_view);
        mTip = (TextView) ViewUtils.$$(main, R.id.tip);
        mViewTransition = new ViewTransition(mainView, progressView, mTip);

        assert context != null;
        AssertUtils.assertNotNull(context);

        View actionsScrollView = ViewUtils.$$(view, R.id.actions_scroll_view);
        setDrawerGestureBlocker(new DrawerLayout.GestureBlocker() {
            private void transformPointToViewLocal(int[] point, View child) {
                ViewParent viewParent = child.getParent();

                while (viewParent instanceof View view) {
                    point[0] += view.getScrollX() - child.getLeft();
                    point[1] += view.getScrollY() - child.getTop();

                    if (view instanceof DrawerLayout) {
                        break;
                    }

                    child = view;
                    viewParent = child.getParent();
                }
            }

            @Override
            public boolean shouldBlockGesture(MotionEvent ev) {
                int[] point = new int[]{(int) ev.getX(), (int) ev.getY()};
                transformPointToViewLocal(point, actionsScrollView);
                return !isDrawersVisible()
                        && point[0] > 0 && point[0] < actionsScrollView.getWidth()
                        && point[1] > 0 && point[1] < actionsScrollView.getHeight();
            }
        });

        Drawable drawable = DrawableManager.getVectorDrawable(context, R.drawable.big_sad_pandroid);
        drawable.setBounds(0, 0, drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight());
        mTip.setCompoundDrawables(null, drawable, null, null);
        mTip.setOnClickListener(this);

        mBelowHeader = mainView.findViewById(R.id.below_header);
        View belowHeader = mBelowHeader;

        boolean isDarkTheme = !AttrResources.getAttrBoolean(context, androidx.appcompat.R.attr.isLightTheme);
        mHeader = ViewUtils.$$(belowHeader, R.id.header);
        mColorBg = ViewUtils.$$(mHeader, R.id.color_bg);
        mThumb = (LoadImageView) ViewUtils.$$(mHeader, R.id.thumb);
        mTitle = (TextView) ViewUtils.$$(mHeader, R.id.title);
        mUploader = (TextView) ViewUtils.$$(mHeader, R.id.uploader);
        mCategory = (TextView) ViewUtils.$$(mHeader, R.id.category);
        mDownloadLabel = (TextView) ViewUtils.$$(mHeader, R.id.download_label);
        mOtherActions = (ImageView) ViewUtils.$$(mHeader, R.id.other_actions);
        mActionGroup = (ViewGroup) ViewUtils.$$(mHeader, R.id.action_card);
        mDownload = (TextView) ViewUtils.$$(mActionGroup, R.id.download);
        mHaveNewVersion = (TextView) ViewUtils.$$(mHeader, R.id.new_version);
        mHaveOldVersion = (TextView) ViewUtils.$$(mHeader, R.id.old_version);
        mArchiverDownloadProgress = (ArchiverDownloadProgress) ViewUtils.$$(mHeader, R.id.archiver_download_progress);
        mRead = ViewUtils.$$(mActionGroup, R.id.read);
        Ripple.addRipple(mThumb, isDarkTheme);
        Ripple.addRipple(mOtherActions, isDarkTheme);
        Ripple.addRipple(mDownload, isDarkTheme);
        Ripple.addRipple(mRead, isDarkTheme);
        if (mHaveOldVersion != null) {
            Ripple.addRipple(mHaveOldVersion, isDarkTheme);
            mHaveOldVersion.setOnClickListener(this);
        }
        mThumb.setOnClickListener(this);
        mUploader.setOnClickListener(this);
        mCategory.setOnClickListener(this);
        if (mDownloadLabel != null) {
            Ripple.addRipple(mDownloadLabel, isDarkTheme);
            mDownloadLabel.setOnClickListener(this);
        }
        mOtherActions.setOnClickListener(this);
        mDownload.setOnClickListener(this);
        mDownload.setOnLongClickListener(this);
        mHaveNewVersion.setOnClickListener(this);
        mRead.setOnClickListener(this);
        mTitle.setOnClickListener(this);

        mUploader.setOnLongClickListener(this);


        mInfo = ViewUtils.$$(belowHeader, R.id.info);
        mLanguage = (TextView) ViewUtils.$$(mInfo, R.id.language);
        mPages = (TextView) ViewUtils.$$(mInfo, R.id.pages);
        mSize = (TextView) ViewUtils.$$(mInfo, R.id.size);
        mPosted = (TextView) ViewUtils.$$(mInfo, R.id.posted);
        mFavoredTimes = (TextView) ViewUtils.$$(mInfo, R.id.favoredTimes);
        Ripple.addRipple(mInfo, isDarkTheme);
        mInfo.setOnClickListener(this);

        mActions = ViewUtils.$$(belowHeader, R.id.actions);
        mRatingText = (TextView) ViewUtils.$$(mActions, R.id.rating_text);
        mRating = (RatingBar) ViewUtils.$$(mActions, R.id.rating);
        mHeartGroup = ViewUtils.$$(mActions, R.id.heart_group);
        mHeart = (TextView) ViewUtils.$$(mHeartGroup, R.id.heart);
        mHeartOutline = (TextView) ViewUtils.$$(mHeartGroup, R.id.heart_outline);
        mTorrent = (TextView) ViewUtils.$$(mActions, R.id.torrent);
        mHaH = (TextView) ViewUtils.$$(mActions, R.id.h_h);
        mArchiver = (TextView) ViewUtils.$$(mActions, R.id.archiver);
        mShare = (TextView) ViewUtils.$$(mActions, R.id.share);
        mRate = (TextView) ViewUtils.$$(mActions, R.id.rate);
        mSimilar = (TextView) ViewUtils.$$(mActions, R.id.similar);
        mSearchCover = (TextView) ViewUtils.$$(mActions, R.id.search_cover);
        Ripple.addRipple(mHeartGroup, isDarkTheme);
        Ripple.addRipple(mTorrent, isDarkTheme);
        Ripple.addRipple(mHaH, isDarkTheme);
        Ripple.addRipple(mArchiver, isDarkTheme);
        Ripple.addRipple(mShare, isDarkTheme);
        Ripple.addRipple(mRate, isDarkTheme);
        Ripple.addRipple(mSimilar, isDarkTheme);
        Ripple.addRipple(mSearchCover, isDarkTheme);
        mHeartGroup.setOnClickListener(this);
        mHeartGroup.setOnLongClickListener(this);
        mTorrent.setOnClickListener(this);
        mHaH.setOnClickListener(this);
        mArchiver.setOnClickListener(this);
        mShare.setOnClickListener(this);
        mRate.setOnClickListener(this);
        mSimilar.setOnClickListener(this);
        mSearchCover.setOnClickListener(this);
        ensureActionDrawable(context);

        mTags = (LinearLayout) ViewUtils.$$(belowHeader, R.id.tags);
        mNoTags = (TextView) ViewUtils.$$(mTags, R.id.no_tags);

        mComments = (LinearLayout) ViewUtils.$$(belowHeader, R.id.comments);
        mCommentsText = (TextView) ViewUtils.$$(mComments, R.id.comments_text);
        if (!Settings.getShowGalleryComment()) {
            mComments.setVisibility(View.GONE);
            mCommentsText.setVisibility(View.GONE);
        }
        if (!Settings.getShowGalleryRating()) {
            mRating.setVisibility(View.INVISIBLE);
            mRatingText.setVisibility(View.INVISIBLE);
        }

        Ripple.addRipple(mComments, isDarkTheme);
        mComments.setOnClickListener(this);

        mPreviews = ViewUtils.$$(belowHeader, R.id.previews);
        mGridLayout = (SimpleGridAutoSpanLayout) ViewUtils.$$(mPreviews, R.id.grid_layout);
        mPreviewText = (TextView) ViewUtils.$$(mPreviews, R.id.preview_text);
        Ripple.addRipple(mPreviews, isDarkTheme);
        mPreviews.setOnClickListener(this);

        mProgress = ViewUtils.$$(mainView, R.id.progress);

        mViewTransition2 = new ViewTransition(mBelowHeader, mProgress);

        if (prepareData()) {
            if (mGalleryDetail != null) {
                bindViewSecond();
                setTransitionName();
                adjustViewVisibility(STATE_NORMAL, false);
            } else if (mGalleryInfo != null) {
                bindViewFirst();
                setTransitionName();
                adjustViewVisibility(STATE_REFRESH_HEADER, false);
            } else {
                adjustViewVisibility(STATE_REFRESH, false);
            }
        } else {
            mTip.setText(R.string.error_cannot_find_gallery);
            adjustViewVisibility(STATE_FAILED, false);
        }

        EhApplication.getDownloadManager(context).addDownloadInfoListener(this);
        if (myUpdateDialog == null) {
            myUpdateDialog = new GalleryUpdateDialog(this, context);
            myUpdateDialog.setOnUpdateConfirmListener(request -> {
                // 用户确认更新，执行更新流程
                executeGalleryUpdate(request);
            });
        }
        return view;
    }

    @Override
    public void onViewCreated(View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        EhTagDatabase.addUpdateListener(mTagUpdateListener);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (mGalleryDetail != null && mTags != null) {
            Context ctx = getEHContext();
            boolean showTranslations = Settings.getShowTagTranslations();
            EhTagDatabase currentDb = (ctx != null && showTranslations)
                    ? EhTagDatabase.getInstance(ctx) : null;
            if (currentDb != ehTags || mLastShowTagTranslations != showTranslations) {
                bindTags(mGalleryDetail.tags);
            }
        }
        GalleryInfo info = getGalleryInfo();
        if (info != null && mGalleryDetail != null && mPages != null) {
            bindReadProgress(info);
        }
        updateDownloadLabelBadge();
        if (myUpdateDialog != null) {
            View root = getView();
            if (root != null) {
                root.post(() -> {
                    if (getEHContext() != null && myUpdateDialog != null) {
                        myUpdateDialog.restorePendingModeDialogIfNeeded();
                    }
                });
            }
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        mTracingOldVersionsGid = -1L;
        mTracingOldVersionsParent = null;
        mOldVersionsTraceGeneration++;
        EhTagDatabase.removeUpdateListener(mTagUpdateListener);

        Context context = getEHContext();
        AssertUtils.assertNotNull(context);
        EhApplication.getDownloadManager(context).removeDownloadInfoListener(this);

        setDrawerGestureBlocker(null);

        mTip = null;
        mViewTransition = null;

        mHeader = null;
        mColorBg = null;
        mThumb = null;
        mTitle = null;
        mUploader = null;
        mCategory = null;
        mDownloadLabel = null;
        mOtherActions = null;
        mActionGroup = null;
        mDownload = null;
        mHaveNewVersion = null;
        mRead = null;
        mBelowHeader = null;
        mArchiverDownloadProgress = null;

        mInfo = null;
        mLanguage = null;
        mPages = null;
        mSize = null;
        mPosted = null;
        mFavoredTimes = null;

        mActions = null;
        mRatingText = null;
        mRating = null;
        mHeartGroup = null;
        mHeart = null;
        mHeartOutline = null;
        mTorrent = null;
        mHaH = null;
        mArchiver = null;
        mShare = null;
        mRate = null;
        mSimilar = null;
        mSearchCover = null;

        mTags = null;
        mNoTags = null;

        mComments = null;
        mCommentsText = null;

        mPreviews = null;
        mGridLayout = null;
        mPreviewText = null;

        mProgress = null;

        mViewTransition2 = null;

        mPopupMenu = null;

        properties = null;
        if (torrentDownloadController != null) {
            torrentDownloadController.release();
        }
    }

    private boolean prepareData() {
        Context context = getEHContext();
        AssertUtils.assertNotNull(context);

        if (mGalleryDetail != null) {
            return true;
        }

        long gid = getGid();
        if (gid == -1) {
            return false;
        }

        // Get from cache
        mGalleryDetail = EhApplication.getGalleryDetailCache(context).get(gid);
        if (mGalleryDetail != null) {
            return true;
        }

        EhApplication application = (EhApplication) context.getApplicationContext();
        if (application.containGlobalStuff(mRequestId)) {
            // request exist
            return true;
        }

        // Do request
        return request();
    }

    private boolean request(String url, int resultMode) {
        Context context = getEHContext();
        MainActivity activity = getActivity2();

        if (null == context || null == activity || null == url) {
            return false;
        }

        EhClient.Callback<GalleryDetail> callback = new GetGalleryDetailListener(context,
                activity.getStageId(), getTag(), resultMode);
        mRequestId = ((EhApplication) context.getApplicationContext()).putGlobalStuff(callback);
        EhRequest request = new EhRequest()
                .setMethod(EhClient.METHOD_GET_GALLERY_DETAIL)
                .setArgs(url)
                .setCallback(callback);
        EhApplication.getEhClient(context).execute(request);

        return true;
    }

    private boolean request() {
        String url = getGalleryDetailUrl();
        return request(url, GetGalleryDetailListener.RESULT_DETAIL);
    }

    private void setActionDrawable(TextView text, Drawable drawable) {
        drawable.setBounds(0, 0, drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight());
        text.setCompoundDrawables(null, drawable, null, null);
    }

    private void ensureActionDrawable(Context context) {
        Drawable heart = DrawableManager.getVectorDrawable(context, R.drawable.v_heart_primary_x48);
        if (mHeart != null) {
            setActionDrawable(mHeart, heart);
        }
        Drawable heartOutline = DrawableManager.getVectorDrawable(context, R.drawable.v_heart_outline_primary_x48);
        if (mHeartOutline != null) {
            setActionDrawable(mHeartOutline, heartOutline);
        }
        Drawable torrent = DrawableManager.getVectorDrawable(context, R.drawable.v_utorrent_primary_x48);
        if (mTorrent != null) {
            setActionDrawable(mTorrent, torrent);
        }
        Drawable archiver = DrawableManager.getVectorDrawable(context, R.drawable.v_archiver_primary_x48);
        if (mArchiver != null) {
            setActionDrawable(mArchiver, archiver);
        }
        Drawable archiveHH = DrawableManager.getVectorDrawable(context, R.drawable.v_archive_hh_primary_x48);
        if (mHaH != null) {
            setActionDrawable(mHaH, archiveHH);
        }

        Drawable share = DrawableManager.getVectorDrawable(context, R.drawable.v_share_primary_x48);
        if (mShare != null) {
            setActionDrawable(mShare, share);
        }
        Drawable rate = DrawableManager.getVectorDrawable(context, R.drawable.v_thumb_up_primary_x48);
        if (mRate != null) {
            setActionDrawable(mRate, rate);
        }
        Drawable similar = DrawableManager.getVectorDrawable(context, R.drawable.v_similar_primary_x48);
        if (mSimilar != null) {
            setActionDrawable(mSimilar, similar);
        }
        Drawable searchCover = DrawableManager.getVectorDrawable(context, R.drawable.v_file_find_primary_x48);
        if (mSearchCover != null) {
            setActionDrawable(mSearchCover, searchCover);
        }
    }

    private boolean createCircularReveal() {
        if (mColorBg == null) {
            return false;
        }

        int w = mColorBg.getWidth();
        int h = mColorBg.getHeight();
        if (ViewCompat.isAttachedToWindow(mColorBg) && w != 0 && h != 0) {
            Context context = getEHContext();
            if (context == null) {
                return false;
            }
            Resources resources = context.getResources();
            int keylineMargin = resources.getDimensionPixelSize(R.dimen.keyline_margin);
            int thumbWidth = resources.getDimensionPixelSize(R.dimen.gallery_detail_thumb_width);
            int thumbHeight = resources.getDimensionPixelSize(R.dimen.gallery_detail_thumb_height);

            int x = thumbWidth / 2 + keylineMargin;
            int y = thumbHeight / 2 + keylineMargin;

            int radiusX = Math.max(Math.abs(x), Math.abs(w - x));
            int radiusY = Math.max(Math.abs(y), Math.abs(h - y));
            float radius = (float) Math.hypot(radiusX, radiusY);

            ViewAnimationUtils.createCircularReveal(mColorBg, x, y, 0, radius).setDuration(300).start();
            return true;
        } else {
            return false;
        }
    }

    private void adjustViewVisibility(int state, boolean animation) {
        if (state == mState) {
            return;
        }
        if (mViewTransition == null || mViewTransition2 == null) {
            return;
        }

        int oldState = mState;
        mState = state;

        animation = !TRANSITION_ANIMATION_DISABLED && animation;

        switch (state) {
            case STATE_NORMAL:
                // Show mMainView
                mViewTransition.showView(0, animation);
                // Show mBelowHeader
                mViewTransition2.showView(0, animation);
                break;
            case STATE_REFRESH:
                // Show mProgressView
                mViewTransition.showView(1, animation);
                break;
            case STATE_REFRESH_HEADER:
                // Show mMainView
                mViewTransition.showView(0, animation);
                // Show mProgress
                mViewTransition2.showView(1, animation);
                break;
            default:
            case STATE_INIT:
            case STATE_FAILED:
                // Show mFailedView
                mViewTransition.showView(2, animation);
                break;
        }
        Context context = getEHContext();
        if (context == null) {
            return;
        }
        if ((oldState == STATE_INIT || oldState == STATE_FAILED || oldState == STATE_REFRESH) &&
                (state == STATE_NORMAL || state == STATE_REFRESH_HEADER) && AttrResources.getAttrBoolean(context, androidx.appcompat.R.attr.isLightTheme)) {
            if (!createCircularReveal()) {
                SimpleHandler.getInstance().post(this::createCircularReveal);
            }
        }
    }

    private void bindViewFirst() {
        if (mGalleryDetail != null) {
            return;
        }
        if (mThumb == null || mTitle == null || mUploader == null || mCategory == null) {
            return;
        }

        if ((ACTION_GALLERY_INFO.equals(mAction) || ACTION_DOWNLOAD_GALLERY_INFO.equals(mAction)) && mGalleryInfo != null) {
            GalleryInfo gi = mGalleryInfo;
            loadDetailCoverThumb(gi.gid, gi.thumb, true);
            mTitle.setText(EhUtils.getSuitableTitle(gi));
            mUploader.setText(gi.uploader);
            mCategory.setText(EhUtils.getCategory(gi.category));
            mCategory.setTextColor(EhUtils.getCategoryColor(gi.category));
            updateDownloadText();
            updateDownloadLabelBadge();
        }
    }

    private void updateFavoriteDrawable() {
        GalleryDetail gd = mGalleryDetail;
        if (gd == null) {
            return;
        }
        if (mHeart == null || mHeartOutline == null) {
            return;
        }

        if (gd.isFavorited || EhDB.containLocalFavorites(gd.gid)) {
            mHeart.setVisibility(View.VISIBLE);
            if (gd.favoriteName == null) {
                mHeart.setText(R.string.local_favorites);
            } else {
                mHeart.setText(gd.favoriteName);
            }
            mHeartOutline.setVisibility(View.GONE);
        } else {
            mHeart.setVisibility(View.GONE);
            mHeartOutline.setVisibility(View.VISIBLE);
        }
    }

    private void bindViewSecond() {
        GalleryDetail gd = mGalleryDetail;
        if (gd == null) {
            return;
        }
        if (mThumb == null || mTitle == null || mUploader == null || mCategory == null ||
                mLanguage == null || mPages == null || mSize == null || mPosted == null ||
                mFavoredTimes == null || mRatingText == null || mRating == null || mTorrent == null) {
            return;
        }
        Resources resources = getResources2();
        if (gd.newVersions != null && mHaveNewVersion != null && resources != null) {
            mHaveNewVersion.setVisibility(View.VISIBLE);
            mHaveNewVersion.setBackground(ResourcesCompat.getDrawable(resources, R.drawable.new_version_style, null));
        } else {
            if (mHaveNewVersion != null) {
                mHaveNewVersion.setVisibility(View.GONE);
            }
        }
        if (gd.newVersions != null && gd.newVersions.length > 0 && gd.newVersions[gd.newVersions.length - 1].versionUrl != null) {
            com.hippo.ehviewer.util.NewVersionStore.put(gd.gid, gd.newVersions[gd.newVersions.length - 1].versionUrl);
        } else {
            com.hippo.ehviewer.util.NewVersionStore.remove(gd.gid);
        }
        if (!TextUtils.isEmpty(gd.parent) && !"None".equalsIgnoreCase(gd.parent)) {
            boolean restoredFromMemory = (mTracedOldVersionsGid == gd.gid
                    && Objects.equals(mTracedOldVersionsParent, gd.parent)
                    && !mOldVersions.isEmpty());
            if (!restoredFromMemory) {
                CachedOldVersionsEntry cached = sOldVersionsCache.get(gd.gid);
                if (cached != null && Objects.equals(cached.parentUrl, gd.parent) && !cached.versions.isEmpty()) {
                    synchronized (mOldVersions) {
                        mOldVersions.clear();
                        mOldVersions.addAll(copyOldVersionList(cached.versions));
                    }
                    mTracedOldVersionsGid = gd.gid;
                    mTracedOldVersionsParent = gd.parent;
                    mOldVersionsFullyTraced = cached.fullyTraced;
                    restoredFromMemory = true;
                }
            }

            if (restoredFromMemory) {
                if (mHaveOldVersion != null && resources != null) {
                    mHaveOldVersion.setBackground(ResourcesCompat.getDrawable(resources, R.drawable.old_version_style, null));
                }
                updateOldVersionState();
                if (!mOldVersionsFullyTraced) {
                    OldVersion tail = null;
                    synchronized (mOldVersions) {
                        if (!mOldVersions.isEmpty()) {
                            tail = mOldVersions.get(mOldVersions.size() - 1);
                        }
                    }
                    if (tail != null) {
                        traceOlderVersionsAsync(gd.gid, gd.parent, tail);
                    }
                }
            } else {
                synchronized (mOldVersions) {
                    mOldVersions.clear();
                }
                GalleryDetailUrlParser.Result parseResult = GalleryDetailUrlParser.parse(gd.parent, false);
                if (parseResult != null && parseResult.gid > 0) {
                    OldVersion directParent = new OldVersion();
                    directParent.gid = parseResult.gid;
                    directParent.token = parseResult.token;
                    directParent.versionUrl = gd.parent;

                    Context context = mContext != null ? mContext : getEHContext();
                    if (context != null) {
                        GalleryDetail cachedParentDetail = EhApplication.getGalleryDetailCache(context).get(directParent.gid);
                        if (cachedParentDetail != null) {
                            directParent.galleryDetail = cachedParentDetail;
                            directParent.title = EhUtils.getSuitableTitle(cachedParentDetail);
                            directParent.posted = cachedParentDetail.posted;
                        } else {
                            GalleryParentStore.Entry storedParent = GalleryParentStore.get(directParent.gid);
                            if (storedParent != null) {
                                applyParentStoreEntry(directParent, storedParent);
                            }
                        }
                    }
                    DownloadManager dm = context != null ? EhApplication.getDownloadManager(context) : null;
                    int state = dm != null ? dm.getDownloadState(directParent.gid) : DownloadInfo.STATE_INVALID;
                    directParent.downloadState = state;
                    boolean isOldDownloaded = (state == DownloadInfo.STATE_FINISH);
                    directParent.isDownloaded = isOldDownloaded;
                    if (dm != null) {
                        DownloadInfo di = dm.getDownloadInfo(directParent.gid);
                        if (di != null) {
                            directParent.downloadInfo = di;
                            if (TextUtils.isEmpty(directParent.title)) {
                                directParent.title = EhUtils.getSuitableTitle(di);
                            }
                            if (TextUtils.isEmpty(directParent.posted)) {
                                directParent.posted = di.posted;
                            }
                            ensureDownloadInfoPages(context, di);
                        }
                    }
                    fillOldVersionStorageInfo(directParent);

                    synchronized (mOldVersions) {
                        mOldVersions.add(directParent);
                    }
                    mTracedOldVersionsGid = gd.gid;
                    mTracedOldVersionsParent = gd.parent;
                    mOldVersionsFullyTraced = false;

                    if (mHaveOldVersion != null && resources != null) {
                        mHaveOldVersion.setBackground(ResourcesCompat.getDrawable(resources, R.drawable.old_version_style, null));
                        updateOldVersionButtonUI();
                    }

                    traceOlderVersionsAsync(gd.gid, gd.parent, directParent);
                } else {
                    if (mHaveOldVersion != null) {
                        mHaveOldVersion.setVisibility(View.GONE);
                    }
                }
            }
        } else {
            synchronized (mOldVersions) {
                mOldVersions.clear();
            }
            mTracedOldVersionsGid = gd.gid;
            mTracedOldVersionsParent = gd.parent;
            mOldVersionsFullyTraced = true;
            sOldVersionsCache.remove(gd.gid);
            if (mHaveOldVersion != null) {
                mHaveOldVersion.setVisibility(View.GONE);
            }
        }
        boolean shouldReloadThumb = (mGalleryInfo == null)
                || useNetWorkLoadThumb
                || (!isEmpty(gd.thumb) && !Objects.equals(mGalleryInfo.thumb, gd.thumb));
        useNetWorkLoadThumb = false;
        loadDetailCoverThumb(gd.gid, gd.thumb, shouldReloadThumb);

        mTitle.setText(EhUtils.getSuitableTitle(gd));
        mUploader.setText(gd.uploader);
        mCategory.setText(EhUtils.getCategory(gd.category));
        mCategory.setTextColor(EhUtils.getCategoryColor(gd.category));
        updateDownloadText();
        updateDownloadLabelBadge();

        mLanguage.setText(gd.language);
        GalleryInfo galleryInfo = getGalleryInfo();
        bindReadProgress(galleryInfo);

//        mPages.setText(startPage + "/" + resources.getQuantityString(
//                R.plurals.page_count, gd.pages, gd.pages));
//        mPages.setText(resources.getQuantityString(
//                R.plurals.page_count, gd.pages, gd.pages));
        mSize.setText(gd.size);
        mPosted.setText(gd.posted);

        mRatingText.setText(getAllRatingText(gd.rating, gd.ratingCount));
        mRating.setRating(gd.rating);

        if (resources != null) {
            mFavoredTimes.setText(resources.getString(R.string.favored_times, gd.favoriteCount));
            mTorrent.setText(resources.getString(R.string.torrent_count, gd.torrentCount));
        }

        updateFavoriteDrawable();
        bindArchiverProgress(gd);
        bindTags(gd.tags);
        bindComments(gd.comments != null ? gd.comments.comments : null);
        bindPreviews(gd);
    }

    private void loadDetailCoverThumb(long gid, @Nullable String thumbUrl, boolean forceReload) {
        if (mThumb == null) {
            return;
        }
        Context context = getEHContext();
        DownloadInfo dlInfo = mDownloadInfo;
        if (dlInfo == null && context != null) {
            dlInfo = EhApplication.getDownloadManager(context).getDownloadInfo(gid);
        }
        DataContainer container = (dlInfo != null && dlInfo.archiveUri == null && context != null)
                ? new ThumbDataContainer(context, dlInfo, null)
                : null;
        if (forceReload || mThumb.mFailed || (mThumb.getDrawable() == null && mThumb.getTaskId() == Unikery.INVALID_ID)) {
            mThumb.load(EhCacheKeyFactory.getThumbKey(gid), thumbUrl, container, true, false);
        }
    }

    public void bindArchiverProgress(GalleryDetail gd) {
        if (mArchiverDownloadProgress != null) {
            mArchiverDownloadProgress.initThread(gd);
        }
    }

    private void bindReadProgress(GalleryInfo info) {
        if (info == null) {
            return;
        }
        if (mContext == null) {
            mContext = getEHContext();
            if (mContext == null) {
                return;
            }
        }
        final Context context = mContext;
        if (executorService == null) {
            executorService = EhApplication.getExecutorService(context);
        }

        executorService.submit(() -> {
            int startPage = SpiderQueen.findStartPage(context, info);
            int pages = info.pages;
            if (pages <= 0 && mGalleryDetail != null) {
                pages = mGalleryDetail.pages;
            }
            if (pages <= 0 && mGalleryDetail != null) {
                pages = mGalleryDetail.SpiderInfoPages;
            }
            if (pages <= 0 && mGalleryInfo != null) {
                pages = mGalleryInfo.pages;
            }
            String text;
            if (startPage > 0) {
                text = startPage + 1 + "/" + pages + "P";
            } else {
                text = "0/" + pages + "P";
            }
            handler.post(() -> {
                if (mPages == null) {
                    return;
                }
                mPages.setText(text);
            });
        });
    }

    @SuppressWarnings("deprecation")
    private void bindTags(GalleryTagGroup[] tagGroups) {
        Context context = getEHContext();
        LayoutInflater inflater = getLayoutInflater2();
        Resources resources = getResources2();
        if (null == context || null == resources || null == mTags || null == mNoTags) {
            return;
        }

        mTags.removeViews(1, mTags.getChildCount() - 1);
        if (tagGroups == null || tagGroups.length == 0) {
            mNoTags.setVisibility(View.VISIBLE);
            return;
        } else {
            mNoTags.setVisibility(View.GONE);
        }

        mLastShowTagTranslations = Settings.getShowTagTranslations();
        ehTags = mLastShowTagTranslations ? EhTagDatabase.getInstance(context) : null;

        int colorTag = AttrResources.getAttrColor(context, R.attr.tagBackgroundColor);
        int colorName = AttrResources.getAttrColor(context, R.attr.tagGroupBackgroundColor);
        for (GalleryTagGroup tg : tagGroups) {
            LinearLayout ll = (LinearLayout) inflater.inflate(R.layout.gallery_tag_group, mTags, false);
            ll.setOrientation(LinearLayout.HORIZONTAL);
            mTags.addView(ll);

            String readableTagName = null;
            if (ehTags != null) {
                readableTagName = ehTags.getTranslation("n:" + tg.groupName);
            }

            TextView tgName = (TextView) inflater.inflate(R.layout.item_gallery_tag, ll, false);
            ll.addView(tgName);
            tgName.setText(readableTagName != null ? readableTagName : tg.groupName);
            tgName.setBackgroundDrawable(new RoundSideRectDrawable(colorName));

            String prefix = EhTagDatabase.namespaceToPrefix(tg.groupName);
            if (prefix == null) {
                prefix = "";
            }

            AutoWrapLayout awl = new AutoWrapLayout(context);
            ll.addView(awl, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            for (int j = 0, z = tg.size(); j < z; j++) {
                TextView tag = (TextView) inflater.inflate(R.layout.item_gallery_tag, awl, false);
                awl.addView(tag);
                String tagStr = tg.getTagAt(j);

                String readableTag = null;
                if (ehTags != null) {
                    readableTag = ehTags.getTranslation(prefix + tagStr);
                }

                tag.setText(readableTag != null ? readableTag : tagStr);
                tag.setBackgroundDrawable(new RoundSideRectDrawable(colorTag));
                tag.setTag(R.id.tag, tg.groupName + ":" + tagStr);
                tag.setOnClickListener(this);
                tag.setOnLongClickListener(this);
            }
        }
    }

    private void bindComments(GalleryComment[] comments) {
        Context context = getEHContext();
        LayoutInflater inflater = getLayoutInflater2();
        if (null == context || null == mComments || null == mCommentsText) {
            return;
        }

        mComments.removeViews(0, mComments.getChildCount() - 1);

        final int maxShowCount = 2;
        if (comments == null || comments.length == 0) {
            mCommentsText.setText(R.string.no_comments);
            return;
        } else if (comments.length <= maxShowCount) {
            mCommentsText.setText(R.string.no_more_comments);
        } else {
            mCommentsText.setText(R.string.more_comment);
        }

        int length = Math.min(maxShowCount, comments.length);
        for (int i = 0; i < length; i++) {
            GalleryComment comment = comments[i];
            View v = inflater.inflate(R.layout.item_gallery_comment, mComments, false);
            mComments.addView(v, i);
            TextView user = v.findViewById(R.id.user);
            user.setText(comment.user);
            TextView time = v.findViewById(R.id.time);
            time.setText(ReadableTime.getTimeAgo(comment.time));
            ObservedTextView c = v.findViewById(R.id.comment);
            c.setMaxLines(5);
            c.setText(Html.fromHtml(comment.comment,
                    new URLImageGetter(c, EhApplication.getConaco(context)), null));
        }
    }

    @SuppressLint("SetTextI18n")
    private void bindPreviews(GalleryDetail gd) {
        LayoutInflater inflater = getLayoutInflater2();
        Resources resources = getResources2();
        if (null == resources || null == mGridLayout || null == mPreviewText) {
            return;
        }

        mGridLayout.removeAllViews();
        PreviewSet previewSet = gd.previewSet;


        int columnWidth = resources.getDimensionPixelOffset(Settings.getThumbSizeResId());
        mGridLayout.setColumnSize(columnWidth);
        mGridLayout.setStrategy(SimpleGridAutoSpanLayout.STRATEGY_SUITABLE_SIZE);

        final long gid = gd.gid;

        if (gd.previewPages <= 0 || previewSet == null || previewSet.size() == 0) {
            mPreviewText.setText(R.string.no_previews);
            return;
        } else if (gd.previewPages == 1) {
            mPreviewText.setText(R.string.no_more_previews);
        } else {
            mPreviewText.setText(R.string.more_previews);
        }

        // 限制初始显示的预览数量，避免创建过多视图导致滚动卡顿
        final int totalSize = previewSet.size();

        // 只创建限制数量的视图，大幅减少视图数量以提升滚动性能
        for (int i = 0; i < totalSize; i++) {
            View view = inflater.inflate(R.layout.item_gallery_preview, mGridLayout, false);
            LoadImageView image = view.findViewById(R.id.image);
            image.setTag(R.id.index, i);
            image.setOnClickListener(this);
            TextView text = view.findViewById(R.id.text);
            text.setText(Integer.toString(previewSet.getPosition(i) + 1));
            mGridLayout.addView(view);
        }

        // 分批加载图片：优先加载前12个（约前2行，通常可见），延迟加载后面的
        // 这样可以减少初始加载压力，提升滚动性能
        final int immediateLoadCount = 12; // 立即加载的数量

        for (int i = 0; i < totalSize; i++) {
            View view = mGridLayout.getChildAt(i);
            if (view == null) {
                continue;
            }

            LoadImageView image = view.findViewById(R.id.image);
            if (image == null) {
                continue;
            }

            final int index = i;

            if (i < immediateLoadCount) {
                // 前12个：立即加载（通常可见区域）
                image.post(() -> {
                    if (image.getParent() != null && mGridLayout != null) {
                        previewSet.load(image, gid, index);
                    }
                });
            } else {
                // 后面的：延迟加载，根据索引调整延迟时间
                int delay = (i - immediateLoadCount) * 50; // 每个延迟50ms
                delay = Math.min(delay, 500); // 最大延迟500ms
                handler.postDelayed(() -> {
                    if (image.getParent() != null && mGridLayout != null) {
                        previewSet.load(image, gid, index);
                    }
                }, delay);
            }
        }
    }


    private static String getRatingText(float rating, Resources resources) {
        int resId;
        switch (Math.round(rating * 2)) {
            case 0:
                resId = R.string.rating0;
                break;
            case 1:
                resId = R.string.rating1;
                break;
            case 2:
                resId = R.string.rating2;
                break;
            case 3:
                resId = R.string.rating3;
                break;
            case 4:
                resId = R.string.rating4;
                break;
            case 5:
                resId = R.string.rating5;
                break;
            case 6:
                resId = R.string.rating6;
                break;
            case 7:
                resId = R.string.rating7;
                break;
            case 8:
                resId = R.string.rating8;
                break;
            case 9:
                resId = R.string.rating9;
                break;
            case 10:
                resId = R.string.rating10;
                break;
            default:
                resId = R.string.rating_none;
                break;
        }

        return resources.getString(resId);
    }

    private String getAllRatingText(float rating, int ratingCount) {
        Resources resources = getResources2();
        assert resources != null;
        AssertUtils.assertNotNull(resources);
        return resources.getString(R.string.rating_text, getRatingText(rating, resources), rating, ratingCount);
    }

    private void setTransitionName() {
        long gid = getGid();

        if (gid != -1 && mThumb != null &&
                mTitle != null && mUploader != null && mCategory != null) {
            ViewCompat.setTransitionName(mThumb, TransitionNameFactory.getThumbTransitionName(gid));
            ViewCompat.setTransitionName(mTitle, TransitionNameFactory.getTitleTransitionName(gid));
            ViewCompat.setTransitionName(mUploader, TransitionNameFactory.getUploaderTransitionName(gid));
            ViewCompat.setTransitionName(mCategory, TransitionNameFactory.getCategoryTransitionName(gid));
        }
    }

    @SuppressLint("NonConstantResourceId")
    private void ensurePopMenu() {
        if (mPopupMenu != null || mOtherActions == null) {
            return;
        }

        Context context = getEHContext();
        AssertUtils.assertNotNull(context);
        PopupMenu popup = new PopupMenu(context, mOtherActions, Gravity.TOP);
        mPopupMenu = popup;
        popup.getMenuInflater().inflate(R.menu.scene_gallery_detail, popup.getMenu());
        popup.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case R.id.action_open_in_other_app:
                    String url = getGalleryDetailUrl();
                    Activity activity = getActivity2();
                    if (null != url && null != activity) {
                        UrlOpener.openUrl(activity, url, false);
                    }
                    break;
                case R.id.action_refresh:
                    if (mState != STATE_REFRESH && mState != STATE_REFRESH_HEADER) {
                        long refreshGid = getGid();
                        if (refreshGid > 0) {
                            sOldVersionsCache.remove(refreshGid);
                            List<Long> gidsToInvalidate = new ArrayList<>();
                            gidsToInvalidate.add(refreshGid);
                            synchronized (mOldVersions) {
                                for (OldVersion ov : mOldVersions) {
                                    if (ov.gid > 0) {
                                        gidsToInvalidate.add(ov.gid);
                                    }
                                }
                            }
                            GalleryParentStore.removeAll(gidsToInvalidate);
                        }
                        mTracedOldVersionsGid = -1L;
                        mTracedOldVersionsParent = null;
                        mOldVersionsFullyTraced = false;
                        mTracingOldVersionsGid = -1L;
                        mTracingOldVersionsParent = null;
                        mOldVersionsTraceGeneration++;
                        adjustViewVisibility(STATE_REFRESH, true);
                        request();
                    }
                    break;
                case R.id.action_goto_download:
                    gotoDownloadList();
                    break;
                case R.id.action_open_directory:
                    onOpenDirectory();
                    break;
                case R.id.action_move_to_position:
                    onMoveToPosition();
                    break;
                case R.id.action_smb_migration:
                    onSmbMigration();
                    break;
            }
            return true;
        });
    }

    @Nullable
    private static String getArtist(GalleryTagGroup[] tagGroups) {
        if (null == tagGroups) {
            return null;
        }
        for (GalleryTagGroup tagGroup : tagGroups) {
            if ("artist".equals(tagGroup.groupName) && tagGroup.size() > 0) {
                return tagGroup.getTagAt(0);
            }
        }
        return null;
    }

    private void showSimilarGalleryList() {
        GalleryDetail gd = mGalleryDetail;
        if (null == gd) {
            return;
        }
        String keyword = EhUtils.extractTitle(gd.title);
        if (null != keyword) {
            ListUrlBuilder lub = new ListUrlBuilder();
            lub.setMode(ListUrlBuilder.MODE_NORMAL);
            lub.setKeyword("\"" + keyword + "\"");
            GalleryListScene.startScene(this, lub);
            return;
        }
        String artist = getArtist(gd.tags);
        if (null != artist) {
            ListUrlBuilder lub = new ListUrlBuilder();
            lub.setMode(ListUrlBuilder.MODE_TAG);
            lub.setKeyword("artist:" + artist);
            GalleryListScene.startScene(this, lub);
            return;
        }
        if (null != gd.uploader) {
            ListUrlBuilder lub = new ListUrlBuilder();
            lub.setMode(ListUrlBuilder.MODE_UPLOADER);
            lub.setKeyword(gd.uploader);
            GalleryListScene.startScene(this, lub);
        }
    }

    private void showCoverGalleryList() {
        Context context = getEHContext();
        if (null == context) {
            return;
        }
        long gid = getGid();
        if (-1L == gid) {
            return;
        }
        File temp = AppConfig.createTempFile();
        if (null == temp) {
            return;
        }
        BeerBelly thumbBeerBelly = EhApplication.getThumbConaco(context).getBeerBelly();
        BeerBelly legacyBeerBelly = EhApplication.getConaco(context).getBeerBelly();

        OutputStream os = null;
        try {
            os = new FileOutputStream(temp);
            boolean pulled = thumbBeerBelly.pullFromDiskCache(EhCacheKeyFactory.getThumbKey(gid), os)
                    || legacyBeerBelly.pullFromDiskCache(EhCacheKeyFactory.getLegacyThumbKey(gid), os);
            if (!pulled && mDownloadInfo != null) {
                UniFile dir = SpiderDen.getExistingGalleryDownloadDir(mDownloadInfo);
                UniFile localThumb = dir != null ? DownloadGalleryMetaHelper.findThumbFile(dir) : null;
                if (DownloadGalleryMetaHelper.isValidThumbFile(localThumb)) {
                    try (java.io.InputStream is = localThumb.openInputStream()) {
                        IOUtils.copy(is, os);
                        os.flush();
                        pulled = true;
                    } catch (Exception ignore) {
                    }
                }
            }
            if (pulled) {
                ListUrlBuilder lub = new ListUrlBuilder();
                lub.setMode(ListUrlBuilder.MODE_IMAGE_SEARCH);
                lub.setImagePath(temp.getPath());
                lub.setUseSimilarityScan(true);
                lub.setShowExpunged(true);
                GalleryListScene.startScene(this, lub);
            }
        } catch (FileNotFoundException e) {
            // Ignore
        } finally {
            IOUtils.closeQuietly(os);
        }
    }

    @Override
    public void onClick(View v) {
        mContext = getEHContext();
        activity = getActivity2();
        if (null == mContext || null == activity) {
            return;
        }

        if (mTip == v) {
            if (request()) {
                adjustViewVisibility(STATE_REFRESH, true);
            }
        } else if (mThumb == v) {
            showCoverImageDialog();
        } else if (mOtherActions == v) {
            ensurePopMenu();
            if (mPopupMenu != null) {
                mPopupMenu.show();
            }
        } else if (mUploader == v) {
            String uploader = getUploader();
            if (TextUtils.isEmpty(uploader)) {
                return;
            }
            ListUrlBuilder lub = new ListUrlBuilder();
            lub.setMode(ListUrlBuilder.MODE_UPLOADER);
            lub.setKeyword(uploader);
            GalleryListScene.startScene(this, lub);
        } else if (mCategory == v) {
            int category = getCategory();
            if (category == -1) {
                return;
            }
            ListUrlBuilder lub = new ListUrlBuilder();
            lub.setCategory(category);
            GalleryListScene.startScene(this, lub);
        } else if (mDownloadLabel == v) {
            Context context = getEHContext();
            DownloadInfo downloadInfo = getDownloadInfo();
            if (context != null && downloadInfo != null) {
                DownloadBatchActions.showChangeLabelDialog(context, downloadInfo, this::updateDownloadLabelBadge);
            }
        } else if (mDownload == v) {
            onDownload();
        } else if (mHaveOldVersion == v) {
            if (mGalleryDetail == null || mOldVersions.isEmpty()) {
                return;
            }
            List<OldVersion> versionsCopy;
            synchronized (mOldVersions) {
                versionsCopy = new ArrayList<>(mOldVersions);
            }
            myUpdateDialog.showOldVersionDialog(mGalleryDetail, versionsCopy);
        } else if (mHaveNewVersion == v) {
            if (mGalleryDetail == null) {
                return;
            }
            boolean isDownloaded = mDownloadState != DownloadInfo.STATE_INVALID;
            myUpdateDialog.showEntryDialog(mGalleryDetail, isDownloaded);
        } else if (mRead == v) {
            GalleryInfo galleryInfo = null;
            if (mGalleryInfo != null) {
                galleryInfo = mGalleryInfo;
            } else if (mGalleryDetail != null) {
                galleryInfo = mGalleryDetail;
            }
            if (galleryInfo != null) {
                Intent intent = new Intent(activity, GalleryActivity.class);
                intent.setAction(GalleryActivity.ACTION_EH);
                intent.putExtra(GalleryActivity.KEY_GALLERY_INFO, galleryInfo);
                startActivity(intent);
            }
        } else if (mInfo == v) {
            Bundle args = new Bundle();
            args.putParcelable(GalleryInfoScene.KEY_GALLERY_DETAIL, mGalleryDetail);
            startScene(new Announcer(GalleryInfoScene.class).setArgs(args));
        } else if (mHeartGroup == v) {
            if (mGalleryDetail != null && !mModifingFavorites) {
                boolean remove = false;
                if (EhDB.containLocalFavorites(mGalleryDetail.gid) || mGalleryDetail.isFavorited) {
                    mModifingFavorites = true;
                    CommonOperations.removeFromFavorites(activity, mGalleryDetail,
                            new ModifyFavoritesListener(mContext,
                                    activity.getStageId(), getTag(), true));
                    remove = true;
                }
                if (!remove) {
                    mModifingFavorites = true;
                    CommonOperations.addToFavorites(activity, mGalleryDetail,
                            new ModifyFavoritesListener(mContext,
                                    activity.getStageId(), getTag(), false), false);
                }
                // Update UI
                updateFavoriteDrawable();
            }
        } else if (mShare == v) {
            String url = getGalleryDetailUrl();
            if (url != null) {
                AppHelper.share(activity, url);
            }
        } else if (mTorrent == v) {
            showTorrentListDialog();
        } else if (mHaH == v) {
            if (mGalleryDetail == null) {
                return;
            }
            if (mGalleryDetail.apiUid < 0) {
                showTip(R.string.sign_in_first, LENGTH_LONG);
                return;
            }
            ArchiveListDialogHelper helper = new ArchiveListDialogHelper();
            Dialog dialog = new AlertDialog.Builder(mContext)
                    .setTitle(R.string.dialog_archive_title)
                    .setView(R.layout.dialog_archive_list)
                    .setOnDismissListener(helper)
                    .show();
            helper.setDialog(dialog, mGalleryDetail.archiveUrl);
        } else if (mArchiver == v) {
            if (mGalleryDetail == null) {
                return;
            }
            if (mGalleryDetail.apiUid < 0) {
                showTip(R.string.sign_in_first, LENGTH_LONG);
                return;
            }

            ArchiverDownloadDialog archiverDownloadDialog = new ArchiverDownloadDialog(mGalleryDetail, this);
            archiverDownloadDialog.showDialog();

        } else if (mRate == v) {
            if (mGalleryDetail == null) {
                return;
            }
            if (mGalleryDetail.apiUid < 0) {
                showTip(R.string.sign_in_first, LENGTH_LONG);
                return;
            }
            RateDialogHelper helper = new RateDialogHelper();
            Dialog dialog = new AlertDialog.Builder(mContext)
                    .setTitle(R.string.rate)
                    .setView(R.layout.dialog_rate)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok, helper)
                    .show();
            helper.setDialog(dialog, mGalleryDetail.rating);
        } else if (mSimilar == v) {
            showSimilarGalleryList();
        } else if (mSearchCover == v) {
            showCoverGalleryList();
        } else if (mComments == v) {
            if (mGalleryDetail == null) {
                return;
            }
            Bundle args = new Bundle();
            args.putLong(GalleryCommentsScene.KEY_API_UID, mGalleryDetail.apiUid);
            args.putString(GalleryCommentsScene.KEY_API_KEY, mGalleryDetail.apiKey);
            args.putLong(GalleryCommentsScene.KEY_GID, mGalleryDetail.gid);
            args.putString(GalleryCommentsScene.KEY_TOKEN, mGalleryDetail.token);
            args.putParcelable(GalleryCommentsScene.KEY_COMMENT_LIST, mGalleryDetail.comments);
            startScene(new Announcer(GalleryCommentsScene.class)
                    .setArgs(args)
                    .setRequestCode(this, REQUEST_CODE_COMMENT_GALLERY));
        } else if (mPreviews == v) {
            if (null != mGalleryDetail) {
                Bundle args = new Bundle();
                args.putParcelable(GalleryPreviewsScene.KEY_GALLERY_INFO, mGalleryDetail);
                startScene(new Announcer(GalleryPreviewsScene.class).setArgs(args));
            }
        } else if (mTitle == v) {
            if (mGalleryDetail != null && mGalleryDetail.title != null) {
                ClipboardUtil.copyText(mGalleryDetail.title);
                Toast.makeText(getContext(), R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show();
            }
        } else {
            Object o = v.getTag(R.id.tag);
            if (o instanceof String tag) {
                ListUrlBuilder lub = new ListUrlBuilder();
                lub.setMode(ListUrlBuilder.MODE_TAG);
                lub.setKeyword(tag);
                GalleryListScene.startScene(this, lub);
                return;
            }

            GalleryInfo galleryInfo = getGalleryInfo();
            o = v.getTag(R.id.index);
            if (null != galleryInfo && o instanceof Integer) {
                int index = (Integer) o;
                Intent intent = new Intent(mContext, GalleryActivity.class);
                intent.setAction(GalleryActivity.ACTION_EH);
                intent.putExtra(GalleryActivity.KEY_GALLERY_INFO, galleryInfo);
                intent.putExtra(GalleryActivity.KEY_PAGE, index);
                startActivity(intent);
            }
        }
    }

    @SuppressLint("InflateParams")
    private void showCoverImageDialog() {
        Context context = getEHContext();
        GalleryInfo galleryInfo = getGalleryInfo();
        if (context == null || galleryInfo == null || TextUtils.isEmpty(galleryInfo.thumb)) {
            return;
        }

        LayoutInflater inflater = getLayoutInflater2();
        if (inflater == null) {
            return;
        }

        View content = inflater.inflate(R.layout.dialog_gallery_cover, null);
        LoadImageView cover = content.findViewById(R.id.cover);
        cover.load(EhCacheKeyFactory.getThumbKey(galleryInfo.gid), galleryInfo.thumb);

        Dialog dialog = new Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.setContentView(content);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);

        View.OnClickListener dismissListener = v -> dialog.dismiss();
        content.setOnClickListener(dismissListener);
        cover.setOnClickListener(dismissListener);

        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            window.setBackgroundDrawableResource(android.R.color.black);
            window.setWindowAnimations(R.style.CoverImageDialogAnimation);
        }

        dialog.show();
    }

    private void showTorrentListDialog() {
        if (mGalleryDetail == null || mContext == null || torrentDownloadController == null) {
            return;
        }
        torrentDownloadController.showTorrentList(mContext, mGalleryDetail.torrentUrl, EhApplication.getOkHttpClient(mContext));
    }

    private void showFilterUploaderDialog() {
        Context context = getEHContext();
        String uploader = getUploader();
        if (context == null || uploader == null) {
            return;
        }

        new AlertDialog.Builder(context)
                .setMessage(getString(R.string.filter_the_uploader, uploader))
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (which != DialogInterface.BUTTON_POSITIVE) {
                        return;
                    }

                    Filter filter = new Filter();
                    filter.mode = EhFilter.MODE_UPLOADER;
                    filter.text = uploader;
                    EhFilter.getInstance().addFilter(filter);

                    showTip(R.string.filter_added, LENGTH_SHORT);
                }).show();
    }

    private void showFilterTagDialog(String tag) {
        Context context = getEHContext();
        if (context == null) {
            return;
        }

        new AlertDialog.Builder(context)
                .setMessage(getString(R.string.filter_the_tag, tag))
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (which != DialogInterface.BUTTON_POSITIVE) {
                        return;
                    }

                    Filter filter = new Filter();
                    filter.mode = EhFilter.MODE_TAG;
                    filter.text = tag;
                    EhFilter.getInstance().addFilter(filter);

                    showTip(R.string.filter_added, LENGTH_SHORT);
                }).show();
    }

    private void showTagDialog(final String tag) {
        if (tagDialog == null) {
            tagDialog = new GalleryListSceneDialog(this);
        }
        ehTags = Settings.getShowTagTranslations() ? EhTagDatabase.getInstance(mContext) : null;
        tagDialog.setTagName(tag);
        tagDialog.showTagLongPressDialog(ehTags);
    }

    @Override
    public void setTagList(UserTagList result) {
        super.setTagList(result);
    }

    @Override
    public boolean onLongClick(View v) {
        mContext = getEHContext();
        activity = getActivity2();
        if (null == activity) {
            return false;
        }

        if (mUploader == v) {
            showFilterUploaderDialog();
        } else if (mDownload == v) {
//            GalleryInfo galleryInfo = getGalleryInfo();
//            if (galleryInfo != null) {
//                CommonOperations.startDownload(activity, galleryInfo, true);
//            }
            onDownload();
            return true;
        } else if (v == mHeartGroup) {
            if (mGalleryDetail != null && !mModifingFavorites) {
                if (!(EhDB.containLocalFavorites(mGalleryDetail.gid) || mGalleryDetail.isFavorited)) {
                    mModifingFavorites = true;
                    CommonOperations.addToFavorites(activity, mGalleryDetail,
                            new ModifyFavoritesListener(mContext,
                                    activity.getStageId(), getTag(), false), true);
                }
                // Update UI
                updateFavoriteDrawable();
            }
        } else {
            String tag = (String) v.getTag(R.id.tag);
            if (null != tag) {
                showTagDialog(tag);
                return true;
            }
        }

        return false;
    }

    private void onDownload() {
        GalleryInfo galleryInfo = getGalleryInfo();
        if (galleryInfo != null) {
            if (EhApplication.getDownloadManager(mContext).getDownloadState(galleryInfo.gid) == DownloadInfo.STATE_INVALID) {
                CommonOperations.startDownload(activity, galleryInfo, false);
            } else {
                new AlertDialog.Builder(mContext)
                        .setTitle(R.string.download_remove_dialog_title)
                        .setMessage(getString(R.string.download_remove_dialog_message, galleryInfo.title))
                        .setPositiveButton(android.R.string.ok, (dialog1, which1) -> EhApplication.getDownloadManager(mContext).deleteDownload(galleryInfo.gid))
                        .show();
            }
        }
    }

    private void gotoDownloadList() {
        GalleryInfo galleryInfo = getGalleryInfo();
        if (galleryInfo != null && mDownloadState != DownloadInfo.STATE_INVALID) {
            Bundle args = new Bundle();
            args.putLong(DownloadsScene.KEY_GID, galleryInfo.gid);
            startScene(new Announcer(DownloadsScene.class).setArgs(args));
            // 延迟再次跳转，确保页面加载后滚动到目标
            new Handler().postDelayed(() -> {
                Bundle args2 = new Bundle();
                args2.putLong(DownloadsScene.KEY_GID, galleryInfo.gid);
                startScene(new Announcer(DownloadsScene.class).setArgs(args2));
            }, 500); // 500ms 可根据实际情况调整
        } else {
            showTip(R.string.not_in_download_list, LENGTH_SHORT);
        }
    }

    @Nullable
    private DownloadInfo getDownloadInfo() {
        if (mDownloadInfo != null) {
            return mDownloadInfo;
        }
        Context context = getEHContext();
        long gid = getGid();
        if (context != null && gid != -1L) {
            mDownloadInfo = EhApplication.getDownloadManager(context).getDownloadInfo(gid);
            return mDownloadInfo;
        }
        return null;
    }

    private void updateDownloadLabelBadge() {
        if (mDownloadLabel == null) {
            return;
        }
        Context context = getEHContext();
        if (context == null) {
            mDownloadLabel.setVisibility(View.GONE);
            return;
        }
        long gid = getGid();
        if (gid == -1L) {
            mDownloadLabel.setVisibility(View.GONE);
            return;
        }
        DownloadManager dm = EhApplication.getDownloadManager(context);
        DownloadInfo info = dm.getDownloadInfo(gid);
        if (info == null) {
            info = mDownloadInfo;
        }
        int state = dm.getDownloadState(gid);
        if (info != null && state != DownloadInfo.STATE_INVALID) {
            mDownloadInfo = info;
            String label = info.getLabel();
            if (TextUtils.isEmpty(label)) {
                label = context.getString(R.string.default_download_label_name);
            }
            mDownloadLabel.setText("🏷 " + label);
            mDownloadLabel.setVisibility(View.VISIBLE);
        } else {
            mDownloadLabel.setVisibility(View.GONE);
        }
    }

    private void onMoveToPosition() {
        Context context = getEHContext();
        DownloadInfo downloadInfo = getDownloadInfo();
        if (context == null || downloadInfo == null || mDownloadState == DownloadInfo.STATE_INVALID) {
            showTip(R.string.not_in_download_list, LENGTH_SHORT);
            return;
        }
        DownloadBatchActions.showMoveToPositionDialog(context, downloadInfo, () -> {
            updateDownloadState();
            updateDownloadLabelBadge();
        });
    }

    private void onOpenDirectory() {
        Context context = getEHContext();
        GalleryInfo info = getDownloadInfo();
        if (info == null) {
            info = getGalleryInfo();
        }
        if (context == null || info == null) {
            return;
        }
        DirectoryOpener.openGalleryDirectory(context, info);
    }

    private void onSmbMigration() {
        Context context = getEHContext();
        DownloadInfo downloadInfo = getDownloadInfo();
        if (context == null || downloadInfo == null || mDownloadState == DownloadInfo.STATE_INVALID) {
            showTip(R.string.not_in_download_list, LENGTH_SHORT);
            return;
        }
        DownloadBatchActions.showSmbMigrationDialog(context, downloadInfo, () -> {
            updateDownloadState();
            updateDownloadText();
            updateDownloadLabelBadge();
        });
    }

    public void startUpdateDownload(String updateUrl) {
        if (mGalleryDetail == null || mGalleryDetail.newVersions == null) {
            return;
        }
        adjustViewVisibility(STATE_REFRESH, false);
        request(updateUrl, GetGalleryDetailListener.RESULT_UPDATE);
    }

    /**
     * 执行漫画更新
     */
    private void executeGalleryUpdate(GalleryUpdateDialog.UpdateRequest request) {
        Context context = getEHContext();
        if (context == null || mGalleryDetail == null) {
            return;
        }
        DownloadInfo oldInfo = request.targetOldInfo != null ? request.targetOldInfo : mDownloadInfo;
        if (oldInfo == null) {
            showTip(R.string.gallery_update_not_downloaded, LENGTH_SHORT);
            return;
        }
        ensureDownloadInfoPages(context, oldInfo);
        if (oldInfo.pages <= 0 && mGalleryDetail != null && mGalleryDetail.gid == oldInfo.gid && mGalleryDetail.pages > 0) {
            oldInfo.pages = mGalleryDetail.pages;
        }

        DownloadManager dm = EhApplication.getDownloadManager(context);
        com.hippo.ehviewer.download.GalleryUpdater updater = new com.hippo.ehviewer.download.GalleryUpdater(context, dm);

        float density = context.getResources().getDisplayMetrics().density;
        int pad = (int) (20 * density);
        LinearLayout progressLayout = new LinearLayout(context);
        progressLayout.setOrientation(LinearLayout.HORIZONTAL);
        progressLayout.setGravity(android.view.Gravity.CENTER_VERTICAL);
        progressLayout.setPadding(pad, pad, pad, pad);

        ProgressBar progressBar = new ProgressBar(context);
        progressLayout.addView(progressBar);

        TextView progressText = new TextView(context);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        tvLp.setMarginStart((int) (16 * density));
        progressText.setLayoutParams(tvLp);
        progressText.setText(R.string.gallery_update_in_progress);
        progressLayout.addView(progressText);

        AlertDialog progressDialog = new AlertDialog.Builder(context)
                .setTitle(R.string.gallery_update_progress_title)
                .setView(progressLayout)
                .setCancelable(false)
                .setNegativeButton(R.string.cancel, (d, w) -> {
                    updater.cancel();
                    d.dismiss();
                })
                .create();

        updater.executeUpdate(oldInfo, request, new com.hippo.ehviewer.download.GalleryUpdater.UpdateCallback() {
            @Override
            public void onUpdateStart() {
                if (getEHContext() != null) {
                    progressDialog.show();
                }
            }

            @Override
            public void onUpdateProgress(String message) {
                if (progressDialog.isShowing() && message != null) {
                    progressText.setText(message);
                }
            }

            @Override
            public void onUpdateQueued() {
                if (progressDialog.isShowing()) {
                    progressDialog.dismiss();
                }
                showTip(R.string.gallery_update_queued, LENGTH_SHORT);
                updateDownloadState();
                bindViewSecond();
                // DownloadService 异步处理 ACTION_DELETE 与 ACTION_START，延迟再次刷新以确保状态同步
                View root = getView();
                if (root != null) {
                    root.postDelayed(() -> {
                        if (getEHContext() != null) {
                            updateDownloadState();
                            bindViewSecond();
                        }
                    }, 350);
                }
            }

            @Override
            public void onUpdateFailed(String error) {
                if (progressDialog.isShowing()) {
                    progressDialog.dismiss();
                }
                if ("Cancelled".equals(error)) {
                    return;
                }
                Context ctx = getEHContext();
                if (ctx != null && error != null && !error.isEmpty()) {
                    new AlertDialog.Builder(ctx)
                            .setTitle(R.string.gallery_update_failed)
                            .setMessage(ctx.getString(R.string.gallery_update_failed_detail, error))
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                } else {
                    showTip(R.string.gallery_update_failed, LENGTH_LONG);
                }
            }
        });
    }

    public void startDownloadAsNew(String updateUrl) {
        if (mGalleryDetail == null || mGalleryDetail.newVersions == null) {
            return;
        }
        adjustViewVisibility(STATE_REFRESH, false);
        request(updateUrl, GetGalleryDetailListener.RESULT_DETAIL);
    }

    @Override
    public void onBackPressed() {
        if (mViewTransition != null && mThumb != null &&
                mViewTransition.getShownViewIndex() == 0 && mThumb.isShown()) {
            int[] location = new int[2];
            mThumb.getLocationInWindow(location);
            // Only show transaction when thumb can be seen
            if (location[1] + mThumb.getHeight() > 0) {
                setTransitionName();
                finish(new ExitTransaction(mThumb));
                return;
            }
        }
        finish();
    }

    @Override
    protected void onSceneResult(int requestCode, int resultCode, Bundle data) {
        if (requestCode == REQUEST_CODE_COMMENT_GALLERY) {
            if (resultCode != RESULT_OK || data == null) {
                return;
            }
            GalleryCommentList comments = data.getParcelable(GalleryCommentsScene.KEY_COMMENT_LIST);
            if (mGalleryDetail == null || comments == null) {
                return;
            }
            mGalleryDetail.comments = comments;
            bindComments(comments.comments);
        } else if (requestCode == REQUEST_CODE_VIEW_UPDATE_TARGET_DETAIL) {
            if (myUpdateDialog != null) {
                myUpdateDialog.markPendingModeDialogRestoreReady();
            }
        } else {
            super.onSceneResult(requestCode, resultCode, data);
        }
    }

    private void updateDownloadText() {
        if (null == mDownload) {
            return;
        }
        switch (mDownloadState) {
            default:
            case DownloadInfo.STATE_INVALID:
                mDownload.setText(R.string.download);
                break;
            case DownloadInfo.STATE_NONE:
                mDownload.setText(R.string.download_state_none);
                break;
            case DownloadInfo.STATE_WAIT:
                mDownload.setText(R.string.download_state_wait);
                break;
            case DownloadInfo.STATE_DOWNLOAD:
                mDownload.setText(R.string.download_state_downloading);
                break;
            case DownloadInfo.STATE_FINISH:
                updateDownloadFinishText();
                break;
            case DownloadInfo.STATE_FAILED:
                mDownload.setText(R.string.download_state_failed);
                break;
        }
    }

    private void updateDownloadFinishText() {
        if (mDownloadInfo == null) {
            mDownload.setText(R.string.download_state_downloaded);
            return;
        }

        // 检测存储位置
        com.hippo.ehviewer.ui.scene.download.part.StorageDetector.StorageLocation location =
                com.hippo.ehviewer.ui.scene.download.part.StorageDetector.detectCached(mDownloadInfo);

        // 检测是否为 CBZ 格式
        boolean isCbz = false;
        if (location == com.hippo.ehviewer.ui.scene.download.part.StorageDetector.StorageLocation.LOCAL
                || location == com.hippo.ehviewer.ui.scene.download.part.StorageDetector.StorageLocation.BOTH) {
            try {
                UniFile dir = SpiderDen.getGalleryDownloadDir(mDownloadInfo);
                if (dir != null) {
                    isCbz = CbzUtils.isCbzMode(dir);
                }
            } catch (Exception e) {
                // 忽略检测异常
            }
        }

        // 根据存储位置和格式显示不同文本
        if (location == com.hippo.ehviewer.ui.scene.download.part.StorageDetector.StorageLocation.SMB) {
            mDownload.setText(R.string.download_state_downloaded_smb);
        } else if (isCbz) {
            mDownload.setText(R.string.download_state_downloaded_cbz);
        } else {
            mDownload.setText(R.string.download_state_downloaded);
        }
    }

    private void updateOldVersionButtonUI() {
        if (mHaveOldVersion == null) return;
        boolean anyInDownloads = false;
        boolean anyDownloaded = false;
        boolean allDownloadedOnSmb = true;
        synchronized (mOldVersions) {
            for (OldVersion v : mOldVersions) {
                if (v.downloadInfo != null || v.downloadState != DownloadInfo.STATE_INVALID) {
                    anyInDownloads = true;
                    if (v.isDownloaded) {
                        anyDownloaded = true;
                        boolean isPureSmb = (v.storageLocation == com.hippo.ehviewer.ui.scene.download.part.StorageDetector.StorageLocation.SMB)
                                || (v.storageLocation == null && v.isOnSmb);
                        if (!isPureSmb) {
                            allDownloadedOnSmb = false;
                        }
                    }
                }
            }
        }
        if (anyInDownloads) {
            mHaveOldVersion.setVisibility(View.VISIBLE);
            if (anyDownloaded) {
                if (allDownloadedOnSmb) {
                    mHaveOldVersion.setText(R.string.have_old_version_downloaded_smb);
                } else {
                    mHaveOldVersion.setText(R.string.have_old_version_downloaded);
                }
            } else {
                mHaveOldVersion.setText(R.string.have_old_version);
            }
        } else {
            mHaveOldVersion.setVisibility(View.GONE);
        }
    }

    private void updateOldVersionState() {
        if (mHaveOldVersion != null) {
            Context context = getEHContext();
            DownloadManager dm = context != null ? EhApplication.getDownloadManager(context) : null;
            synchronized (mOldVersions) {
                for (OldVersion v : mOldVersions) {
                    int state = dm != null ? dm.getDownloadState(v.gid) : DownloadInfo.STATE_INVALID;
                    v.downloadState = state;
                    v.isDownloaded = (state == DownloadInfo.STATE_FINISH);
                    if (dm != null) {
                        DownloadInfo di = dm.getDownloadInfo(v.gid);
                        if (di != null) {
                            v.downloadInfo = di;
                            if (v.title == null || v.title.isEmpty() || v.title.startsWith("GID: ")) {
                                v.title = EhUtils.getSuitableTitle(di);
                            }
                            if (v.posted == null || v.posted.isEmpty()) {
                                v.posted = di.posted;
                            }
                        } else {
                            v.downloadInfo = null;
                        }
                    }
                    fillOldVersionStorageInfo(v);
                }
            }
            updateOldVersionButtonUI();
        }
    }

    @Nullable
    private static String pickSuitableTitle(@Nullable String title, @Nullable String titleJpn) {
        if (Settings.getShowJpnTitle()) {
            return !TextUtils.isEmpty(titleJpn) ? titleJpn : title;
        } else {
            return !TextUtils.isEmpty(title) ? title : titleJpn;
        }
    }

    private static void applyParentFields(@NonNull OldVersion target, @Nullable String titleEn,
                                          @Nullable String titleJpn, @Nullable String posted, int pages) {
        if (target.title == null || target.title.isEmpty() || target.title.startsWith("GID: ")) {
            String title = pickSuitableTitle(titleEn, titleJpn);
            if (!TextUtils.isEmpty(title)) {
                target.title = title;
            }
        }
        if (TextUtils.isEmpty(target.posted) && !TextUtils.isEmpty(posted)) {
            target.posted = posted;
        }
        if (target.downloadInfo != null && target.downloadInfo.pages <= 0 && pages > 0) {
            target.downloadInfo.pages = pages;
        }
    }

    private static void applyParentStoreEntry(@NonNull OldVersion target, @NonNull GalleryParentStore.Entry entry) {
        applyParentFields(target, entry.title, entry.titleJpn, entry.posted, entry.pages);
    }

    private void postOldVersionUiUpdate(long currentGid, int traceGen) {
        handler.post(() -> {
            if (mOldVersionsTraceGeneration == traceGen
                    && mGalleryDetail != null
                    && mGalleryDetail.gid == currentGid) {
                updateOldVersionButtonUI();
            }
        });
    }

    private void traceOlderVersionsAsync(long currentGid, @Nullable String parentUrl, OldVersion immediateParent) {
        if (mTracingOldVersionsGid == currentGid && Objects.equals(mTracingOldVersionsParent, parentUrl)) {
            return;
        }
        if (executorService == null) {
            Context ctx = mContext != null ? mContext : getEHContext();
            if (ctx != null) {
                executorService = EhApplication.getExecutorService(ctx);
            }
        }
        if (executorService == null) return;

        mTracingOldVersionsGid = currentGid;
        mTracingOldVersionsParent = parentUrl;
        final int traceGen = mOldVersionsTraceGeneration;

        executorService.submit(() -> {
            boolean completedWithoutError = true;
            int networkFetchCount = 0;
            try {
                Context context = getEHContext();
                if (context == null) return;
                OkHttpClient client = EhApplication.getOkHttpClient(context);
                DownloadManager dm = EhApplication.getDownloadManager(context);
                LruCache<Long, GalleryDetail> detailCache = EhApplication.getGalleryDetailCache(context);

                OldVersion current = immediateParent;
                int depth = 0;
                while (current != null && depth < 10) {
                    depth++;
                    if (mOldVersionsTraceGeneration != traceGen
                            || mGalleryDetail == null
                            || mGalleryDetail.gid != currentGid) {
                        return;
                    }

                    String nextParentUrl = null;
                    GalleryDetail detail = current.galleryDetail;
                    if (detail == null && current.gid > 0) {
                        detail = detailCache.get(current.gid);
                    }

                    if (detail != null) {
                        current.galleryDetail = detail;
                        if (GalleryParentStore.get(detail.gid) == null) {
                            GalleryParentStore.putFromDetail(detail);
                        }
                        if (current.title == null || current.title.isEmpty() || current.title.startsWith("GID: ")) {
                            String title = EhUtils.getSuitableTitle(detail);
                            if (title != null && !title.isEmpty()) {
                                current.title = title;
                            }
                        }
                        if (current.posted == null || current.posted.isEmpty()) {
                            current.posted = detail.posted;
                        }
                        if (current.downloadInfo != null && current.downloadInfo.pages <= 0 && detail.pages > 0) {
                            current.downloadInfo.pages = detail.pages;
                        }
                        nextParentUrl = detail.parent;
                        postOldVersionUiUpdate(currentGid, traceGen);
                    } else if (current.gid > 0) {
                        GalleryParentStore.Entry stored = GalleryParentStore.get(current.gid);
                        if (stored != null) {
                            applyParentStoreEntry(current, stored);
                            nextParentUrl = stored.unavailable ? "" : stored.parentUrl;
                            postOldVersionUiUpdate(currentGid, traceGen);
                        } else if (current.token != null) {
                            try {
                                if (networkFetchCount > 0) {
                                    Thread.sleep(200);
                                    if (mOldVersionsTraceGeneration != traceGen
                                            || mGalleryDetail == null
                                            || mGalleryDetail.gid != currentGid) {
                                        return;
                                    }
                                }
                                networkFetchCount++;
                                String url = EhUrl.getGalleryDetailUrl(current.gid, current.token);
                                EhEngine.GalleryParentMeta meta = EhEngine.getGalleryParentMeta(null, client, url);
                                GalleryParentStore.put(current.gid, meta);
                                applyParentFields(current, meta.title, meta.titleJpn, meta.posted, meta.pages);
                                nextParentUrl = meta.unavailable ? "" : meta.parentUrl;
                                postOldVersionUiUpdate(currentGid, traceGen);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                completedWithoutError = false;
                                break;
                            } catch (Throwable t) {
                                Log.w("GalleryDetailScene", "Failed to fetch ancestor meta: " + current.gid, t);
                                completedWithoutError = false;
                                break;
                            }
                        }
                    }

                    if (TextUtils.isEmpty(nextParentUrl) || "None".equalsIgnoreCase(nextParentUrl)) {
                        break;
                    }

                    GalleryDetailUrlParser.Result nextResult = GalleryDetailUrlParser.parse(nextParentUrl, false);
                    if (nextResult == null || nextResult.gid <= 0) {
                        break;
                    }

                    final long nextGid = nextResult.gid;
                    boolean alreadyExists = false;
                    synchronized (mOldVersions) {
                        if (nextGid == currentGid) {
                            alreadyExists = true;
                        } else {
                            for (OldVersion v : mOldVersions) {
                                if (v.gid == nextGid) {
                                    alreadyExists = true;
                                    break;
                                }
                            }
                        }
                    }
                    if (alreadyExists) {
                        break;
                    }

                    OldVersion ancestor = new OldVersion();
                    ancestor.gid = nextResult.gid;
                    ancestor.token = nextResult.token;
                    ancestor.versionUrl = nextParentUrl;
                    GalleryDetail cachedAncestorDetail = detailCache.get(ancestor.gid);
                    if (cachedAncestorDetail != null) {
                        ancestor.galleryDetail = cachedAncestorDetail;
                        ancestor.title = EhUtils.getSuitableTitle(cachedAncestorDetail);
                        ancestor.posted = cachedAncestorDetail.posted;
                    } else {
                        GalleryParentStore.Entry storedAncestor = GalleryParentStore.get(ancestor.gid);
                        if (storedAncestor != null) {
                            applyParentStoreEntry(ancestor, storedAncestor);
                        }
                    }
                    int ancestorState = dm != null ? dm.getDownloadState(ancestor.gid) : DownloadInfo.STATE_INVALID;
                    ancestor.downloadState = ancestorState;
                    ancestor.isDownloaded = (ancestorState == DownloadInfo.STATE_FINISH);
                    if (dm != null) {
                        DownloadInfo di = dm.getDownloadInfo(ancestor.gid);
                        if (di != null) {
                            ancestor.downloadInfo = di;
                            if (TextUtils.isEmpty(ancestor.title)) {
                                ancestor.title = EhUtils.getSuitableTitle(di);
                            }
                            if (TextUtils.isEmpty(ancestor.posted)) {
                                ancestor.posted = di.posted;
                            }
                            ensureDownloadInfoPages(context, di);
                        }
                    }
                    fillOldVersionStorageInfo(ancestor);

                    synchronized (mOldVersions) {
                        mOldVersions.add(ancestor);
                    }

                    postOldVersionUiUpdate(currentGid, traceGen);

                    current = ancestor;
                }

                if (mOldVersionsTraceGeneration == traceGen
                        && mGalleryDetail != null
                        && mGalleryDetail.gid == currentGid) {
                    mOldVersionsFullyTraced = completedWithoutError;
                    synchronized (mOldVersions) {
                        if (!mOldVersions.isEmpty()) {
                            sOldVersionsCache.put(currentGid,
                                    new CachedOldVersionsEntry(parentUrl, copyOldVersionList(mOldVersions), completedWithoutError));
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w("GalleryDetailScene", "Error tracing older versions", t);
            } finally {
                if (mOldVersionsTraceGeneration == traceGen && mTracingOldVersionsGid == currentGid) {
                    mTracingOldVersionsGid = -1L;
                    mTracingOldVersionsParent = null;
                }
            }
        });
    }

    private void updateDownloadState() {
        Context context = getEHContext();
        updateOldVersionState();
        long gid = getGid();
        if (null == context || -1L == gid) {
            return;
        }

        int downloadState = EhApplication.getDownloadManager(context).getDownloadState(gid);
        if (downloadState == mDownloadState) {
            updateDownloadLabelBadge();
            return;
        }
        mDownloadState = downloadState;
        updateDownloadText();
        updateDownloadLabelBadge();
    }

    @Override
    public void onAdd(@NonNull DownloadInfo info, @NonNull List<DownloadInfo> list, int position) {
        updateDownloadState();
    }

    @Override
    public void onReplace(@NonNull DownloadInfo newInfo, @NonNull DownloadInfo oldInfo) {

    }

    @Override
    public void onUpdate(@NonNull DownloadInfo info, @NonNull List<DownloadInfo> list, LinkedList<DownloadInfo> mWaitList) {
        updateDownloadState();
    }

    @Override
    public void onUpdateAll() {
        updateDownloadState();
    }

    @Override
    public void onReload() {
        updateDownloadState();
    }

    @Override
    public void onChange() {
        updateDownloadState();
    }

    @Override
    public void onRemove(@NonNull DownloadInfo info, @NonNull List<DownloadInfo> list, int position) {
        updateDownloadState();
    }

    @Override
    public void onRenameLabel(String from, String to) {
    }

    @Override
    public void onUpdateLabels() {
    }

    protected void onGetGalleryDetailSuccess(GalleryDetail result) {
        mGalleryDetail = result;
        updateDownloadState();
        if (mContext == null) mContext = getEHContext();
        if (mDownloadState != DownloadInfo.STATE_INVALID && mContext != null) {
            DownloadInfo dmInfo = EhApplication.getDownloadManager(mContext).getDownloadInfo(result.gid);
            if (dmInfo != null) {
                mDownloadInfo = dmInfo;
            }
            if (mDownloadInfo != null && mDownloadInfo.gid == result.gid) {
                // Auto-sync rating, thumb, and empty titleJpn silently (pages reflects local download, not updated here)
                boolean dirty = false;
                if (Float.compare(mDownloadInfo.rating, result.rating) != 0) {
                    mDownloadInfo.rating = result.rating;
                    dirty = true;
                }
                if (isEmpty(mDownloadInfo.titleJpn) && !isEmpty(result.titleJpn)) {
                    mDownloadInfo.titleJpn = result.titleJpn;
                    dirty = true;
                }
                if (!isEmpty(result.thumb) && !Objects.equals(mDownloadInfo.thumb, result.thumb)) {
                    mDownloadInfo.thumb = result.thumb;
                    if (mGalleryInfo != null) {
                        mGalleryInfo.thumb = result.thumb;
                    }
                    useNetWorkLoadThumb = true;
                    dirty = true;
                }
                if (dirty) {
                    EhDB.putDownloadInfo(mDownloadInfo);
                }

                // Show dialog for remaining differences
                List<FieldDifference> diffs = FieldDifference.detect(mDownloadInfo, result, mContext);
                if (!diffs.isEmpty()) {
                    showFieldUpdateDialog(diffs, result);
                }
            }
        }
        adjustViewVisibility(STATE_NORMAL, true);
        bindViewSecond();
    }

    private static boolean isEmpty(String s) {
        return s == null || s.trim().isEmpty();
    }

    private void showFieldUpdateDialog(List<FieldDifference> diffs, GalleryDetail result) {
        Context context = mContext;
        if (context == null) return;

        View dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_field_update, null);
        RecyclerView recyclerView = dialogView.findViewById(R.id.list);
        FieldDifferenceAdapter adapter = new FieldDifferenceAdapter(diffs);
        recyclerView.setLayoutManager(new LinearLayoutManager(context));
        recyclerView.setAdapter(adapter);

        new AlertDialog.Builder(context)
                .setTitle(R.string.field_update_dialog_title)
                .setView(dialogView)
                .setPositiveButton(R.string.field_update_selected, (dialog, which) -> {
                    Set<String> selectedFields = adapter.getSelectedFields();
                    if (!selectedFields.isEmpty()) {
                        applyFieldUpdates(selectedFields, result);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void applyFieldUpdates(Set<String> fields, GalleryDetail result) {
        if (mDownloadInfo == null) return;

        if (fields.contains("thumb")) {
            useNetWorkLoadThumb = true;
        }

        mDownloadInfo.updateInfoSelective(result, fields);
        mDownloadInfo.state = mDownloadState;
        EhDB.putDownloadInfo(mDownloadInfo);
    }

    protected void onGetGalleryDetailFailure(Exception e) {
        e.printStackTrace();
        Context context = getEHContext();
        if (null != context && null != mTip) {
            String error = ExceptionUtils.getReadableString(e);
            mTip.setText(error);
            adjustViewVisibility(STATE_FAILED, true);
        }
    }

    protected void onGetGalleryDetailUpdateFailure(Exception e) {
        e.printStackTrace();
        CrashlyticsUtils.record(e);
        adjustViewVisibility(STATE_NORMAL, true);
    }

    private void onRateGallerySuccess(RateGalleryParser.Result result) {
        if (mGalleryDetail != null) {
            mGalleryDetail.rating = result.rating;
            mGalleryDetail.ratingCount = result.ratingCount;
        }

        // Update UI
        if (mRatingText != null && mRating != null) {
            mRatingText.setText(getAllRatingText(result.rating, result.ratingCount));
            mRating.setRating(result.rating);
        }
    }

    private void onModifyFavoritesSuccess(boolean addOrRemove) {
        mModifingFavorites = false;
        if (mGalleryDetail != null) {
            mGalleryDetail.isFavorited = !addOrRemove && mGalleryDetail.favoriteName != null;
            updateFavoriteDrawable();
        }
    }

    private void onModifyFavoritesFailure(boolean addOrRemove) {
        mModifingFavorites = false;
    }

    private void onModifyFavoritesCancel(boolean addOrRemove) {
        mModifingFavorites = false;
    }

    private record ExitTransaction(View mThumb) implements TransitionHelper {

        @Override
            public boolean onTransition(Context context,
                                        FragmentTransaction transaction, Fragment exit, Fragment enter) {
                if (!(enter instanceof GalleryListScene) && !(enter instanceof DownloadsScene) &&
                        !(enter instanceof FavoritesScene) && !(enter instanceof HistoryScene)) {
                    return false;
                }

                String transitionName = ViewCompat.getTransitionName(mThumb);
                if (transitionName != null) {
                    exit.setSharedElementReturnTransition(
                            TransitionInflater.from(context).inflateTransition(R.transition.trans_move));
                    exit.setExitTransition(
                            TransitionInflater.from(context).inflateTransition(R.transition.trans_fade));
                    enter.setSharedElementEnterTransition(
                            TransitionInflater.from(context).inflateTransition(R.transition.trans_move));
                    enter.setEnterTransition(
                            TransitionInflater.from(context).inflateTransition(R.transition.trans_fade));
                    transaction.addSharedElement(mThumb, transitionName);
                }
                return true;
            }
        }

    private static class ModifyFavoritesListener extends EhCallback<GalleryDetailScene, Void> {

        private final boolean mAddOrRemove;

        /**
         * @param addOrRemove false for add, true for remove
         */
        public ModifyFavoritesListener(Context context, int stageId, String sceneTag, boolean addOrRemove) {
            super(context, stageId, sceneTag);
            mAddOrRemove = addOrRemove;
        }

        @Override
        public void onSuccess(Void result) {
            showTip(mAddOrRemove ? R.string.remove_from_favorite_success :
                    R.string.add_to_favorite_success, LENGTH_SHORT);
            GalleryDetailScene scene = getScene();
            if (scene != null) {
                scene.onModifyFavoritesSuccess(mAddOrRemove);
            }
        }

        @Override
        public void onFailure(Exception e) {
            showTip(mAddOrRemove ? R.string.remove_from_favorite_failure :
                    R.string.add_to_favorite_failure, LENGTH_LONG);
            GalleryDetailScene scene = getScene();
            if (scene != null) {
                scene.onModifyFavoritesFailure(mAddOrRemove);
            }
        }

        @Override
        public void onCancel() {
            GalleryDetailScene scene = getScene();
            if (scene != null) {
                scene.onModifyFavoritesCancel(mAddOrRemove);
            }
        }

        @Override
        public boolean isInstance(SceneFragment scene) {
            return scene instanceof GalleryDetailScene;
        }
    }

    private static class DownloadArchiveListener extends EhCallback<GalleryDetailScene, Void> {

        public DownloadArchiveListener(Context context, int stageId, String sceneTag) {
            super(context, stageId, sceneTag);
        }

        @Override
        public void onSuccess(Void result) {
            showTip(R.string.download_archive_started, LENGTH_SHORT);
        }

        @Override
        public void onFailure(Exception e) {
            if (e instanceof NoHAtHClientException) {
                showTip(R.string.download_h_h_failure_no_hath, LENGTH_LONG);
            } else {
                showTip(R.string.download_archive_failure, LENGTH_LONG);
            }
        }

        @Override
        public void onCancel() {
        }

        @Override
        public boolean isInstance(SceneFragment scene) {
            return scene instanceof GalleryDetailScene;
        }
    }

    private class ArchiveListDialogHelper implements AdapterView.OnItemClickListener,
            DialogInterface.OnDismissListener, EhClient.Callback<Pair<String, Pair<String, String>[]>> {

        @Nullable
        private ProgressView mProgressView;
        @Nullable
        private TextView mErrorText;
        @Nullable
        private ListView mListView;
        @Nullable
        private EhRequest mRequest;
        @Nullable
        private Dialog mDialog;

        public void setDialog(@Nullable Dialog dialog, String url) {
            if (dialog == null) {
                return;
            }
            mDialog = dialog;
            mProgressView = (ProgressView) ViewUtils.$$(dialog, R.id.progress);
            mErrorText = (TextView) ViewUtils.$$(dialog, R.id.text);
            mListView = (ListView) ViewUtils.$$(dialog, R.id.list_view);
            mListView.setOnItemClickListener(this);

            Context context = getEHContext();
            if (context != null) {
                if (mArchiveList == null) {
                    mErrorText.setVisibility(View.GONE);
                    mListView.setVisibility(View.GONE);
                    mRequest = new EhRequest().setMethod(EhClient.METHOD_ARCHIVE_LIST)
                            .setArgs(url, mGid, mToken)
                            .setCallback(this);
                    assert mRequest != null;
                    EhApplication.getEhClient(context).execute(mRequest);
                } else {
                    bind(mArchiveList);
                }
            }
        }

        private void bind(Pair<String, String>[] data) {
            if (null == mDialog || null == mProgressView || null == mErrorText || null == mListView) {
                return;
            }

            if (0 == data.length) {
                mProgressView.setVisibility(View.GONE);
                mErrorText.setVisibility(View.VISIBLE);
                mListView.setVisibility(View.GONE);
                mErrorText.setText(R.string.no_archives);
            } else {
                String[] nameArray = new String[data.length];
                for (int i = 0, n = data.length; i < n; i++) {
                    nameArray[i] = data[i].second;
                }
                mProgressView.setVisibility(View.GONE);
                mErrorText.setVisibility(View.GONE);
                mListView.setVisibility(View.VISIBLE);
                mListView.setAdapter(new ArrayAdapter<>(mDialog.getContext(), R.layout.item_select_dialog, nameArray));
            }
        }

        @Override
        public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
            Context context = getEHContext();
            MainActivity activity = getActivity2();
            if (null != context && null != activity && null != mArchiveList && position < mArchiveList.length) {
                if (mGalleryDetail == null)
                    return;
                String res = mArchiveList[position].first;
                EhRequest request = new EhRequest();
                request.setMethod(EhClient.METHOD_DOWNLOAD_ARCHIVE);
                request.setArgs(mGalleryDetail.gid, mGalleryDetail.token, mArchiveFormParamOr, res);
                request.setCallback(new DownloadArchiveListener(context, activity.getStageId(), getTag()));
                EhApplication.getEhClient(context).execute(request);
            }

            if (mDialog != null) {
                mDialog.dismiss();
                mDialog = null;
            }
        }

        @Override
        public void onDismiss(DialogInterface dialog) {
            if (mRequest != null) {
                mRequest.cancel();
                mRequest = null;
            }
            mDialog = null;
            mProgressView = null;
            mErrorText = null;
            mListView = null;
        }

        @Override
        public void onSuccess(Pair<String, Pair<String, String>[]> result) {
            if (mRequest != null) {
                mRequest = null;
                mArchiveFormParamOr = result.first;
                mArchiveList = result.second;
                bind(result.second);
            }
        }

        @Override
        public void onFailure(Exception e) {
            mRequest = null;
            Context context = getEHContext();
            if (null != context && null != mProgressView && null != mErrorText && null != mListView) {
                mProgressView.setVisibility(View.GONE);
                mErrorText.setVisibility(View.VISIBLE);
                mListView.setVisibility(View.GONE);
                mErrorText.setText(ExceptionUtils.getReadableString(e));
            }
        }

        @Override
        public void onCancel() {
            mRequest = null;
        }
    }

    private class RateDialogHelper implements GalleryRatingBar.OnUserRateListener,
            DialogInterface.OnClickListener {

        @Nullable
        private GalleryRatingBar mRatingBar;
        @Nullable
        private TextView mRatingText;

        public void setDialog(Dialog dialog, float rating) {
            mRatingText = (TextView) ViewUtils.$$(dialog, R.id.rating_text);
            mRatingBar = (GalleryRatingBar) ViewUtils.$$(dialog, R.id.rating_view);
            mRatingText.setText(getRatingText(rating, getResources2()));
            mRatingBar.setRating(rating);
            mRatingBar.setOnUserRateListener(this);
        }

        @Override
        public void onUserRate(float rating) {
            if (null != mRatingText) {
                mRatingText.setText(getRatingText(rating, getResources2()));
            }
        }

        @Override
        public void onClick(DialogInterface dialog, int which) {
            Context context = getEHContext();
            MainActivity activity = getActivity2();
            if (null == context || null == activity || which != DialogInterface.BUTTON_POSITIVE ||
                    null == mGalleryDetail || null == mRatingBar) {
                return;
            }

            EhRequest request = new EhRequest()
                    .setMethod(EhClient.METHOD_GET_RATE_GALLERY)
                    .setArgs(mGalleryDetail.apiUid, mGalleryDetail.apiKey,
                            mGalleryDetail.gid, mGalleryDetail.token, mRatingBar.getRating())
                    .setCallback(new RateGalleryListener(context,
                            activity.getStageId(), getTag(), mGalleryDetail.gid));
            EhApplication.getEhClient(context).execute(request);
        }
    }

    private static class RateGalleryListener extends EhCallback<GalleryDetailScene, RateGalleryParser.Result> {

        private final long mGid;

        public RateGalleryListener(Context context, int stageId, String sceneTag, long gid) {
            super(context, stageId, sceneTag);
            mGid = gid;
        }

        @Override
        public void onSuccess(RateGalleryParser.Result result) {
            showTip(R.string.rate_successfully, LENGTH_SHORT);

            GalleryDetailScene scene = getScene();
            if (scene != null) {
                scene.onRateGallerySuccess(result);
            } else {
                // Update rating in cache
                GalleryDetail gd = EhApplication.getGalleryDetailCache(getApplication()).get(mGid);
                if (gd != null) {
                    gd.rating = result.rating;
                    gd.ratingCount = result.ratingCount;
                }
            }
        }

        @Override
        public void onFailure(Exception e) {
            e.printStackTrace();
            showTip(R.string.rate_failed, LENGTH_LONG);
        }

        @Override
        public void onCancel() {
        }

        @Override
        public boolean isInstance(SceneFragment scene) {
            return scene instanceof GalleryDetailScene;
        }
    }
}
