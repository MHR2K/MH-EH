package com.hippo.ehviewer.client.data

import android.content.Context
import com.hippo.ehviewer.R
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

data class RecoveryDisplay(
    val etaText: String,
    val etaTimeText: String? = null,
    val rateText: String?,
    val isLocallyFull: Boolean = false
)

class HomeDetail {
    companion object {
        const val DEFAULT_RECOVERY_RATE_PER_MINUTE = 3L
        private const val MINUTES_PER_HOUR = 60L
        private const val MINUTES_PER_DAY = 24L * MINUTES_PER_HOUR
        private const val MILLIS_PER_MINUTE = 60_000L
    }

    @JvmField
    var used: Long = 0L
    @JvmField
    var total: Long = 0L
    private var resetCost = 0L
    private var fromGalleryVisits = 0L
    private var fromTorrentCompletions = 0L
    private var fromArchiveDownloads = 0L
    private var fromHentaiAtHome = 0L
    private var currentModerationPower = 0L

    fun getResetCost(): String {
        return withGp(resetCost)
    }

    fun resetCost(): Long {
        return resetCost
    }


    fun setResetCost(resetCost: Long) {
        this.resetCost = resetCost
    }

    fun getFromGalleryVisits(): String {
        return withGp(fromGalleryVisits)
    }

    fun setFromGalleryVisits(fromGalleryVisits: Long) {
        this.fromGalleryVisits = fromGalleryVisits
    }

    fun getFromTorrentCompletions(): String {
        return withGp(fromTorrentCompletions)
    }

    fun setFromTorrentCompletions(fromTorrentCompletions: Long) {
        this.fromTorrentCompletions = fromTorrentCompletions
    }

    fun getFromArchiveDownloads(): String {
        return withGp(fromArchiveDownloads)
    }

    fun setFromArchiveDownloads(fromArchiveDownloads: Long) {
        this.fromArchiveDownloads = fromArchiveDownloads
    }

    fun getFromHentaiAtHome(): String {
        return withGp(fromHentaiAtHome)
    }

    fun setFromHentaiAtHome(fromHentaiAtHome: Long) {
        this.fromHentaiAtHome = fromHentaiAtHome
    }

    fun getCurrentModerationPower(): String {
        return currentModerationPower.toString()
    }

    fun setCurrentModerationPower(currentModerationPower: Long) {
        this.currentModerationPower = currentModerationPower
    }

    fun getImageLimits(context: Context): String {
        if (total == 0L) {
            return context.getString(R.string.ip_base_limits)
        }
        return "$used/$total"
    }

    /**
     * Estimates minutes needed for [used] to recover to 0 at [ratePerMinute].
     * Returns null when quota info is unavailable (e.g. IP-based limits or invalid values).
     */
    @JvmOverloads
    fun estimateRecoveryMinutes(ratePerMinute: Double = DEFAULT_RECOVERY_RATE_PER_MINUTE.toDouble()): Long? {
        if (total <= 0L || used < 0L || ratePerMinute <= 0.0) {
            return null
        }
        if (used == 0L) {
            return 0L
        }
        return kotlin.math.ceil(used.toDouble() / ratePerMinute).toLong().coerceAtLeast(1L)
    }

    /**
     * Estimates remaining minutes at [nowMillis] given an anchor snapshot taken at [queryTimeMs].
     * Returns 0 when already full or when local countdown has elapsed past the projected completion time.
     */
    @JvmOverloads
    fun estimateRemainingMinutesAt(
        ratePerMinute: Double = DEFAULT_RECOVERY_RATE_PER_MINUTE.toDouble(),
        queryTimeMs: Long = 0L,
        nowMillis: Long = System.currentTimeMillis()
    ): Long? {
        val baseMinutes = estimateRecoveryMinutes(ratePerMinute) ?: return null
        if (baseMinutes == 0L) {
            return 0L
        }
        if (queryTimeMs <= 0L || nowMillis <= queryTimeMs) {
            return baseMinutes
        }
        val etaMillis = queryTimeMs + baseMinutes * MILLIS_PER_MINUTE
        if (nowMillis >= etaMillis) {
            return 0L
        }
        return kotlin.math.ceil((etaMillis - nowMillis).toDouble() / MILLIS_PER_MINUTE)
            .toLong()
            .coerceAtLeast(1L)
    }

