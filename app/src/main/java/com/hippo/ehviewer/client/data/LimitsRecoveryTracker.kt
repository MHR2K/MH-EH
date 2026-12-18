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

package com.hippo.ehviewer.client.data

import android.content.Context
import android.content.SharedPreferences

data class RecoveryRateResult(
    val ratePerMinute: Double,
    val isMeasured: Boolean
)

/**
 * Tracks E-Hentai image quota snapshots across queries to estimate actual per-minute recovery rate.
 */
class LimitsRecoveryTracker(private val store: Store) {

    interface Store {
        var total: Long
        var anchorUsed: Long
        var anchorTimeMs: Long
        var lastQueryTimeMs: Long
        var measuredRate: Double
        fun clear()
    }

    private class PrefsStore(private val prefs: SharedPreferences) : Store {
        override var total: Long
            get() = prefs.getLong(KEY_TOTAL, 0L)
            set(value) {
                prefs.edit().putLong(KEY_TOTAL, value).apply()
            }

        override var anchorUsed: Long
            get() = prefs.getLong(KEY_ANCHOR_USED, -1L)
            set(value) {
                prefs.edit().putLong(KEY_ANCHOR_USED, value).apply()
            }

        override var anchorTimeMs: Long
            get() = prefs.getLong(KEY_ANCHOR_TIME_MS, 0L)
            set(value) {
                prefs.edit().putLong(KEY_ANCHOR_TIME_MS, value).apply()
            }

        override var lastQueryTimeMs: Long
            get() = prefs.getLong(KEY_LAST_QUERY_TIME_MS, 0L)
            set(value) {
                prefs.edit().putLong(KEY_LAST_QUERY_TIME_MS, value).apply()
            }

        override var measuredRate: Double
            get() = prefs.getFloat(KEY_MEASURED_RATE, 0f).toDouble()
            set(value) {
                prefs.edit().putFloat(KEY_MEASURED_RATE, value.toFloat()).apply()
            }

        override fun clear() {
            prefs.edit().clear().apply()
        }
    }

    fun shouldAutoQuery(
        nowMillis: Long = System.currentTimeMillis(),
        forceShortInterval: Boolean = false
    ): Boolean {
        val lastQuery = store.lastQueryTimeMs
        val interval = autoQueryIntervalMs(forceShortInterval)
        return lastQuery <= 0L || nowMillis - lastQuery >= interval
    }

    fun millisUntilNextAutoQuery(
        nowMillis: Long = System.currentTimeMillis(),
        forceShortInterval: Boolean = false
    ): Long {
        val lastQuery = store.lastQueryTimeMs
        if (lastQuery <= 0L) {
            return 0L
        }
        val interval = autoQueryIntervalMs(forceShortInterval)
        val elapsed = nowMillis - lastQuery
        return (interval - elapsed).coerceAtLeast(0L)
    }

    private fun autoQueryIntervalMs(forceShortInterval: Boolean): Long {
        return if (!forceShortInterval && store.measuredRate > 0.0) {
            CALIBRATION_INTERVAL_MS
        } else {
            MIN_SAMPLE_INTERVAL_MS
        }
    }

    fun getCurrentRateResult(): RecoveryRateResult = currentRateResult()

    fun getLastQueryTimeMs(): Long = store.lastQueryTimeMs

