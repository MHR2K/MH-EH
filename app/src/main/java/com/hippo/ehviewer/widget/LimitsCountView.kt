package com.hippo.ehviewer.widget

import android.animation.Animator
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.View.OnClickListener
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import com.github.ybq.android.spinkit.SpinKitView
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhClient
import com.hippo.ehviewer.client.EhRequest
import com.hippo.ehviewer.client.data.HomeDetail
import com.hippo.ehviewer.client.data.LimitsRecoveryTracker
import com.hippo.ehviewer.client.data.RecoveryRateResult

class LimitsCountView : FrameLayout {
    private val context: Context
    private var refreshIcon: ImageView? = null
    private var refreshing: SpinKitView? = null
    private var limitsCount: TextView? = null
    private var limitsRecoveryContainer: View? = null
    private var limitsRecoveryEta: TextView? = null
    private var limitsRecoveryEtaTime: TextView? = null
    private var limitsRecoveryRate: TextView? = null

    private var fromGallery: TextView? = null
    private var fromTorrent: TextView? = null
    private var fromDownload: TextView? = null
    private var fromHentai: TextView? = null

    //    private TextView currentPower;
    private var resetLimits: TextView? = null

    private var homeDetail: HomeDetail? = null

    private var onViewNeedGone: OnViewNeedGone? = null
    private var onViewNeedVisible: OnViewNeedVisible? = null

    var gone: Boolean = true

    private var animating = false
    private var isLoading = false
    private var autoRefreshActive = false
    private var sawActiveDownload = false
    private val autoRefreshHandler = Handler(Looper.getMainLooper())
    private val autoRefreshRunnable = Runnable { performAutoRefreshTick() }

    private var index = 4

    private val rows: MutableList<TextView?> = ArrayList()

    /**
     * 侧栏图片配额就绪后的回调。未登录、关闭显示或请求失败时不会调用。
     */
    fun interface ImageLimitsCallback {
        fun onImageLimits(text: String)
    }