    /**
     * Formats the estimated full-recovery countdown and rate badge for the two-column UI card.
     */
    @JvmOverloads
    fun getRecoveryDisplay(
        context: Context,
        rateResult: RecoveryRateResult = RecoveryRateResult(
            DEFAULT_RECOVERY_RATE_PER_MINUTE.toDouble(),
            isMeasured = false
        ),
        queryTimeMs: Long = 0L,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): RecoveryDisplay? {
        if (total <= 0L || used < 0L || rateResult.ratePerMinute <= 0.0) {
            return null
        }
        val rateLabel = if (rateResult.isMeasured) {
            context.getString(R.string.limits_recovery_rate_measured, formatRateValue(rateResult.ratePerMinute))
        } else {
            context.getString(R.string.limits_recovery_rate_estimated)
        }
        if (used == 0L) {
            return RecoveryDisplay(
                etaText = context.getString(R.string.limits_recovery_full),
                rateText = if (rateResult.isMeasured) rateLabel else null,
                isLocallyFull = true
            )
        }
        val remainingMinutes = estimateRemainingMinutesAt(rateResult.ratePerMinute, queryTimeMs, nowMillis)
            ?: return null
        if (remainingMinutes == 0L) {
            return RecoveryDisplay(
                etaText = context.getString(R.string.limits_recovery_eta_done),
                rateText = rateLabel,
                isLocallyFull = true
            )
        }
        val durationText = formatRecoveryDuration(context, remainingMinutes)
        val etaTimeText = formatRecoveryEtaClock(remainingMinutes, nowMillis, timeZone)
        return RecoveryDisplay(
            etaText = context.getString(R.string.limits_recovery_eta, durationText),
            etaTimeText = context.getString(R.string.limits_recovery_eta_time, etaTimeText),
            rateText = rateLabel,
            isLocallyFull = false
        )
    }

    internal fun formatRateValue(ratePerMinute: Double): String {
        val tenths = kotlin.math.round(ratePerMinute * 10.0).toLong()
        return if (tenths % 10L == 0L) {
            (tenths / 10L).toString()
        } else {
            String.format(Locale.US, "%.1f", tenths / 10.0)
        }
    }

    internal fun formatRecoveryEtaClock(
        minutes: Long,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val etaMillis = nowMillis + minutes * MILLIS_PER_MINUTE
        val nowCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        val etaCal = Calendar.getInstance(timeZone).apply { timeInMillis = etaMillis }
        val sameDay = nowCal.get(Calendar.YEAR) == etaCal.get(Calendar.YEAR) &&
            nowCal.get(Calendar.DAY_OF_YEAR) == etaCal.get(Calendar.DAY_OF_YEAR)
        val pattern = if (sameDay) "HH:mm" else "MM-dd HH:mm"
        val formatter = SimpleDateFormat(pattern, Locale.getDefault()).apply {
            this.timeZone = timeZone
        }
        return formatter.format(etaCal.time)
    }

    private fun formatRecoveryDuration(context: Context, totalMinutes: Long): String {
        val days = totalMinutes / MINUTES_PER_DAY
        val hours = (totalMinutes % MINUTES_PER_DAY) / MINUTES_PER_HOUR
        val mins = totalMinutes % MINUTES_PER_HOUR
        return when {
            days > 0L && hours > 0L -> context.getString(R.string.limits_duration_days_hours, days, hours)
            days > 0L -> context.getString(R.string.limits_duration_days, days)
            hours > 0L && mins > 0L -> context.getString(R.string.limits_duration_hours_minutes, hours, mins)
            hours > 0L -> context.getString(R.string.limits_duration_hours, hours)
            else -> context.getString(R.string.limits_duration_minutes, mins)
        }
    }

    fun getCountGP(context: Context?): String {
        val count: Long =
            fromArchiveDownloads + fromGalleryVisits + fromHentaiAtHome + fromTorrentCompletions
        return "$count Gp"
    }

    private fun withGp(l: Long): String {
        return "$l Gp"
    }
}