    fun recordSample(
        used: Long,
        total: Long,
        isReset: Boolean = false,
        nowMillis: Long = System.currentTimeMillis()
    ): RecoveryRateResult {
        if (total <= 0L || used < 0L) {
            store.lastQueryTimeMs = nowMillis
            return currentRateResult()
        }

        if (store.total > 0L && store.total != total) {
            store.clear()
        }
        store.total = total
        store.lastQueryTimeMs = nowMillis

        if (isReset) {
            store.anchorUsed = used
            store.anchorTimeMs = nowMillis
            return currentRateResult()
        }

        val anchorUsed = store.anchorUsed
        val anchorTime = store.anchorTimeMs

        if (anchorUsed < 0L || anchorTime <= 0L || nowMillis <= anchorTime) {
            store.anchorUsed = used
            store.anchorTimeMs = nowMillis
            return currentRateResult()
        }

        if (used > anchorUsed) {
            // Quota was consumed; move anchor to the new higher usage peak.
            store.anchorUsed = used
            store.anchorTimeMs = nowMillis
            return currentRateResult()
        }

        if (used == 0L) {
            // Cannot know when usage finished dropping to 0, so do not derive a rate.
            store.anchorUsed = 0L
            store.anchorTimeMs = nowMillis
            return currentRateResult()
        }

        val dtMs = nowMillis - anchorTime
        if (dtMs < MIN_SAMPLE_INTERVAL_MS) {
            // Keep earlier anchor so frequent refreshes still accumulate a >= 5 min window.
            return currentRateResult()
        }

        if (used < anchorUsed) {
            val observed = (anchorUsed - used).toDouble() / (dtMs.toDouble() / MILLIS_PER_MINUTE)
            if (observed in MIN_VALID_RATE..MAX_VALID_RATE) {
                val previous = store.measuredRate
                store.measuredRate = if (previous > 0.0) {
                    previous * EMA_OLD_WEIGHT + observed * EMA_NEW_WEIGHT
                } else {
                    observed
                }
            }
        }

        store.anchorUsed = used
        store.anchorTimeMs = nowMillis
        return currentRateResult()
    }

    private fun currentRateResult(): RecoveryRateResult {
        val measured = store.measuredRate
        return if (measured > 0.0) {
            RecoveryRateResult(measured, isMeasured = true)
        } else {
            RecoveryRateResult(HomeDetail.DEFAULT_RECOVERY_RATE_PER_MINUTE.toDouble(), isMeasured = false)
        }
    }

    companion object {
        private const val PREFS_NAME = "limits_recovery_tracker"
        private const val KEY_TOTAL = "total"
        private const val KEY_ANCHOR_USED = "anchor_used"
        private const val KEY_ANCHOR_TIME_MS = "anchor_time_ms"
        private const val KEY_LAST_QUERY_TIME_MS = "last_query_time_ms"
        private const val KEY_MEASURED_RATE = "measured_rate"

        const val MIN_SAMPLE_INTERVAL_MS = 5 * 60_000L
        const val CALIBRATION_INTERVAL_MS = 60 * 60_000L
        private const val MILLIS_PER_MINUTE = 60_000.0
        const val MIN_VALID_RATE = 1.0
        const val MAX_VALID_RATE = 100.0
        private const val EMA_OLD_WEIGHT = 0.35
        private const val EMA_NEW_WEIGHT = 0.65

        @Volatile
        private var instance: LimitsRecoveryTracker? = null

        private fun getInstance(context: Context): LimitsRecoveryTracker {
            return instance ?: synchronized(this) {
                instance ?: LimitsRecoveryTracker(
                    PrefsStore(context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
                ).also { instance = it }
            }
        }

        @JvmStatic
        fun recordSample(
            context: Context,
            used: Long,
            total: Long,
            isReset: Boolean = false
        ): RecoveryRateResult {
            return getInstance(context).recordSample(used, total, isReset)
        }

        @JvmStatic
        @JvmOverloads
        fun shouldAutoQuery(context: Context, forceShortInterval: Boolean = false): Boolean {
            return getInstance(context).shouldAutoQuery(forceShortInterval = forceShortInterval)
        }

        @JvmStatic
        @JvmOverloads
        fun millisUntilNextAutoQuery(context: Context, forceShortInterval: Boolean = false): Long {
            return getInstance(context).millisUntilNextAutoQuery(forceShortInterval = forceShortInterval)
        }

        @JvmStatic
        fun getCurrentRateResult(context: Context): RecoveryRateResult {
            return getInstance(context).getCurrentRateResult()
        }

        @JvmStatic
        fun getLastQueryTimeMs(context: Context): Long {
            return getInstance(context).getLastQueryTimeMs()
        }
    }
}
