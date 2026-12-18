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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LimitsRecoveryTrackerTest {

    private class MemoryStore : LimitsRecoveryTracker.Store {
        override var total: Long = 0L
        override var anchorUsed: Long = -1L
        override var anchorTimeMs: Long = 0L
        override var lastQueryTimeMs: Long = 0L
        override var measuredRate: Double = 0.0

        override fun clear() {
            total = 0L
            anchorUsed = -1L
            anchorTimeMs = 0L
            lastQueryTimeMs = 0L
            measuredRate = 0.0
        }
    }

    @Test
    fun testMeasuresRateAfterMinimumInterval() {
        val tracker = LimitsRecoveryTracker(MemoryStore())
        val t0 = 1_700_000_000_000L

        val first = tracker.recordSample(used = 10000L, total = 10000L, nowMillis = t0)
        assertFalse(first.isMeasured)
        assertEquals(3.0, first.ratePerMinute, 1e-6)

        // Short refresh after 2 minutes should not measure yet, nor reset anchor
        val tooSoon = tracker.recordSample(used = 9988L, total = 10000L, nowMillis = t0 + 2 * 60_000L)
        assertFalse(tooSoon.isMeasured)

        // Refresh at 10 minutes from t0: (10000 - 9940) / 10 = 6.0 / min
        val measured = tracker.recordSample(used = 9940L, total = 10000L, nowMillis = t0 + 10 * 60_000L)
        assertTrue(measured.isMeasured)
        assertEquals(6.0, measured.ratePerMinute, 1e-6)
    }

    @Test
    fun testIgnoresZeroBottomOutAndGpResetAndConsumption() {
        val store = MemoryStore()
        val tracker = LimitsRecoveryTracker(store)
        val t0 = 1_700_000_000_000L

        tracker.recordSample(used = 5000L, total = 10000L, nowMillis = t0)
        val r1 = tracker.recordSample(used = 4940L, total = 10000L, nowMillis = t0 + 10 * 60_000L)
        assertTrue(r1.isMeasured)
        assertEquals(6.0, r1.ratePerMinute, 1e-6)

        // GP reset should not corrupt learned rate
        val resetRes = tracker.recordSample(used = 0L, total = 10000L, isReset = true, nowMillis = t0 + 12 * 60_000L)
        assertTrue(resetRes.isMeasured)
        assertEquals(6.0, resetRes.ratePerMinute, 1e-6)

        // Consumption moves anchor up without overwriting rate
        val consumed = tracker.recordSample(used = 200L, total = 10000L, nowMillis = t0 + 20 * 60_000L)
        assertEquals(6.0, consumed.ratePerMinute, 1e-6)

        // Long idle dropping to 0 must not compute rate from unknown idle tail
        val zeroed = tracker.recordSample(used = 0L, total = 10000L, nowMillis = t0 + 500 * 60_000L)
        assertEquals(6.0, zeroed.ratePerMinute, 1e-6)
    }

    @Test
    fun testAccountLimitChangeResetsLearnedRate() {
        val tracker = LimitsRecoveryTracker(MemoryStore())
        val t0 = 1_700_000_000_000L

        tracker.recordSample(used = 8000L, total = 10000L, nowMillis = t0)
        val r1 = tracker.recordSample(used = 7940L, total = 10000L, nowMillis = t0 + 10 * 60_000L)
        assertTrue(r1.isMeasured)
        assertEquals(6.0, r1.ratePerMinute, 1e-6)

        val changedTier = tracker.recordSample(used = 4000L, total = 5000L, nowMillis = t0 + 20 * 60_000L)
        assertFalse(changedTier.isMeasured)
        assertEquals(3.0, changedTier.ratePerMinute, 1e-6)
    }

    @Test
    fun testEmaSmoothingAndOutlierRejection() {
        val tracker = LimitsRecoveryTracker(MemoryStore())
        val t0 = 1_700_000_000_000L

        tracker.recordSample(used = 9000L, total = 10000L, nowMillis = t0)
        val r1 = tracker.recordSample(used = 8940L, total = 10000L, nowMillis = t0 + 10 * 60_000L)
        assertEquals(6.0, r1.ratePerMinute, 1e-6)

        // Second sample: 9.0 / min -> EMA: 6.0 * 0.35 + 9.0 * 0.65 = 7.95
        val r2 = tracker.recordSample(used = 8850L, total = 10000L, nowMillis = t0 + 20 * 60_000L)
        assertEquals(7.95, r2.ratePerMinute, 1e-6)

        // Outlier (> 100/min, e.g., web GP reset partial) should be rejected
        val outlier = tracker.recordSample(used = 100L, total = 10000L, nowMillis = t0 + 30 * 60_000L)
        assertEquals(7.95, outlier.ratePerMinute, 1e-6)
    }

    @Test
    fun testAutoQueryCooldown() {
        val tracker = LimitsRecoveryTracker(MemoryStore())
        val t0 = 1_700_000_000_000L

        assertTrue(tracker.shouldAutoQuery(t0))
        assertEquals(0L, tracker.millisUntilNextAutoQuery(t0))

        // Unmeasured: 5-minute interval
        tracker.recordSample(used = 5000L, total = 10000L, nowMillis = t0)
        assertFalse(tracker.shouldAutoQuery(t0 + 2 * 60_000L))
        assertEquals(3 * 60_000L, tracker.millisUntilNextAutoQuery(t0 + 2 * 60_000L))

        assertTrue(tracker.shouldAutoQuery(t0 + 5 * 60_000L))
        assertEquals(0L, tracker.millisUntilNextAutoQuery(t0 + 5 * 60_000L))

        // Once measured (12/min): stretches to 60-minute calibration interval
        val t1 = t0 + 5 * 60_000L
        val measured = tracker.recordSample(used = 4940L, total = 10000L, nowMillis = t1)
        assertTrue(measured.isMeasured)
        assertEquals(12.0, measured.ratePerMinute, 1e-6)

        assertFalse(tracker.shouldAutoQuery(t1 + 10 * 60_000L))
        assertEquals(50 * 60_000L, tracker.millisUntilNextAutoQuery(t1 + 10 * 60_000L))
        assertTrue(tracker.shouldAutoQuery(t1 + 10 * 60_000L, forceShortInterval = true))
        assertTrue(tracker.shouldAutoQuery(t1 + 60 * 60_000L))
    }
}
