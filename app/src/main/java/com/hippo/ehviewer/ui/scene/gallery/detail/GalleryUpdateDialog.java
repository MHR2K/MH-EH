package com.hippo.ehviewer.ui.scene.gallery.detail;

import static com.hippo.ehviewer.util.ClipboardUtil.createAnnouncerFromClipboardUrl;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.hippo.android.resource.AttrResources;
import com.hippo.ehviewer.EhApplication;
import com.hippo.ehviewer.R;
import com.hippo.ehviewer.Settings;
import com.hippo.ehviewer.client.EhEngine;
import com.hippo.ehviewer.client.EhUrl;
import com.hippo.ehviewer.client.EhUtils;
import com.hippo.ehviewer.client.data.GalleryDetail;
import com.hippo.ehviewer.client.data.GalleryInfo;
import com.hippo.ehviewer.client.data.NewVersion;
import com.hippo.ehviewer.client.parser.GalleryDetailUrlParser;
import com.hippo.ehviewer.dao.DownloadInfo;
import com.hippo.ehviewer.download.DownloadManager;
import com.hippo.ehviewer.download.GalleryUpdater;
import com.hippo.ehviewer.smb.SmbStorageTracker;
import com.hippo.ehviewer.spider.SpiderDen;
import com.hippo.ehviewer.spider.SpiderInfo;
import com.hippo.ehviewer.ui.CommonOperations;
import com.hippo.ehviewer.ui.MainActivity;
import com.hippo.ehviewer.ui.scene.download.DownloadsScene;
import com.hippo.ehviewer.ui.scene.download.part.StorageDetector;
import com.hippo.ehviewer.util.CbzUtils;
import com.hippo.scene.Announcer;
import com.hippo.unifile.UniFile;
import com.hippo.util.IoThreadPoolExecutor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import okhttp3.OkHttpClient;

public class GalleryUpdateDialog {

    /**
     * 更新模式常量
     */
    public static final int MODE_UPDATE_BACK = 0;      // 更新后方：前N页相同，下载新增后几页
    public static final int MODE_UPDATE_FRONT = 1;     // 更新前方：新版前面多了页，重编号旧页
    public static final int MODE_FULL_REPLACE = 2;     // 全部替换：删旧目录，全量重下
    public static final int MODE_CUSTOM = 3;           // 自定义：用户指定页数映射
    public static final int MODE_SMART_INCREMENTAL = 4; // 智能增量：按逐页比对结果精准复用

    /**
     * 更新请求数据
     */
    public static class UpdateRequest {
        public final int mode;
        public final NewVersion newVersion;
        public DownloadInfo targetOldInfo;
        // 自定义模式的页数范围
        public int customOldStart = 1;
        public int customOldEnd = 1;
        public int customNewStart = 1;
        public int customNewEnd = 1;
        // 智能增量模式的精准映射表 (key: 旧版页码 1-indexed, value: 新版页码 1-indexed)
        @Nullable
        public Map<Integer, Integer> smartPageMapping;
        public int smartNewTotalPages = 0;
        // 缓存已拉取的新版 GalleryDetail，避免 GalleryUpdater 重复联网
        @Nullable
        public GalleryDetail cachedNewDetail;

        public UpdateRequest(int mode, NewVersion newVersion) {
            this(mode, newVersion, null);
        }

        public UpdateRequest(int mode, NewVersion newVersion, DownloadInfo targetOldInfo) {
            this.mode = mode;
            this.newVersion = newVersion;
            this.targetOldInfo = targetOldInfo;
        }
    }

    public interface OnUpdateConfirmListener {
        void onUpdateConfirm(UpdateRequest request);
    }

    private static class PendingModeDialogState {
        final GalleryDetail targetOldDetail;
        final NewVersion newVersion;
        @Nullable
        final DownloadInfo targetOldInfo;
        @Nullable
        GalleryDetail newDetail;
        final int selectedMode;
        final String oldStartText;
        final String oldEndText;
        final String newStartText;
        final String newEndText;
        boolean readyToRestore = false;

        PendingModeDialogState(GalleryDetail targetOldDetail,
                               NewVersion newVersion,
                               @Nullable DownloadInfo targetOldInfo,
                               @Nullable GalleryDetail newDetail,
                               int selectedMode,
                               String oldStartText,
                               String oldEndText,
                               String newStartText,
                               String newEndText) {
            this.targetOldDetail = targetOldDetail;
            this.newVersion = newVersion;
            this.targetOldInfo = targetOldInfo;
            this.newDetail = newDetail;
            this.selectedMode = selectedMode;
            this.oldStartText = oldStartText;
            this.oldEndText = oldEndText;
            this.newStartText = newStartText;
            this.newEndText = newEndText;
        }
    }

    private final GalleryDetailScene detailScene;
    private final Context context;

    private GalleryDetail galleryDetail;
    private AlertDialog currentDialog;
    private OnUpdateConfirmListener updateConfirmListener;
    @Nullable
    private PendingModeDialogState pendingModeState;

    public GalleryUpdateDialog(GalleryDetailScene scene, Context context) {
        this.detailScene = scene;
        this.context = context;
    }

    public void setOnUpdateConfirmListener(OnUpdateConfirmListener listener) {
        this.updateConfirmListener = listener;
    }

