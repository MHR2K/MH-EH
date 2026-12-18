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
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class HomeDetailTest {

    @Test
    fun testEstimateRecoveryMinutes() {
        val detail = HomeDetail()
        assertNull(detail.estimateRecoveryMinutes())

        detail.total = 10000L
        detail.used = -1L
        assertNull(detail.estimateRecoveryMinutes())

        detail.used = 0L
        assertEquals(0L, detail.estimateRecoveryMinutes())

        detail.used = 1L
        assertEquals(1L, detail.estimateRecoveryMinutes())

        detail.used = 4L
        assertEquals(2L, detail.estimateRecoveryMinutes())

        detail.used = 10000L
        assertEquals(3334L, detail.estimateRecoveryMinutes())

        detail.used = 12000L
        assertEquals(4000L, detail.estimateRecoveryMinutes())

        detail.used = 10000L
        assertEquals(1667L, detail.estimateRecoveryMinutes(6.0))
        assertEquals("6", detail.formatRateValue(6.0))
        assertEquals("5.8", detail.formatRateValue(5.84))
    }

    @Test
    fun testFormatRecoveryEtaClockSameDayAndMultiDay() {
        val tz = TimeZone.getTimeZone("Asia/Shanghai")
        val now = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 18, 14, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val detail = HomeDetail().apply {
            total = 10000L
            used = 360L
        }
        val sameDayMinutes = detail.estimateRecoveryMinutes()!!
        assertEquals(120L, sameDayMinutes)
        assertEquals("16:00", detail.formatRecoveryEtaClock(sameDayMinutes, now, tz))

        detail.used = 10000L
        val multiDayMinutes = detail.estimateRecoveryMinutes()!!
        assertEquals(3334L, multiDayMinutes)
        assertEquals("12-20 21:34", detail.formatRecoveryEtaClock(multiDayMinutes, now, tz))

        detail.used = 12000L
        val overLimitMinutes = detail.estimateRecoveryMinutes()!!
        assertEquals(4000L, overLimitMinutes)
        assertEquals("12-21 08:40", detail.formatRecoveryEtaClock(overLimitMinutes, now, tz))
    }

    @Test
    fun testEstimateRemainingMinutesAtLocalCountdown() {
        val tQuery = 1_700_000_000_000L
        val detail = HomeDetail().apply {
            total = 10000L
            used = 600L // at 12/min -> 50 min
        }
        assertEquals(50L, detail.estimateRemainingMinutesAt(12.0, tQuery, tQuery))
        assertEquals(30L, detail.estimateRemainingMinutesAt(12.0, tQuery, tQuery + 20 * 60_000L))
        assertEquals(1L, detail.estimateRemainingMinutesAt(12.0, tQuery, tQuery + 49 * 60_000L + 10_000L))
        assertEquals(0L, detail.estimateRemainingMinutesAt(12.0, tQuery, tQuery + 50 * 60_000L))
        assertEquals(0L, detail.estimateRemainingMinutesAt(12.0, tQuery, tQuery + 80 * 60_000L))
    }
}
