package com.batterycheck.app

import androidx.test.core.app.ApplicationProvider
import com.batterycheck.app.analysis.Analyzer
import com.batterycheck.app.data.SampleDb
import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.SCREEN_OFF_PKG
import com.batterycheck.app.model.Sample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SampleDbTest {

    private lateinit var db: SampleDb
    private val t0 = 1_764_000_000_000L - 1_764_000_000_000L % 86_400_000L

    @Before
    fun setUp() {
        SampleDb.resetForTests()
        db = SampleDb.get(ApplicationProvider.getApplicationContext())
        db.clear()
    }

    private fun s(start: Long, dur: Long, pkg: String, mah: Float, net: NetType, b: Float, charging: Boolean = false) = Sample(
        start = start, end = start + dur, pkg = pkg, screenOn = pkg != SCREEN_OFF_PKG, brightness = b,
        autoBrightness = false, cpuLoad = 0.3f, gpuLoad = -1f, netType = net, rxBytes = 1000, txBytes = 100,
        charging = charging, measured = true, avgPowerMw = 1200f, totalMah = if (charging) 0f else mah,
        cpuMah = mah * 0.5f, gpuMah = 0f, displayMah = mah * 0.3f, networkMah = mah * 0.1f, otherMah = mah * 0.1f,
        levelStart = 80f, levelEnd = 80f, temperatureC = 30f,
    )

    @Test
    fun compactQueryPreservesTotalsAndConditions() {
        var t = t0
        repeat(3 * 8640 / 10) { i -> // 3일치, 100초 간격
            val pkg = if (i / 50 % 3 == 0) "a" else "b"
            val net = if (i / 200 % 2 == 0) NetType.CELLULAR else NetType.WIFI
            db.insert(s(t, 100_000, pkg, 0.5f, net, if (i / 30 % 2 == 0) 0.3f else 0.8f))
            t += 100_000
        }
        val to = t
        val raw = Analyzer.report(db.query(t0, to), t0, to)
        val compact = db.queryCompact(t0, to, SampleDb.COMPACT_BUCKET_MS)
        assertTrue(compact.size < db.query(t0, to).size / 3)
        val c = Analyzer.report(compact, t0, to)
        assertEquals(raw.total.total, c.total.total, 0.01f)
        for (app in raw.apps) {
            val other = c.apps.first { it.pkg == app.pkg }
            assertEquals(app.totalMah, other.totalMah, 0.01f)
            assertEquals(app.durationMs.toDouble(), other.durationMs.toDouble(), 1.0)
            assertEquals(app.avgCpu!!, other.avgCpu!!, 0.001f)
            assertEquals(app.avgBrightness!!, other.avgBrightness!!, 0.001f)
            assertEquals(null, other.avgGpu)
            for ((net, st) in app.byNetwork) assertEquals(st.mah, other.byNetwork[net]!!.mah, 0.01f)
        }
        // 일별 막대도 동일
        val days = (0 until 3).map { d ->
            com.batterycheck.app.analysis.ChartBucket(t0 + d * 86_400_000L, t0 + (d + 1) * 86_400_000L, "", null)
        }
        val rawBars = Analyzer.buckets(db.query(t0, to), days)
        val cBars = Analyzer.buckets(compact, days)
        rawBars.zip(cBars).forEach { (x, y) -> assertEquals(x.total, y.total, 0.05f) }
    }

    @Test
    fun awakeTimeSurvivesCompactionAndStaysUnknownWhenAnyRowLacksIt() {
        fun off(i: Int, awake: Long) =
            s(t0 + i * 300_000L, 300_000, SCREEN_OFF_PKG, 1f, NetType.WIFI, -1f).copy(awakeMs = awake)
        db.insert(off(0, 30_000))
        db.insert(off(1, 60_000))
        db.insert(off(3, 30_000)) // 다음 15분 칸
        db.insert(off(4, -1))
        assertEquals(30_000L, db.query(t0, t0 + 300_000).single().awakeMs)
        val to = t0 + 5 * 300_000L
        assertEquals(listOf(90_000L, -1L), db.queryCompact(t0, to, SampleDb.COMPACT_BUCKET_MS).map { it.awakeMs })
        db.rollupBefore(t0 + 2 * SampleDb.COMPACT_BUCKET_MS)
        assertEquals(listOf(90_000L, -1L), db.query(t0, to).map { it.awakeMs })
    }

    @Test
    fun chargeWindowStartsAtLastUnplug() {
        val h = 3_600_000L
        db.insert(s(t0, 2 * h, "a", 100f, NetType.WIFI, 0.5f))
        db.insert(s(t0 + 2 * h, 3 * h, "#screen_off", 0f, NetType.WIFI, -1f, charging = true))
        db.insert(s(t0 + 5 * h, 1 * h, "b", 50f, NetType.WIFI, 0.5f))
        val now = t0 + 6 * h + 60_000
        val w = db.chargeWindow(now)
        assertNotNull(w); w!!
        assertEquals(t0 + 5 * h, w.start)
        assertEquals(now, w.end)
        assertTrue(w.hasCharge)
        assertFalse(w.chargingNow)
    }

    @Test
    fun chargeWindowWhileChargingShowsPreviousDischarge() {
        val h = 3_600_000L
        db.insert(s(t0, 1 * h, "#screen_off", 0f, NetType.WIFI, -1f, charging = true))
        db.insert(s(t0 + 1 * h, 4 * h, "a", 300f, NetType.WIFI, 0.5f))
        db.insert(s(t0 + 5 * h, 1 * h, "#screen_off", 0f, NetType.WIFI, -1f, charging = true))
        val w = db.chargeWindow(t0 + 6 * h)!!
        assertTrue(w.chargingNow)
        assertEquals(t0 + 1 * h, w.start)
        assertEquals(t0 + 5 * h, w.end)
    }

    @Test
    fun chargeWindowWithoutChargeUsesFirstRecord() {
        db.insert(s(t0, 3_600_000, "a", 10f, NetType.WIFI, 0.5f))
        val w = db.chargeWindow(t0 + 3_600_000)!!
        assertFalse(w.hasCharge)
        assertEquals(t0, w.start)
    }
}