    constructor(context: Context) : super(context) {
        this.context = context
        init(context)
    }

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs) {
        this.context = context
        init(context)
    }

    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) : super(
        context,
        attrs,
        defStyleAttr
    ) {
        this.context = context
        init(context)
    }

    constructor(
        context: Context,
        attrs: AttributeSet?,
        defStyleAttr: Int,
        defStyleRes: Int
    ) : super(context, attrs, defStyleAttr, defStyleRes) {
        this.context = context
        init(context)
    }

    private fun init(context: Context) {
        val inflater = LayoutInflater.from(context)
        inflater.inflate(R.layout.limits_count_main, this)
        val login = Settings.isLogin() && Settings.getShowEhLimits()
        if (!login) {
            this.visibility = GONE
            return
        }

        refreshIcon = findViewById(R.id.refresh_icon)
        refreshing = findViewById(R.id.refreshing)
        limitsCount = findViewById(R.id.limits_count)
        limitsRecoveryContainer = findViewById(R.id.limits_recovery_container)
        limitsRecoveryEta = findViewById(R.id.limits_recovery_eta)
        limitsRecoveryEtaTime = findViewById(R.id.limits_recovery_eta_time)
        limitsRecoveryRate = findViewById(R.id.limits_recovery_rate)
        fromGallery = findViewById(R.id.from_gallery)
        fromTorrent = findViewById(R.id.from_torrent)
        fromDownload = findViewById(R.id.from_download)
        fromHentai = findViewById(R.id.from_hentai)
        //        currentPower = findViewById(R.id.current_power);
        resetLimits = findViewById(R.id.reset_limits)


        rows.add(fromGallery)
        rows.add(fromTorrent)
        rows.add(fromDownload)
        rows.add(fromHentai)
        //        rows.add(currentPower);
        rows.add(resetLimits)

        setOnClickListener { view: View -> this.onClick(view) }

        resetLimits!!.setOnClickListener { view: View -> this.resetLimit(view) }
        limitsCount!!.setOnClickListener { view: View -> this.onClick(view) }
        refreshIcon!!.setOnClickListener { view: View -> this.onLoadData(view) }
        limitsRecoveryContainer?.setOnClickListener { view: View -> this.onLoadData(view) }

        if (onViewNeedGone == null) {
            onViewNeedGone = OnViewNeedGone()
        }
        if (onViewNeedVisible == null) {
            onViewNeedVisible = OnViewNeedVisible()
        }
    }

    private fun resetLimit(view: View) {
        if (homeDetail!!.resetCost() == 0L) {
            Toast.makeText(context, R.string.limit_unneed_reset, Toast.LENGTH_LONG).show()
            onLoadData(view)
            return
        }
        if (isLoading) {
            return
        }
        isLoading = true
        refreshIcon!!.visibility = GONE
        refreshing!!.visibility = VISIBLE
        val callback: EhClient.Callback<HomeDetail> = LimitsCountDataListener(context, view, isReset = true)

        val request = EhRequest()
            .setMethod(EhClient.METHOD_RESET_LIMIT)
            .setCallback(callback)
        EhApplication.getEhClient(context).execute(request)
    }

    /**
     * 读取侧栏已加载的图片配额。已有数据时立即回调；尚未加载则沿用首页请求，成功后再回调。
     * 未登录、关闭配额显示或请求失败时不回调，调用方应保留原有文案。
     */
    fun loadImageLimits(callback: ImageLimitsCallback) {
        val loaded = homeDetail
        if (loaded != null) {
            callback.onImageLimits(loaded.getCountGP(context))
            return
        }
        if (!Settings.isLogin() || !Settings.getShowEhLimits()) {
            return
        }
        if (refreshIcon == null || refreshing == null || limitsCount == null || isLoading) {
            return
        }
        isLoading = true
        refreshIcon!!.visibility = GONE
        refreshing!!.visibility = VISIBLE
        val request = EhRequest()
            .setMethod(EhClient.METHOD_GET_HOME)
            .setCallback(LimitsCountDataListener(context, callback))
        EhApplication.getEhClient(context).execute(request)
    }

    fun startAutoRefresh() {
        if (!Settings.isLogin() || !Settings.getShowEhLimits()) {
            stopAutoRefresh()
            return
        }
        if (refreshIcon == null || refreshing == null || limitsCount == null) {
            return
        }
        autoRefreshActive = true
        autoRefreshHandler.removeCallbacks(autoRefreshRunnable)
        if (EhApplication.peekDownloadManager(context) != null) {
            scheduleOrRunAutoRefresh()
        } else {
            EhApplication.whenDownloadManagerReady(context) {
                if (autoRefreshActive) {
                    scheduleOrRunAutoRefresh()
                }
            }
        }
    }

    fun stopAutoRefresh() {
        autoRefreshActive = false
        autoRefreshHandler.removeCallbacks(autoRefreshRunnable)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopAutoRefresh()
    }

    private fun scheduleOrRunAutoRefresh() {
        if (!autoRefreshActive || !Settings.isLogin() || !Settings.getShowEhLimits()) {
            return
        }
        val delay = LimitsRecoveryTracker.millisUntilNextAutoQuery(context, forceShortInterval = sawActiveDownload)
        autoRefreshHandler.removeCallbacks(autoRefreshRunnable)
        autoRefreshHandler.postDelayed(autoRefreshRunnable, delay)
    }

    private fun performAutoRefreshTick() {
        if (!autoRefreshActive || !Settings.isLogin() || !Settings.getShowEhLimits()) {
            return
        }
        val dm = EhApplication.peekDownloadManager(context)
        if (dm == null) {
            autoRefreshHandler.postDelayed(autoRefreshRunnable, LimitsRecoveryTracker.MIN_SAMPLE_INTERVAL_MS)
            return
        }
        if (!dm.isIdle) {
            sawActiveDownload = true
            autoRefreshHandler.postDelayed(autoRefreshRunnable, LimitsRecoveryTracker.MIN_SAMPLE_INTERVAL_MS)
            return
        }
        val detail = homeDetail
        val needQuery = detail == null || detail.used > 0L || sawActiveDownload
        if (needQuery && LimitsRecoveryTracker.shouldAutoQuery(context, forceShortInterval = sawActiveDownload) && !isLoading) {
            sawActiveDownload = false
            onLoadDataSilent()
            return
        }
        val nextDelay = if (detail != null && detail.used == 0L && !sawActiveDownload) {
            LimitsRecoveryTracker.CALIBRATION_INTERVAL_MS
        } else {
            LimitsRecoveryTracker.millisUntilNextAutoQuery(context, forceShortInterval = sawActiveDownload)
                .coerceAtLeast(LimitsRecoveryTracker.MIN_SAMPLE_INTERVAL_MS)
        }
        autoRefreshHandler.postDelayed(autoRefreshRunnable, nextDelay)
    }

    fun onLoadData(view: View, checkData: Boolean) {
        if (!Settings.isLogin()) {
            return
        }
        if (!Settings.getShowEhLimits()) {
            this.visibility = GONE
            return
        } else {
            this.visibility = VISIBLE
        }
        if (checkData && homeDetail != null) {
            val rateResult = LimitsRecoveryTracker.getCurrentRateResult(context)
            val display = updateRecoveryCard(rateResult)
            val dm = EhApplication.peekDownloadManager(context)
            val shouldVerifyZero = display?.isLocallyFull == true &&
                homeDetail!!.used > 0L &&
                dm != null &&
                dm.isIdle &&
                LimitsRecoveryTracker.shouldAutoQuery(context, forceShortInterval = true)
            if (shouldVerifyZero) {
                onLoadDataSilent()
            }
            return
        }
        if (refreshIcon == null || refreshing == null) {
            return
        }
        onLoadData(view)
    }

    private fun onLoadData(view: View) {
        if (isLoading) {
            return
        }
        isLoading = true
        refreshIcon!!.visibility = GONE
        refreshing!!.visibility = VISIBLE
        val callback: EhClient.Callback<HomeDetail>
        if (view === this) {
            callback = LimitsCountDataListener(context, view)
        } else {
            callback = LimitsCountDataListener(context)
        }
        val request = EhRequest()
            .setMethod(EhClient.METHOD_GET_HOME)
            .setCallback(callback)
        EhApplication.getEhClient(context).execute(request)
    }

    private fun onLoadDataSilent() {
        if (isLoading || refreshIcon == null || refreshing == null || limitsCount == null) {
            return
        }
        isLoading = true
        val request = EhRequest()
            .setMethod(EhClient.METHOD_GET_HOME)
            .setCallback(LimitsCountDataListener(context))
        EhApplication.getEhClient(context).execute(request)
    }

    private fun onClick(view: View) {
        try{
            if (homeDetail == null) {
                onLoadData(this)
                return
            }
            if (animating) {
                return
            }
            animating = true
            if (gone) {
                showNext()
            } else {
                removeNext()
            }
        }catch (e:Exception){
            e.printStackTrace();
        }
    }

    private fun showNext() {
        rows[index]!!.visibility = VISIBLE
        rows[index]!!.animate().translationZ(-50f).alpha(1f).setDuration(100)
            .setListener(onViewNeedVisible)
    }

    private fun removeNext() {
        rows[index]!!.animate().translationZ(0f).alpha(0f).setDuration(100)
            .setListener(onViewNeedGone)
    }

    private fun bindingData(rateResult: RecoveryRateResult) {
        fromGallery!!.text =
            resources.getString(R.string.from_gallery_visits, homeDetail!!.getFromGalleryVisits())
        fromTorrent!!.text =
            resources.getString(
                R.string.from_torrent_completions,
                homeDetail!!.getFromTorrentCompletions()
            )
        fromDownload!!.text =
            resources.getString(R.string.from_archive_download, homeDetail!!.getFromArchiveDownloads())
        fromHentai!!.text =
            resources.getString(R.string.from_hentai_home, homeDetail!!.getFromHentaiAtHome())
        //        currentPower.setText(getResources().getString(R.string.current_moderation_power, homeDetail.getCurrentModerationPower()));
        resetLimits!!.text = resources.getString(R.string.reset_cost, homeDetail!!.getResetCost())
        updateRecoveryCard(rateResult)
    }

    private fun updateRecoveryCard(rateResult: RecoveryRateResult): com.hippo.ehviewer.client.data.RecoveryDisplay? {
        val display = homeDetail?.getRecoveryDisplay(
            context = context,
            rateResult = rateResult,
            queryTimeMs = LimitsRecoveryTracker.getLastQueryTimeMs(context)
        )
        if (display != null) {
            limitsRecoveryEta?.text = display.etaText
            if (display.etaTimeText != null) {
                limitsRecoveryEtaTime?.text = display.etaTimeText
                limitsRecoveryEtaTime?.visibility = VISIBLE
            } else {
                limitsRecoveryEtaTime?.visibility = GONE
            }
            if (display.rateText != null) {
                limitsRecoveryRate?.text = display.rateText
                limitsRecoveryRate?.visibility = VISIBLE
            } else {
                limitsRecoveryRate?.visibility = GONE
            }
            limitsRecoveryContainer?.visibility = VISIBLE
        } else {
            limitsRecoveryContainer?.visibility = GONE
        }
        return display
    }

    fun hide() {
        if (animating || gone) {
            return
        }
        animating = true
        removeNext()
    }

    fun show() {
        if (animating || !gone) {
            return
        }
        animating = true
        showNext()
    }

    private inner class OnViewNeedVisible : Animator.AnimatorListener {
        override fun onAnimationStart(animation: Animator) {
        }

        override fun onAnimationEnd(animation: Animator) {
            if (index == 0) {
                gone = false
                animating = false
                return
            }
            index--
            showNext()
        }

        override fun onAnimationCancel(animation: Animator) {
        }

        override fun onAnimationRepeat(animation: Animator) {
        }
    }

    private inner class OnViewNeedGone : Animator.AnimatorListener {
        override fun onAnimationStart(animation: Animator) {
        }

        override fun onAnimationEnd(animation: Animator) {
//            fromGallery.setVisibility(GONE);
            rows[index]!!.visibility = GONE
            if (index == rows.size - 1) {
                animating = false
                gone = true
                return
            }
            index++
            removeNext()
        }

        override fun onAnimationCancel(animation: Animator) {
        }

        override fun onAnimationRepeat(animation: Animator) {
        }
    }

    protected inner class LimitsCountDataListener : EhClient.Callback<HomeDetail> {
        private val context: Context
        private var view: View? = null
        private var imageLimitsCallback: ImageLimitsCallback? = null
        private var isReset: Boolean = false

        constructor(context: Context) {
            this.context = context
        }

        constructor(context: Context, view: View?, isReset: Boolean = false) {
            this.context = context
            this.view = view
            this.isReset = isReset
        }

        constructor(context: Context, imageLimitsCallback: ImageLimitsCallback) {
            this.context = context
            this.imageLimitsCallback = imageLimitsCallback
        }

        override fun onSuccess(result: HomeDetail) {
            isLoading = false
            homeDetail = result
            val rateResult = LimitsRecoveryTracker.recordSample(context, result.used, result.total, isReset)
            val limitsText = homeDetail!!.getImageLimits(context)
            val getCountGP = homeDetail!!.getCountGP(context)
            limitsCount!!.text = limitsText
            refreshIcon!!.visibility = VISIBLE
            refreshing!!.visibility = GONE
            bindingData(rateResult)
            imageLimitsCallback?.onImageLimits(getCountGP)
            if (view != null && gone) {
                onClick(view!!)
            }
            if (autoRefreshActive) {
                scheduleOrRunAutoRefresh()
            }
        }

        override fun onFailure(e: Exception) {
            isLoading = false
            refreshIcon?.visibility = VISIBLE
            refreshing?.visibility = GONE
            if (autoRefreshActive) {
                autoRefreshHandler.removeCallbacks(autoRefreshRunnable)
                autoRefreshHandler.postDelayed(autoRefreshRunnable, LimitsRecoveryTracker.MIN_SAMPLE_INTERVAL_MS)
            }
        }

        override fun onCancel() {
            isLoading = false
            refreshIcon?.visibility = VISIBLE
            refreshing?.visibility = GONE
            if (autoRefreshActive) {
                autoRefreshHandler.removeCallbacks(autoRefreshRunnable)
                autoRefreshHandler.postDelayed(autoRefreshRunnable, LimitsRecoveryTracker.MIN_SAMPLE_INTERVAL_MS)
            }
        }
    }
}
