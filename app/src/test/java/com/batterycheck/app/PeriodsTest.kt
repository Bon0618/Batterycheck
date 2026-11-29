package com.batterycheck.app

import com.batterycheck.app.analysis.ChargeWindow
import com.batterycheck.app.analysis.Periods
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class PeriodsTest {

    private fun ts(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0): Long =
        Calendar.getInstance().apply { clear(); set(y, m - 1, d, h, min) }.timeInMillis

    @Test
    fun dayHas24HourBuckets() {
        val now = ts(2026, 11, 29, 15)
        val p = Periods.day(now, now)
        assertEquals(24, p.buckets.size)
        assertEquals(ts(2026, 11, 29), p.start)
        assertTrue(p.isCurrent)
        assertFalse(p.canNext)
        assertEquals("19:00 ~ 20:00", p.buckets[19].label)
    }

    @Test
    fun weekStartsOnMonday() {
        // 2026-11-29 은 일요일 → 주 시작은 11-23(월)
        val p = Periods.week(ts(2026, 11, 29, 10), ts(2026, 11, 29, 10))
        assertEquals(ts(2026, 11, 23), p.start)
        assertEquals(7, p.buckets.size)
        assertEquals("23(월)", p.buckets[0].tick)
        assertEquals("29(일)", p.buckets[6].tick)
    }

    @Test
    fun monthHasOneBucketPerDay() {
        val p = Periods.month(ts(2026, 2, 10), ts(2026, 11, 29))
        assertEquals(28, p.buckets.size)
        assertEquals(ts(2026, 2, 1), p.start)
        assertEquals(ts(2026, 3, 1), p.end)
        assertTrue(p.canNext)
        assertFalse(p.isCurrent)
    }

    @Test
    fun shiftMovesByWholePeriods() {
        assertEquals(ts(2026, 10, 1), Periods.shift(com.batterycheck.app.analysis.PeriodType.MONTH, ts(2026, 11, 1), -1))
        assertEquals(ts(2026, 11, 16), Periods.shift(com.batterycheck.app.analysis.PeriodType.WEEK, ts(2026, 11, 23), -1))
    }

    @Test
    fun sinceChargeChoosesBucketSizeAndCoversRange() {
        val start = ts(2026, 11, 28, 7, 40)
        val now = ts(2026, 11, 29, 15, 10) // 정시 기준 1시간 막대: 28일 7시대 ~ 29일 15시대 = 33개 (처음·끝은 일부 구간)
        val p = Periods.sinceCharge(ChargeWindow(start, now, hasCharge = true, chargingNow = false), now)
        assertEquals(33, p.buckets.size)
        assertEquals(start, p.buckets.first().start)
        assertEquals(now, p.buckets.last().end)
        assertTrue(p.buckets.size <= 36)

        val long = Periods.sinceCharge(ChargeWindow(ts(2026, 11, 20), now, true, false), now)
        assertTrue(long.buckets.size <= 36)
        assertEquals(now, long.buckets.last().end)
    }
}