    /**
     * 显示入口对话框：查看新版本详情 / 更新下载
     * 当点击"有新版本"按钮时调用
     * @param isDownloaded 当前 gallery 是否已下载
     */
    public void showEntryDialog(GalleryDetail galleryDetail, boolean isDownloaded) {
        this.galleryDetail = galleryDetail;
        if (galleryDetail == null || galleryDetail.newVersions == null) {
            return;
        }

        String[] versionNames = galleryDetail.getUpdateVersionName();
        // 如果只有一个新版本，直接显示选项
        if (versionNames.length == 1) {
            showActionChoiceDialog(galleryDetail.newVersions[0], isDownloaded);
            return;
        }
        // 多个新版本，先选择版本
        if (currentDialog != null) {
            currentDialog.dismiss();
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle(R.string.gallery_update_select_version)
                .setSingleChoiceItems(versionNames, -1, (dialog, which) -> {
                    dialog.dismiss();
                    showActionChoiceDialog(galleryDetail.newVersions[which], isDownloaded);
                })
                .setNegativeButton(R.string.cancel, (dialog, which) -> dialog.dismiss());
        currentDialog = builder.create();
        currentDialog.show();
    }

    /**
    /**
     * 显示旧版本入口对话框：支持多个旧版本选择及单版本直接操作
     * @param currentDetail 当前画廊的 GalleryDetail
     * @param oldVersions 发现的旧版本列表
     */
    /**
     * 获取下载状态对应的多语言文本
     */
    public static String getDownloadStateString(@NonNull Context context, int state) {
        switch (state) {
            case DownloadInfo.STATE_FINISH:
                return context.getString(R.string.download_state_downloaded);
            case DownloadInfo.STATE_NONE:
                return context.getString(R.string.download_state_none);
            case DownloadInfo.STATE_WAIT:
                return context.getString(R.string.download_state_wait);
            case DownloadInfo.STATE_DOWNLOAD:
                return context.getString(R.string.download_state_downloading);
            case DownloadInfo.STATE_FAILED:
                return context.getString(R.string.download_state_failed);
            default:
                return context.getString(R.string.gallery_old_version_not_downloaded);
        }
    }

    /**
     * 获取下载状态对应的标签显示颜色（适配深色与浅色主题）
     */
    public static int getDownloadStateColor(int state, boolean isDarkTheme) {
        switch (state) {
            case DownloadInfo.STATE_FINISH:
                return isDarkTheme ? 0xFF66BB6A : 0xFF2E7D32;
            case DownloadInfo.STATE_DOWNLOAD:
                return isDarkTheme ? 0xFF42A5F5 : 0xFF1976D2;
            case DownloadInfo.STATE_WAIT:
                return isDarkTheme ? 0xFFFFA726 : 0xFFF57C00;
            case DownloadInfo.STATE_FAILED:
                return isDarkTheme ? 0xFFEF5350 : 0xFFD32F2F;
            case DownloadInfo.STATE_NONE:
                return isDarkTheme ? 0xFFBA68C8 : 0xFF7B1FA2;
            default:
                return isDarkTheme ? 0xFF9E9E9E : 0xFF757575;
        }
    }

    /**
     * 将旧版本信息格式化为包含标题、上传时间与彩色状态标签的富文本
     */
    @NonNull
    private CharSequence formatOldVersionItem(@NonNull GalleryDetailScene.OldVersion ov, boolean isDarkTheme) {
        String title = ov.title != null && !ov.title.isEmpty() ? ov.title : ("GID: " + ov.gid);
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append(title);
        sb.append("\n");

        int subStart = sb.length();
        String postedStr = ov.posted != null && !ov.posted.isEmpty()
                ? ov.posted : context.getString(R.string.gallery_old_version_unknown_posted);
        sb.append(context.getString(R.string.gallery_old_version_posted, postedStr));
        sb.append("   |   ");
        sb.append(context.getString(R.string.gallery_old_version_status_prefix));

        int stateStart = sb.length();
        String stateStr = getDownloadStateString(context, ov.downloadState);
        sb.append(stateStr);
        if (ov.isDownloaded) {
            if (ov.storageLocation == StorageDetector.StorageLocation.SMB
                    || (ov.storageLocation == null && ov.isOnSmb)) {
                sb.append(" (").append(context.getString(R.string.storage_smb)).append(")");
            } else if (ov.storageLocation == StorageDetector.StorageLocation.LOCAL) {
                sb.append(" (").append(context.getString(R.string.storage_local)).append(")");
            } else if (ov.storageLocation == StorageDetector.StorageLocation.BOTH) {
                sb.append(" (").append(context.getString(R.string.storage_both)).append(")");
            }
        }
        int stateEnd = sb.length();

        sb.setSpan(new RelativeSizeSpan(0.82f), subStart, stateEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int mutedColor = isDarkTheme ? 0xFFB0BEC5 : 0xFF757575;
        sb.setSpan(new ForegroundColorSpan(mutedColor), subStart, stateStart, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        int stateColor = getDownloadStateColor(ov.downloadState, isDarkTheme);
        sb.setSpan(new ForegroundColorSpan(stateColor), stateStart, stateEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new StyleSpan(Typeface.BOLD), stateStart, stateEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        return sb;
    }

    /**
     * 显示旧版本入口对话框：支持多个旧版本选择及单版本直接操作
     * @param currentDetail 当前画廊的 GalleryDetail
     * @param oldVersions 发现的旧版本列表
     */
    public void showOldVersionDialog(@NonNull GalleryDetail currentDetail,
                                     @NonNull List<GalleryDetailScene.OldVersion> oldVersions) {
        if (oldVersions.isEmpty()) {
            return;
        }

        // 刷新所有旧版本的实时下载状态和元数据
        Context appCtx = context.getApplicationContext();
        DownloadManager dm = EhApplication.getDownloadManager(appCtx);
        for (GalleryDetailScene.OldVersion ov : oldVersions) {
            if (dm != null) {
                int state = dm.getDownloadState(ov.gid);
                ov.downloadState = state;
                ov.isDownloaded = (state == DownloadInfo.STATE_FINISH);
                DownloadInfo di = dm.getDownloadInfo(ov.gid);
                if (di != null) {
                    ov.downloadInfo = di;
                    GalleryDetailScene.ensureDownloadInfoPages(context, di);
                    if (ov.posted == null || ov.posted.isEmpty()) {
                        ov.posted = di.posted;
                    }
                    if (ov.title == null || ov.title.isEmpty() || ov.title.startsWith("GID: ")) {
                        ov.title = EhUtils.getSuitableTitle(di);
                    }
                }
            }
            if (ov.posted == null && ov.galleryDetail != null) {
                ov.posted = ov.galleryDetail.posted;
            }
            if ((ov.title == null || ov.title.isEmpty() || ov.title.startsWith("GID: ")) && ov.galleryDetail != null) {
                ov.title = EhUtils.getSuitableTitle(ov.galleryDetail);
            }
            GalleryDetailScene.fillOldVersionStorageInfo(ov);
        }

        if (oldVersions.size() == 1) {
            showSingleOldVersionActions(currentDetail, oldVersions.get(0));
            return;
        }

        if (currentDialog != null) {
            currentDialog.dismiss();
        }

        boolean isDarkTheme = !AttrResources.getAttrBoolean(context, androidx.appcompat.R.attr.isLightTheme);
        CharSequence[] items = new CharSequence[oldVersions.size()];
        for (int i = 0; i < oldVersions.size(); i++) {
            items[i] = formatOldVersionItem(oldVersions.get(i), isDarkTheme);
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        ArrayAdapter<CharSequence> adapter = new ArrayAdapter<CharSequence>(context, R.layout.item_select_dialog, items) {
            @NonNull
            @Override
            public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
                View view = super.getView(position, convertView, parent);
                int paddingVertical = (int) (10 * parent.getResources().getDisplayMetrics().density);
                int paddingLeft = view.getPaddingLeft();
                int paddingRight = view.getPaddingRight();
                view.setPadding(paddingLeft, paddingVertical, paddingRight, paddingVertical);
                return view;
            }
        };

        builder.setTitle(R.string.gallery_update_select_old_version)
                .setAdapter(adapter, (dialog, which) -> {
                    dialog.dismiss();
                    showSingleOldVersionActions(currentDetail, oldVersions.get(which));
                })
                .setNegativeButton(R.string.cancel, (dialog, which) -> dialog.dismiss());
        currentDialog = builder.create();
        currentDialog.show();
    }

    private void showSingleOldVersionActions(@NonNull GalleryDetail currentDetail,
                                             @NonNull GalleryDetailScene.OldVersion oldVersion) {
        if (currentDialog != null) {
            currentDialog.dismiss();
        }

        List<String> itemList = new ArrayList<>();
        List<Integer> actionList = new ArrayList<>();

        itemList.add(context.getString(R.string.gallery_old_version_view_detail));
        actionList.add(0);

        if (oldVersion.downloadInfo != null) {
            itemList.add(context.getString(R.string.gallery_old_version_view_in_download));
            actionList.add(1);
        }

        if (oldVersion.isDownloaded && oldVersion.downloadInfo != null) {
            itemList.add(context.getString(R.string.gallery_old_version_update_old));
            actionList.add(2);
        }

        String[] items = itemList.toArray(new String[0]);

        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        boolean isDarkTheme = !AttrResources.getAttrBoolean(context, androidx.appcompat.R.attr.isLightTheme);
        CharSequence dialogTitle = formatOldVersionItem(oldVersion, isDarkTheme);

        builder.setTitle(dialogTitle)
                .setItems(items, (dialog, which) -> {
                    dialog.dismiss();
                    int action = actionList.get(which);
                    if (action == 0) {
                        // 查看旧版本详情 — 跳转到旧版本页面
                        Announcer announcer = createAnnouncerFromClipboardUrl(oldVersion.versionUrl);
                        if (announcer != null) {
                            detailScene.startScene(announcer);
                        }
                    } else if (action == 1 && oldVersion.downloadInfo != null) {
                        // 在下载列表中查看
                        Bundle args = new Bundle();
                        args.putLong(DownloadsScene.KEY_GID, oldVersion.downloadInfo.gid);
                        detailScene.startScene(new Announcer(DownloadsScene.class).setArgs(args));
                    } else if (action == 2 && oldVersion.downloadInfo != null) {
                        // 更新旧版本
                        boolean isPureSmb = (oldVersion.storageLocation == StorageDetector.StorageLocation.SMB)
                                || (oldVersion.storageLocation == null && oldVersion.isOnSmb);
                        if (isPureSmb) {
                            showSmbUpdatePromptDialog(currentDetail, oldVersion);
                            return;
                        }

                        if (oldVersion.storageLocation == StorageDetector.StorageLocation.BOTH) {
                            new AlertDialog.Builder(context)
                                    .setTitle(R.string.gallery_update_smb_both_title)
                                    .setMessage(R.string.gallery_update_smb_both_message)
                                    .setPositiveButton(R.string.gallery_update_continue, (d, w) -> {
                                        d.dismiss();
                                        startUpdateOldVersion(currentDetail, oldVersion);
                                    })
                                    .setNegativeButton(R.string.cancel, (d, w) -> d.dismiss())
                                    .show();
                            return;
                        }

                        startUpdateOldVersion(currentDetail, oldVersion);
                    }
                })
                .setNegativeButton(R.string.cancel, (dialog, which) -> dialog.dismiss());
        currentDialog = builder.create();
        currentDialog.show();
    }

    public void showOldVersionDialog(@NonNull GalleryDetail currentDetail,
                                     @NonNull String parentUrl,
                                     @Nullable DownloadInfo oldDownloadInfo) {
        GalleryDetailScene.OldVersion ov = new GalleryDetailScene.OldVersion();
        ov.versionUrl = parentUrl;
        GalleryDetailUrlParser.Result r = GalleryDetailUrlParser.parse(parentUrl, false);
        if (r != null) {
            ov.gid = r.gid;
            ov.token = r.token;
        }
        ov.downloadInfo = oldDownloadInfo;
        ov.isDownloaded = oldDownloadInfo != null && oldDownloadInfo.state == DownloadInfo.STATE_FINISH;
        ov.downloadState = oldDownloadInfo != null ? oldDownloadInfo.state : DownloadInfo.STATE_INVALID;
        if (oldDownloadInfo != null) {
            ov.title = EhUtils.getSuitableTitle(oldDownloadInfo);
            ov.posted = oldDownloadInfo.posted;
        }
        GalleryDetailScene.fillOldVersionStorageInfo(ov);
        showSingleOldVersionActions(currentDetail, ov);
    }

    private void showSmbUpdatePromptDialog(@NonNull GalleryDetail currentDetail,
                                           @NonNull GalleryDetailScene.OldVersion oldVersion) {
        new AlertDialog.Builder(context)
                .setTitle(R.string.gallery_update_smb_dialog_title)
                .setMessage(R.string.gallery_update_smb_dialog_message)
                .setPositiveButton(R.string.gallery_update_smb_direct_download, (dialog, which) -> {
                    dialog.dismiss();
                    MainActivity activity = (MainActivity) (context instanceof MainActivity ? context : detailScene.getActivity2());
                    if (activity != null) {
                        CommonOperations.startDownload(activity, currentDetail, false);
                    }
                })
                .setNeutralButton(R.string.gallery_old_version_view_in_download, (dialog, which) -> {
                    dialog.dismiss();
                    Bundle args = new Bundle();
                    args.putLong(DownloadsScene.KEY_GID, oldVersion.gid);
                    detailScene.startScene(new Announcer(DownloadsScene.class).setArgs(args));
                })
                .setNegativeButton(R.string.cancel, (dialog, which) -> dialog.dismiss())
                .show();
    }

    private void startUpdateOldVersion(@NonNull GalleryDetail currentDetail,
                                       @NonNull GalleryDetailScene.OldVersion oldVersion) {
        GalleryDetail oldDetail = oldVersion.galleryDetail;
        if (oldDetail == null && oldVersion.downloadInfo != null) {
            oldDetail = new GalleryDetail();
            oldDetail.gid = oldVersion.downloadInfo.gid;
            oldDetail.token = oldVersion.downloadInfo.token;
            oldDetail.title = oldVersion.downloadInfo.title;
            oldDetail.pages = oldVersion.downloadInfo.pages;
            oldDetail.thumb = oldVersion.downloadInfo.thumb;
            oldDetail.category = oldVersion.downloadInfo.category;
            oldDetail.uploader = oldVersion.downloadInfo.uploader;
            oldDetail.posted = oldVersion.downloadInfo.posted;
        }

        if (oldDetail != null && oldDetail.pages <= 0) {
            if (oldVersion.downloadInfo != null) {
                GalleryDetailScene.ensureDownloadInfoPages(context, oldVersion.downloadInfo);
                if (oldVersion.downloadInfo.pages > 0) {
                    oldDetail.pages = oldVersion.downloadInfo.pages;
                }
            }
            if (oldDetail.pages <= 0) {
                SpiderInfo si = SpiderInfo.getSpiderInfo(oldDetail);
                if (si != null && si.pages > 0) {
                    oldDetail.pages = si.pages;
                    if (oldVersion.downloadInfo != null) {
                        oldVersion.downloadInfo.pages = si.pages;
                    }
                }
            }
        }

        NewVersion newVersion = new NewVersion();
        newVersion.versionUrl = EhUrl.getGalleryDetailUrl(currentDetail.gid, currentDetail.token);
        newVersion.versionName = EhUtils.getSuitableTitle(currentDetail);

        showUpdateModeDialog(oldDetail, newVersion, oldVersion.downloadInfo, currentDetail);
    }

    /**
     * 显示操作选择对话框：已下载直接校验存储并进入更新模式选择（精简层级），未下载则直接查看新版本详情
     */
    private void showActionChoiceDialog(NewVersion newVersion, boolean isDownloaded) {
        if (currentDialog != null) {
            currentDialog.dismiss();
        }
        if (isDownloaded) {
            proceedToUpdateAfterSmbCheck(newVersion);
            return;
        }
        String[] items = new String[]{
                context.getString(R.string.gallery_update_view_detail)
        };
        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle(R.string.new_version)
                .setItems(items, (dialog, which) -> {
                    dialog.dismiss();
                    Announcer announcer = createAnnouncerFromClipboardUrl(newVersion.versionUrl);
                    detailScene.startScene(announcer);
                });
        currentDialog = builder.create();
        currentDialog.show();
    }

    private void proceedToUpdateAfterSmbCheck(NewVersion newVersion) {
        // 检查当前画廊（即待更新的旧版本）是否在 SMB 上
        boolean isOnSmb = SmbStorageTracker.INSTANCE.isOnSmb(galleryDetail.gid);
        StorageDetector.StorageLocation loc = StorageDetector.StorageLocation.UNKNOWN;
        DownloadManager dm = EhApplication.getDownloadManager(context.getApplicationContext());
        DownloadInfo di = dm != null ? dm.getDownloadInfo(galleryDetail.gid) : null;
        if (di != null) {
            loc = StorageDetector.detectCached(di);
        }
        boolean isPureSmb = (loc == StorageDetector.StorageLocation.SMB)
                || (loc == StorageDetector.StorageLocation.UNKNOWN && isOnSmb);
        if (isPureSmb) {
            new AlertDialog.Builder(context)
                    .setTitle(R.string.gallery_update_smb_dialog_title)
                    .setMessage(R.string.gallery_update_smb_dialog_message)
                    .setPositiveButton(R.string.gallery_update_smb_view_new, (d, w) -> {
                        d.dismiss();
                        Announcer announcer = createAnnouncerFromClipboardUrl(newVersion.versionUrl);
                        if (announcer != null) {
                            detailScene.startScene(announcer);
                        }
                    })
                    .setNeutralButton(R.string.gallery_old_version_view_in_download, (d, w) -> {
                        d.dismiss();
                        Bundle args = new Bundle();
                        args.putLong(DownloadsScene.KEY_GID, galleryDetail.gid);
                        detailScene.startScene(new Announcer(DownloadsScene.class).setArgs(args));
                    })
                    .setNegativeButton(R.string.cancel, (d, w) -> d.dismiss())
                    .show();
            return;
        }
        if (loc == StorageDetector.StorageLocation.BOTH) {
            new AlertDialog.Builder(context)
                    .setTitle(R.string.gallery_update_smb_both_title)
                    .setMessage(R.string.gallery_update_smb_both_message)
                    .setPositiveButton(R.string.gallery_update_continue, (d, w) -> {
                        d.dismiss();
                        showUpdateModeDialog(newVersion);
                    })
                    .setNegativeButton(R.string.cancel, (d, w) -> d.dismiss())
                    .show();
            return;
        }
        // 更新下载 — 显示更新模式选择
        showUpdateModeDialog(newVersion);
    }

    /**
     * 显示更新模式选择对话框
     */
    private void showUpdateModeDialog(NewVersion newVersion) {
        DownloadManager dm = EhApplication.getDownloadManager(context.getApplicationContext());
        DownloadInfo di = dm != null && this.galleryDetail != null ? dm.getDownloadInfo(this.galleryDetail.gid) : null;
        if (di != null) {
            GalleryDetailScene.ensureDownloadInfoPages(context, di);
            if (di.pages <= 0 && this.galleryDetail != null && this.galleryDetail.pages > 0) {
                di.pages = this.galleryDetail.pages;
            }
        }
        showUpdateModeDialog(this.galleryDetail, newVersion, di, null);
    }

    private void showUpdateModeDialog(GalleryDetail targetOldDetail,
                                      NewVersion newVersion,
                                      @Nullable DownloadInfo targetOldInfo,
                                      @Nullable GalleryDetail newDetail) {
        showUpdateModeDialog(targetOldDetail, newVersion, targetOldInfo, newDetail, null);
    }

    private void showUpdateModeDialog(GalleryDetail targetOldDetail,
                                      NewVersion newVersion,
                                      @Nullable DownloadInfo targetOldInfo,
                                      @Nullable GalleryDetail newDetail,
                                      @Nullable PendingModeDialogState restoreState) {
        if (currentDialog != null) {
            currentDialog.dismiss();
        }

        DownloadManager dm = EhApplication.getDownloadManager(context);
        DownloadInfo resolvedOldInfo = targetOldInfo != null ? targetOldInfo :
                (dm != null && targetOldDetail != null ? dm.getDownloadInfo(targetOldDetail.gid) : null);
        if (resolvedOldInfo != null) {
            GalleryDetailScene.ensureDownloadInfoPages(context, resolvedOldInfo);
            if (targetOldDetail != null && targetOldDetail.pages <= 0 && resolvedOldInfo.pages > 0) {
                targetOldDetail.pages = resolvedOldInfo.pages;
            }
        }
        if (targetOldDetail != null && targetOldDetail.pages <= 0) {
            SpiderInfo si = SpiderInfo.getSpiderInfo(targetOldDetail);
            if (si != null && si.pages > 0) {
                targetOldDetail.pages = si.pages;
                if (resolvedOldInfo != null) {
                    resolvedOldInfo.pages = si.pages;
                }
            }
        }

        View dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_gallery_update_mode, null);
        TextView tvPageSummary = dialogView.findViewById(R.id.tv_update_page_summary);
        RadioGroup modeGroup = dialogView.findViewById(R.id.update_mode_group);
        View customLayout = dialogView.findViewById(R.id.custom_mode_layout);
        EditText etOldStart = dialogView.findViewById(R.id.et_old_start);
        EditText etOldEnd = dialogView.findViewById(R.id.et_old_end);
        EditText etNewStart = dialogView.findViewById(R.id.et_new_start);
        EditText etNewEnd = dialogView.findViewById(R.id.et_new_end);

        final GalleryDetail[] loadedNewDetail = new GalleryDetail[]{ newDetail };
        final int oldPagesCount = targetOldDetail != null ? targetOldDetail.pages : 0;
        if (tvPageSummary != null && oldPagesCount > 0) {
            tvPageSummary.setVisibility(View.VISIBLE);
            updatePageSummaryView(tvPageSummary, oldPagesCount, loadedNewDetail[0]);
            if (loadedNewDetail[0] == null && newVersion != null && newVersion.versionUrl != null) {
                new Thread(() -> {
                    try {
                        OkHttpClient client = EhApplication.getOkHttpClient(context.getApplicationContext());
                        GalleryDetail fetched = EhEngine.getGalleryDetail(null, client, newVersion.versionUrl);
                        if (fetched != null) {
                            tvPageSummary.post(() -> {
                                if (loadedNewDetail[0] == null) {
                                    loadedNewDetail[0] = fetched;
                                }
                                updatePageSummaryView(tvPageSummary, oldPagesCount, loadedNewDetail[0]);
                            });
                        }
                    } catch (Throwable ignored) {
                    }
                }).start();
            }
        }

        if (targetOldDetail != null && targetOldDetail.pages > 0) {
            etOldEnd.setHint(String.valueOf(targetOldDetail.pages));
        }

        if (restoreState != null) {
            modeGroup.check(getRadioIdForMode(restoreState.selectedMode));
            customLayout.setVisibility(restoreState.selectedMode == MODE_CUSTOM ? View.VISIBLE : View.GONE);
            etOldStart.setText(restoreState.oldStartText);
            etOldEnd.setText(restoreState.oldEndText);
            etNewStart.setText(restoreState.newStartText);
            etNewEnd.setText(restoreState.newEndText);
        } else {
            // 默认选中"更新后方"
            modeGroup.check(R.id.mode_update_back);
            customLayout.setVisibility(View.GONE);
        }

        // 切换自定义模式时显示/隐藏输入区域
        modeGroup.setOnCheckedChangeListener((group, checkedId) -> {
            customLayout.setVisibility(checkedId == R.id.mode_custom ? View.VISIBLE : View.GONE);
        });

        // 自动计算新版结束页：newEnd = newStart + (oldEnd - oldStart)
        TextWatcher autoCalcWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                int oldStart = parseIntSafe(etOldStart.getText().toString(), 0);
                int oldEnd = parseIntSafe(etOldEnd.getText().toString(), 0);
                int newStart = parseIntSafe(etNewStart.getText().toString(), 0);
                if (oldStart > 0 && oldEnd >= oldStart && newStart > 0) {
                    etNewEnd.setText(String.valueOf(newStart + (oldEnd - oldStart)));
                }
            }
        };
        etOldStart.addTextChangedListener(autoCalcWatcher);
        etOldEnd.addTextChangedListener(autoCalcWatcher);
        etNewStart.addTextChangedListener(autoCalcWatcher);

        View btnComparePreviews = dialogView.findViewById(R.id.btn_compare_previews);
        if (btnComparePreviews != null) {
            btnComparePreviews.setOnClickListener(v -> {
                if (targetOldDetail == null) return;
                if (resolvedOldInfo != null) {
                    if (targetOldDetail.pages <= 0 && resolvedOldInfo.pages > 0) {
                        targetOldDetail.pages = resolvedOldInfo.pages;
                    }
                    if (targetOldDetail.token == null && resolvedOldInfo.token != null) {
                        targetOldDetail.token = resolvedOldInfo.token;
                    }
                }
                final GalleryUpdatePreviewCompareDialog[] compareDialogRef = new GalleryUpdatePreviewCompareDialog[1];
                compareDialogRef[0] = new GalleryUpdatePreviewCompareDialog(
                        context, targetOldDetail, newVersion, loadedNewDetail[0], resolvedOldInfo,
                        new GalleryUpdatePreviewCompareDialog.OnMappingSelectedListener() {
                            @Override
                            public void onMappingSelected(int oldStart, int oldEnd, int newStart, int newEnd) {
                                if (loadedNewDetail[0] == null && compareDialogRef[0] != null && compareDialogRef[0].getNewDetail() != null) {
                                    loadedNewDetail[0] = compareDialogRef[0].getNewDetail();
                                    if (tvPageSummary != null && oldPagesCount > 0) {
                                        updatePageSummaryView(tvPageSummary, oldPagesCount, loadedNewDetail[0]);
                                    }
                                }
                                modeGroup.check(R.id.mode_custom);
                                etOldStart.setText(String.valueOf(oldStart));
                                etOldEnd.setText(String.valueOf(oldEnd));
                                etNewStart.setText(String.valueOf(newStart));
                                etNewEnd.setText(String.valueOf(newEnd));
                                if (resolvedOldInfo != null && targetOldDetail != null && targetOldDetail.pages > 0) {
                                    resolvedOldInfo.pages = targetOldDetail.pages;
                                }
                            }

                            @Override
                            public void onSmartIncrementalSelected(@NonNull Map<Integer, Integer> pageMapping, int newTotalPages) {
                                if (loadedNewDetail[0] == null && compareDialogRef[0] != null && compareDialogRef[0].getNewDetail() != null) {
                                    loadedNewDetail[0] = compareDialogRef[0].getNewDetail();
                                }
                                if (resolvedOldInfo != null && resolvedOldInfo.pages <= 0 && targetOldDetail != null && targetOldDetail.pages > 0) {
                                    resolvedOldInfo.pages = targetOldDetail.pages;
                                }
                                UpdateRequest request = new UpdateRequest(MODE_SMART_INCREMENTAL, newVersion, resolvedOldInfo);
                                request.smartPageMapping = pageMapping;
                                request.smartNewTotalPages = newTotalPages;
                                request.cachedNewDetail = loadedNewDetail[0];
                                if (currentDialog != null && currentDialog.isShowing()) {
                                    currentDialog.dismiss();
                                }
                                // 对比弹窗内已展示复用/下载数量并经过用户确认，直接触发更新，减少冗余弹窗
                                if (updateConfirmListener != null) {
                                    updateConfirmListener.onUpdateConfirm(request);
                                }
                            }
                        });
                compareDialogRef[0].show();
            });
        }

        GalleryInfo currentSceneInfo = detailScene.getGalleryInfo();
        boolean isOnNewVersionPage = (newDetail != null)
                || (currentSceneInfo != null && targetOldDetail != null && currentSceneInfo.gid != targetOldDetail.gid);

        int neutralBtnTextRes = isOnNewVersionPage
                ? R.string.gallery_old_version_view_detail
                : R.string.gallery_update_view_detail;
        String detailUrlToOpen = null;
        if (isOnNewVersionPage) {
            String oldToken = targetOldDetail != null && !TextUtils.isEmpty(targetOldDetail.token)
                    ? targetOldDetail.token
                    : (resolvedOldInfo != null ? resolvedOldInfo.token : null);
            if (targetOldDetail != null && targetOldDetail.gid > 0 && !TextUtils.isEmpty(oldToken)) {
                detailUrlToOpen = EhUrl.getGalleryDetailUrl(targetOldDetail.gid, oldToken);
            }
        } else if (newVersion != null) {
            detailUrlToOpen = newVersion.versionUrl;
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle(R.string.gallery_update_mode_title)
                .setView(dialogView);

        if (!TextUtils.isEmpty(detailUrlToOpen)) {
            final String targetUrl = detailUrlToOpen;
            builder.setNeutralButton(neutralBtnTextRes, (dialog, which) -> {
                pendingModeState = new PendingModeDialogState(
                        targetOldDetail,
                        newVersion,
                        resolvedOldInfo,
                        loadedNewDetail[0],
                        getSelectedMode(modeGroup),
                        etOldStart.getText().toString(),
                        etOldEnd.getText().toString(),
                        etNewStart.getText().toString(),
                        etNewEnd.getText().toString()
                );
                dialog.dismiss();
                Announcer announcer = createAnnouncerFromClipboardUrl(targetUrl);
                if (announcer != null) {
                    announcer.setRequestCode(detailScene, GalleryDetailScene.REQUEST_CODE_VIEW_UPDATE_TARGET_DETAIL);
                    detailScene.startScene(announcer);
                } else {
                    pendingModeState = null;
                }
            });
        }

        builder.setNegativeButton(R.string.cancel, (dialog, which) -> dialog.dismiss())
                .setPositiveButton(R.string.gallery_update_next, (dialog, which) -> {
                    int mode = getSelectedMode(modeGroup);
                    if (resolvedOldInfo != null && resolvedOldInfo.pages <= 0 && targetOldDetail != null && targetOldDetail.pages > 0) {
                        resolvedOldInfo.pages = targetOldDetail.pages;
                    }
                    UpdateRequest request = new UpdateRequest(mode, newVersion, resolvedOldInfo);
                    request.cachedNewDetail = loadedNewDetail[0];
                    if (mode == MODE_CUSTOM) {
                        request.customOldStart = parseIntSafe(etOldStart.getText().toString(), 1);
                        request.customOldEnd = parseIntSafe(etOldEnd.getText().toString(), 1);
                        request.customNewStart = parseIntSafe(etNewStart.getText().toString(), 1);
                        request.customNewEnd = parseIntSafe(etNewEnd.getText().toString(), 1);
                        // 验证自定义模式的页数范围
                        String error = validateCustomRange(request, targetOldDetail != null ? targetOldDetail.pages : 0);
                        if (error != null) {
                            // 不关闭对话框，显示错误提示
                            new AlertDialog.Builder(context)
                                    .setMessage(error)
                                    .setPositiveButton(android.R.string.ok, null)
                                    .show();
                            return;
                        }
                    }
                    PendingModeDialogState backState = new PendingModeDialogState(
                            targetOldDetail,
                            newVersion,
                            resolvedOldInfo,
                            loadedNewDetail[0],
                            mode,
                            etOldStart.getText().toString(),
                            etOldEnd.getText().toString(),
                            etNewStart.getText().toString(),
                            etNewEnd.getText().toString()
                    );
                    dialog.dismiss();
                    showConfirmDialog(request, targetOldDetail, backState);
                });
        currentDialog = builder.create();
        currentDialog.show();
    }

    private void updatePageSummaryView(@NonNull TextView tv, int oldPages, @Nullable GalleryDetail newDetail) {
        if (newDetail == null || newDetail.pages <= 0) {
            tv.setText(context.getString(R.string.gallery_update_page_summary_loading, oldPages));
            tv.setTextColor(AttrResources.getAttrColor(context, android.R.attr.textColorSecondary));
        } else if (newDetail.pages < oldPages) {
            tv.setText(context.getString(R.string.gallery_update_page_summary_fewer_warning, oldPages, newDetail.pages));
            tv.setTextColor(0xFFFF9800);
        } else {
            tv.setText(context.getString(R.string.gallery_update_page_summary, oldPages, newDetail.pages));
            tv.setTextColor(AttrResources.getAttrColor(context, androidx.appcompat.R.attr.colorPrimary));
        }
    }

    private int getSelectedMode(RadioGroup group) {
        int checkedId = group.getCheckedRadioButtonId();
        if (checkedId == R.id.mode_update_back) return MODE_UPDATE_BACK;
        if (checkedId == R.id.mode_update_front) return MODE_UPDATE_FRONT;
        if (checkedId == R.id.mode_full_replace) return MODE_FULL_REPLACE;
        if (checkedId == R.id.mode_custom) return MODE_CUSTOM;
        return MODE_UPDATE_BACK;
    }

    private int getRadioIdForMode(int mode) {
        switch (mode) {
            case MODE_UPDATE_FRONT: return R.id.mode_update_front;
            case MODE_FULL_REPLACE: return R.id.mode_full_replace;
            case MODE_CUSTOM: return R.id.mode_custom;
            case MODE_UPDATE_BACK:
            default:
                return R.id.mode_update_back;
        }
    }

    public void markPendingModeDialogRestoreReady() {
        if (pendingModeState != null) {
            pendingModeState.readyToRestore = true;
        }
    }

    public void restorePendingModeDialogIfNeeded() {
        if (pendingModeState == null || !pendingModeState.readyToRestore) {
            return;
        }
        PendingModeDialogState state = pendingModeState;
        pendingModeState = null;
        showUpdateModeDialog(state.targetOldDetail, state.newVersion, state.targetOldInfo, state.newDetail, state);
    }

    static final class UpdateImpactSummary {
        final int reuseCount;
        final int downloadCount;
        final int deleteCount;
        final boolean isDestructive;

        UpdateImpactSummary(int reuseCount, int downloadCount, int deleteCount, boolean isDestructive) {
            this.reuseCount = reuseCount;
            this.downloadCount = downloadCount;
            this.deleteCount = deleteCount;
            this.isDestructive = isDestructive;
        }
    }

    @NonNull
    static UpdateImpactSummary computeUpdateImpact(@NonNull UpdateRequest request, int oldPages, int newPages) {
        int safeOld = Math.max(0, oldPages);
        switch (request.mode) {
            case MODE_UPDATE_BACK:
                if (newPages <= 0) {
                    return new UpdateImpactSummary(-1, -1, -1, false);
                }
                return new UpdateImpactSummary(
                        Math.min(safeOld, newPages),
                        Math.max(0, newPages - safeOld),
                        Math.max(0, safeOld - newPages),
                        false
                );

            case MODE_UPDATE_FRONT:
                if (newPages <= 0) {
                    return new UpdateImpactSummary(-1, -1, -1, false);
                }
                if (newPages > safeOld) {
                    return new UpdateImpactSummary(safeOld, newPages - safeOld, 0, false);
                }
                return new UpdateImpactSummary(
                        newPages,
                        0,
                        Math.max(0, safeOld - newPages),
                        false
                );

            case MODE_CUSTOM: {
                int kept = Math.max(0, request.customOldEnd - request.customOldStart + 1);
                int del = Math.max(0, safeOld - kept);
                int down = newPages > 0 ? Math.max(0, newPages - kept) : -1;
                return new UpdateImpactSummary(kept, down, del, false);
            }

            case MODE_SMART_INCREMENTAL: {
                int reuse = request.smartPageMapping != null ? request.smartPageMapping.size() : 0;
                int del = Math.max(0, safeOld - reuse);
                int totalNew = newPages > 0 ? newPages : Math.max(0, request.smartNewTotalPages);
                int down = totalNew > 0 ? Math.max(0, totalNew - reuse) : -1;
                return new UpdateImpactSummary(reuse, down, del, false);
            }

            case MODE_FULL_REPLACE:
                return new UpdateImpactSummary(0, newPages > 0 ? newPages : -1, safeOld, true);

            default:
                return new UpdateImpactSummary(-1, -1, -1, false);
        }
    }

    /**
     * 显示预览确认对话框
     */
    private void showConfirmDialog(UpdateRequest request, GalleryDetail oldDetail) {
        showConfirmDialog(request, oldDetail, null);
    }

    private void showConfirmDialog(@NonNull UpdateRequest request,
                                   @Nullable GalleryDetail oldDetail,
                                   @Nullable PendingModeDialogState backState) {
        if (currentDialog != null) {
            currentDialog.dismiss();
        }
        if (oldDetail == null) return;
        if (oldDetail.pages <= 0 && request.targetOldInfo != null && request.targetOldInfo.pages > 0) {
            oldDetail.pages = request.targetOldInfo.pages;
        }

        final int oldPages = Math.max(0, oldDetail.pages);
        final boolean isDarkTheme = !AttrResources.getAttrBoolean(context, androidx.appcompat.R.attr.isLightTheme);
        final boolean isFullReplace = request.mode == MODE_FULL_REPLACE;

        View view = LayoutInflater.from(context).inflate(R.layout.dialog_gallery_update_confirm, null);
        TextView tvOldMeta = view.findViewById(R.id.tv_confirm_old_meta);
        TextView tvStorageBadge = view.findViewById(R.id.tv_confirm_storage_badge);
        TextView tvOldTitle = view.findViewById(R.id.tv_confirm_old_title);
        TextView tvPageDelta = view.findViewById(R.id.tv_confirm_page_delta);
        TextView tvNewMeta = view.findViewById(R.id.tv_confirm_new_meta);
        TextView tvNewTitle = view.findViewById(R.id.tv_confirm_new_title);
        View layoutImpact = view.findViewById(R.id.layout_confirm_impact);
        TextView tvMode = view.findViewById(R.id.tv_confirm_mode);
        TextView tvImpactDesc = view.findViewById(R.id.tv_confirm_impact_desc);
        View layoutCounts = view.findViewById(R.id.layout_confirm_counts);
        TextView tvCountReuse = view.findViewById(R.id.tv_confirm_count_reuse);
        TextView tvCountDownload = view.findViewById(R.id.tv_confirm_count_download);
        TextView tvCountDelete = view.findViewById(R.id.tv_confirm_count_delete);
        TextView tvReadingSync = view.findViewById(R.id.tv_confirm_reading_sync);
        TextView tvCbzNotice = view.findViewById(R.id.tv_confirm_cbz_notice);

        tvOldMeta.setText(context.getString(R.string.gallery_update_confirm_meta_with_pages, oldDetail.gid, oldPages));
        tvOldTitle.setText(EhUtils.getSuitableTitle(oldDetail));

        final long parsedNewGid;
        GalleryDetailUrlParser.Result parsedNew = request.newVersion != null && request.newVersion.versionUrl != null
                ? GalleryDetailUrlParser.parse(request.newVersion.versionUrl, false)
                : null;
        if (parsedNew != null && parsedNew.gid > 0) {
            parsedNewGid = parsedNew.gid;
        } else if (request.cachedNewDetail != null && request.cachedNewDetail.gid > 0) {
            parsedNewGid = request.cachedNewDetail.gid;
        } else {
            parsedNewGid = -1L;
        }

        final int warningTextColor = isDarkTheme ? 0xFFFFB74D : 0xFFE65100;
        final int dangerTextColor = isDarkTheme ? 0xFFEF5350 : 0xFFD32F2F;
        final int primaryAccentColor = AttrResources.getAttrColor(context, androidx.appcompat.R.attr.colorPrimary);
        final int secondaryTextColor = AttrResources.getAttrColor(context, android.R.attr.textColorSecondary);

        if (isFullReplace) {
            layoutImpact.setBackgroundResource(R.drawable.bg_update_confirm_warning);
            tvMode.setTextColor(dangerTextColor);
        }
        tvMode.setText(context.getString(R.string.gallery_update_confirm_mode_line, getModeName(request.mode)));
        tvCbzNotice.setTextColor(warningTextColor);

        final int[] resolvedOldStartPage = new int[]{ -1 };

        Runnable refreshDynamicViews = () -> {
            GalleryDetail newDetail = request.cachedNewDetail;
            int newPages = (newDetail != null && newDetail.pages > 0) ? newDetail.pages
                    : (request.mode == MODE_SMART_INCREMENTAL && request.smartNewTotalPages > 0 ? request.smartNewTotalPages : 0);
            long displayNewGid = (newDetail != null && newDetail.gid > 0) ? newDetail.gid : parsedNewGid;

            // 1. 新版卡片与页数对比条
            if (newPages > 0) {
                if (displayNewGid > 0) {
                    tvNewMeta.setText(context.getString(R.string.gallery_update_confirm_meta_with_pages, displayNewGid, newPages));
                } else {
                    tvNewMeta.setText(context.getString(R.string.gallery_update_new_version_label, newPages));
                }
                if (newPages > oldPages) {
                    tvPageDelta.setText(context.getString(R.string.gallery_update_confirm_delta_added, oldPages, newPages, newPages - oldPages));
                    tvPageDelta.setTextColor(primaryAccentColor);
                } else if (newPages < oldPages) {
                    tvPageDelta.setText(context.getString(R.string.gallery_update_confirm_delta_fewer, oldPages, newPages, oldPages - newPages));
                    tvPageDelta.setTextColor(warningTextColor);
                } else {
                    tvPageDelta.setText(context.getString(R.string.gallery_update_confirm_delta_same, oldPages, newPages));
                    tvPageDelta.setTextColor(secondaryTextColor);
                }
            } else {
                if (displayNewGid > 0) {
                    tvNewMeta.setText(context.getString(R.string.gallery_update_confirm_meta_loading, displayNewGid));
                } else {
                    tvNewMeta.setText(R.string.gallery_update_confirm_meta_no_gid);
                }
                tvPageDelta.setText(context.getString(R.string.gallery_update_confirm_delta_loading, oldPages));
                tvPageDelta.setTextColor(secondaryTextColor);
            }
            String newTitleText = newDetail != null ? EhUtils.getSuitableTitle(newDetail)
                    : (request.newVersion != null ? request.newVersion.versionName : "");
            tvNewTitle.setText(newTitleText);

            // 2. 模式量化影响摘要
            UpdateImpactSummary impact = computeUpdateImpact(request, oldPages, newPages);
            tvImpactDesc.setText(buildConfirmImpactText(request, oldPages, newPages, impact));
            if (isFullReplace) {
                tvImpactDesc.setTextColor(dangerTextColor);
            } else if (newPages > 0 && newPages < oldPages && impact.deleteCount > 0) {
                tvImpactDesc.setTextColor(warningTextColor);
            } else {
                tvImpactDesc.setTextColor(secondaryTextColor);
            }

            boolean showReuse = impact.reuseCount >= 0 && !isFullReplace;
            boolean showDownload = impact.downloadCount >= 0;
            boolean showDelete = impact.deleteCount > 0;
            if (showReuse || showDownload || showDelete) {
                layoutCounts.setVisibility(View.VISIBLE);
                if (showReuse) {
                    tvCountReuse.setVisibility(View.VISIBLE);
                    tvCountReuse.setText(context.getString(R.string.gallery_update_confirm_pill_reuse, impact.reuseCount));
                    tvCountReuse.setTextColor(isDarkTheme ? 0xFF4DB6AC : 0xFF00796B);
                } else {
                    tvCountReuse.setVisibility(View.GONE);
                }
                if (showDownload) {
                    tvCountDownload.setVisibility(View.VISIBLE);
                    tvCountDownload.setText(context.getString(R.string.gallery_update_confirm_pill_download, impact.downloadCount));
                    tvCountDownload.setTextColor(secondaryTextColor);
                } else {
                    tvCountDownload.setVisibility(View.GONE);
                }
                if (showDelete) {
                    tvCountDelete.setVisibility(View.VISIBLE);
                    tvCountDelete.setText(context.getString(R.string.gallery_update_confirm_pill_delete, impact.deleteCount));
                    tvCountDelete.setTextColor(dangerTextColor);
                } else {
                    tvCountDelete.setVisibility(View.GONE);
                }
            } else {
                layoutCounts.setVisibility(View.GONE);
            }

            // 3. 阅读进度同步状态
            if (!Settings.getSyncReadingOnUpdate()) {
                tvReadingSync.setText(R.string.gallery_update_confirm_reading_sync_off);
            } else if (resolvedOldStartPage[0] > 0) {
                int targetPages = newPages > 0 ? newPages : Math.max(oldPages, resolvedOldStartPage[0] + 1);
                int mapped = GalleryUpdater.mapStartPage(resolvedOldStartPage[0], oldPages, targetPages, request);
                tvReadingSync.setText(context.getString(
                        R.string.gallery_update_confirm_reading_sync_mapped,
                        resolvedOldStartPage[0] + 1,
                        mapped + 1
                ));
            } else if (resolvedOldStartPage[0] == 0) {
                tvReadingSync.setText(R.string.gallery_update_confirm_reading_sync_unread);
            } else {
                tvReadingSync.setText(R.string.gallery_update_confirm_reading_sync_unread);
            }
        };

        refreshDynamicViews.run();

        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle(R.string.gallery_update_confirm_title)
                .setView(view)
                .setNegativeButton(R.string.cancel, (dialog, which) -> dialog.dismiss())
                .setPositiveButton(isFullReplace ? R.string.gallery_update_confirm_full_start : R.string.gallery_update_start, (dialog, which) -> {
                    dialog.dismiss();
                    if (updateConfirmListener != null) {
                        updateConfirmListener.onUpdateConfirm(request);
                    }
                });

        if (backState != null) {
            builder.setNeutralButton(R.string.gallery_update_previous, (dialog, which) -> {
                dialog.dismiss();
                showUpdateModeDialog(
                        backState.targetOldDetail,
                        backState.newVersion,
                        backState.targetOldInfo,
                        backState.newDetail,
                        backState
                );
            });
        }

        final AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> {
            if (isFullReplace) {
                Button posBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                if (posBtn != null) {
                    posBtn.setTextColor(dangerTextColor);
                }
            }
        });
        currentDialog = dialog;
        dialog.show();

        // 后台补充检查本地存储形式（CBZ/图片）、旧版阅读进度，以及按需补拉新版页数
        final GalleryInfo infoForDir = request.targetOldInfo != null ? request.targetOldInfo : oldDetail;
        final boolean needSyncReading = Settings.getSyncReadingOnUpdate();
        final Context appCtx = context.getApplicationContext();
        IoThreadPoolExecutor.getInstance().execute(() -> {
            UniFile oldDir = SpiderDen.getGalleryDownloadDir(infoForDir);
            final boolean isCbz = oldDir != null && CbzUtils.isCbzMode(oldDir);
            final int oldStart = needSyncReading ? GalleryUpdater.readOldStartPage(appCtx, infoForDir, oldDir) : 0;
            view.post(() -> {
                if (currentDialog != dialog || !dialog.isShowing()) {
                    return;
                }
                if (oldDir != null && oldDir.isDirectory()) {
                    tvStorageBadge.setVisibility(View.VISIBLE);
                    tvStorageBadge.setText(isCbz ? R.string.gallery_update_confirm_storage_cbz : R.string.gallery_update_confirm_storage_images);
                }
                tvCbzNotice.setVisibility((!isFullReplace && isCbz) ? View.VISIBLE : View.GONE);
                resolvedOldStartPage[0] = oldStart;
                refreshDynamicViews.run();
            });
        });

        if (request.cachedNewDetail == null && request.newVersion != null && request.newVersion.versionUrl != null) {
            IoThreadPoolExecutor.getInstance().execute(() -> {
                try {
                    OkHttpClient client = EhApplication.getOkHttpClient(appCtx);
                    GalleryDetail fetched = EhEngine.getGalleryDetail(null, client, request.newVersion.versionUrl);
                    if (fetched != null) {
                        view.post(() -> {
                            if (currentDialog != dialog || !dialog.isShowing()) {
                                return;
                            }
                            if (request.cachedNewDetail == null) {
                                request.cachedNewDetail = fetched;
                            }
                            if (backState != null && backState.newDetail == null) {
                                backState.newDetail = fetched;
                            }
                            refreshDynamicViews.run();
                        });
                    }
                } catch (Throwable ignored) {
                }
            });
        }
    }

    @NonNull
    private String buildConfirmImpactText(@NonNull UpdateRequest request,
                                          int oldPages,
                                          int newPages,
                                          @NonNull UpdateImpactSummary impact) {
        switch (request.mode) {
            case MODE_UPDATE_BACK:
                if (newPages <= 0) {
                    return context.getString(R.string.gallery_update_desc_back, oldPages);
                }
                if (newPages > oldPages) {
                    return context.getString(R.string.gallery_update_confirm_impact_back_add, impact.reuseCount, impact.downloadCount);
                }
                if (newPages == oldPages) {
                    return context.getString(R.string.gallery_update_confirm_impact_back_same, impact.reuseCount);
                }
                return context.getString(R.string.gallery_update_confirm_impact_back_trim, impact.reuseCount, impact.deleteCount);

            case MODE_UPDATE_FRONT:
                if (newPages <= 0) {
                    return context.getString(R.string.gallery_update_desc_front, oldPages);
                }
                if (newPages > oldPages) {
                    return context.getString(R.string.gallery_update_confirm_impact_front_add, oldPages, impact.downloadCount);
                }
                return context.getString(R.string.gallery_update_confirm_impact_front_trim, impact.reuseCount, impact.deleteCount);

            case MODE_FULL_REPLACE:
                if (newPages > 0) {
                    return context.getString(R.string.gallery_update_confirm_impact_full, oldPages, newPages);
                }
                return context.getString(R.string.gallery_update_confirm_impact_full_loading, oldPages);

            case MODE_CUSTOM:
                return context.getString(R.string.gallery_update_confirm_impact_custom,
                        request.customOldStart, request.customOldEnd,
                        request.customNewStart, request.customNewEnd);

            case MODE_SMART_INCREMENTAL:
                return context.getString(R.string.gallery_update_desc_smart_incremental,
                        Math.max(0, impact.reuseCount), Math.max(0, impact.downloadCount));

            default:
                return "";
        }
    }

    private String getModeName(int mode) {
        switch (mode) {
            case MODE_UPDATE_BACK: return context.getString(R.string.gallery_update_mode_back);
            case MODE_UPDATE_FRONT: return context.getString(R.string.gallery_update_mode_front);
            case MODE_FULL_REPLACE: return context.getString(R.string.gallery_update_mode_full);
            case MODE_CUSTOM: return context.getString(R.string.gallery_update_mode_custom);
            case MODE_SMART_INCREMENTAL: return context.getString(R.string.gallery_update_mode_smart_incremental);
            default: return "";
        }
    }

    /**
     * 验证自定义模式的页数范围
     * @return 错误信息，null 表示验证通过
     */
    private String validateCustomRange(UpdateRequest request, int oldPages) {
        if (request.customOldStart <= 0 || request.customOldEnd < request.customOldStart) {
            return context.getString(R.string.gallery_update_error_invalid_old_range);
        }
        if (request.customNewStart <= 0 || request.customNewEnd < request.customNewStart) {
            return context.getString(R.string.gallery_update_error_invalid_new_range);
        }
        int oldCount = request.customOldEnd - request.customOldStart + 1;
        int newCount = request.customNewEnd - request.customNewStart + 1;
        if (oldCount != newCount) {
            return context.getString(R.string.gallery_update_error_page_mismatch, oldCount, newCount);
        }
        // 检查旧版页数范围是否超出实际页数
        if (oldPages > 0 && request.customOldEnd > oldPages) {
            return context.getString(R.string.gallery_update_error_old_exceeds, request.customOldEnd, oldPages);
        }
        return null;
    }

    private int parseIntSafe(String s, int defaultVal) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }

    public void dismiss() {
        if (currentDialog != null) {
            currentDialog.dismiss();
            currentDialog = null;
        }
    }
}
