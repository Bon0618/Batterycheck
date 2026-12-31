package com.batterycheck.app

import com.batterycheck.app.analysis.Analyzer
import com.batterycheck.app.model.EnergyAttributor
import com.batterycheck.app.model.EnergySource
import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.PowerEstimate
import com.batterycheck.app.model.SCREEN_OFF_PKG
import com.batterycheck.app.model.Sample
import com.batterycheck.app.model.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttributionTest {

    private fun snap(
        t: Long,
        pkg: String? = "com.android.chrome",
        screenOn: Boolean = true,
        brightness: Float? = 0.7f,
        cpu: Float? = 0.3f,
        gpu: Float? = 0.1f,
        net: NetType = NetType.WIFI,
        rx: Long = 0,
        currentMa: Float? = 400f,
        level: Float = 80f,
        charging: Boolean = false,
        counter: Float? = 3000f,
    ) = Snapshot(
        wallTime = 1_700_000_000_000L + t, elapsed = t, pkg = pkg, screenOn = screenOn,
        brightness = brightness, autoBrightness = false, cpuLoad = cpu, gpuLoad = gpu,
        netType = net, rxTotal = rx, txTotal = 0, currentMa = currentMa, voltageMv = 3850,
        levelPct = level, charging = charging, chargeCounterMah = counter, temperatureC = 30f,
    )

    @Test
    fun awakeTimeComesFromUptimeAndIsUnknownWithoutIt() {
        val h = 3_600_000L
        // 1시간 동안 깨어 있던 시간은 6분
        val s = EnergyAttributor.attribute(
            snap(0, screenOn = false).copy(uptime = 1_000L), snap(h, screenOn = false).copy(uptime = 1_000L + h / 10),
        )!!
        assertEquals(h / 10, s.awakeMs)
        assertEquals(-1L, EnergyAttributor.attribute(snap(0), snap(h))!!.awakeMs)
        // 범위를 반으로 자르면 같은 비율로 준다
        assertEquals(h / 20, Analyzer.clip(s, s.start, s.start + h / 2)!!.first.awakeMs)
    }

    @Test
    fun measuredCurrentGivesTotalAndComponentsSumToIt() {
        // 400mA 로 1시간 → 400 mAh
        val s = EnergyAttributor.attribute(snap(0), snap(3_600_000, counter = null))!!
        // 1시간 공백은 LONG_GAP 이므로 counter 없으면 level 도 같아 전류로 계산
        assertTrue(s.measured)
        assertEquals(400f, s.totalMah, 0.5f)
        val sum = s.cpuMah + s.gpuMah + s.displayMah + s.networkMah + s.otherMah
        assertEquals(s.totalMah, sum, 0.01f)
        assertEquals("com.android.chrome", s.pkg)
        assertEquals(NetType.WIFI, s.netType)
    }

    @Test
    fun shortIntervalUsesCurrent() {
        val s = EnergyAttributor.attribute(snap(0, currentMa = 300f), snap(10_000, currentMa = 500f))!!
        // 평균 400mA × 10초
        assertEquals(400f * 10 / 3600f, s.totalMah, 0.001f)
    }

    @Test
    fun longScreenOffGapUsesChargeCounter() {
        val prev = snap(0, screenOn = false, pkg = null, counter = 3000f, currentMa = 150f)
        val cur = snap(2 * 3_600_000L, screenOn = false, pkg = null, counter = 2960f, currentMa = 400f)
        val s = EnergyAttributor.attribute(prev, cur)!!
        assertEquals(SCREEN_OFF_PKG, s.pkg)
        assertEquals(40f, s.totalMah, 0.01f)
        assertEquals(0f, s.displayMah, 0.0001f)
    }

    @Test
    fun longGapWithNotYetUpdatedCounterIsNotCountedTwice() {
        // 깨어난 직후 카운터가 그대로 → 0, 소모는 다음 구간의 감소량에 한 번만 잡힌다
        val off = snap(0, screenOn = false, pkg = null, counter = 3000f, currentMa = 650f)
        val wake = snap(548_000, screenOn = true, counter = 3000f, currentMa = 40f, level = 79f)
        val offAgain = snap(553_000, screenOn = false, pkg = null, counter = 3000f, level = 79f)
        val later = snap(656_000, screenOn = false, pkg = null, counter = 2984.5f, level = 79f)

        val first = EnergyAttributor.attribute(off, wake, capacityMah = 4000f)!!
        assertEquals(EnergySource.COUNTER, first.source)
        assertEquals(0f, first.totalMah, 0f)
        assertEquals(0f, first.otherMah, 0f)
        val second = EnergyAttributor.attribute(offAgain, later, capacityMah = 4000f)!!
        assertEquals(15.5f, second.totalMah, 0.01f)
    }

    @Test
    fun stuckCounterFallsBackToLevel() {
        val prev = snap(0, screenOn = false, pkg = null, counter = 3000f, level = 80f)
        val cur = snap(3_600_000, screenOn = false, pkg = null, counter = 3000f, level = 77f)
        val s = EnergyAttributor.attribute(prev, cur, capacityMah = 4000f)!!
        assertEquals(EnergySource.LEVEL, s.source)
        assertEquals(120f, s.totalMah, 0.01f)
    }

    @Test
    fun chargingIntervalsConsumeNothing() {
        val s = EnergyAttributor.attribute(snap(0, charging = true, currentMa = null), snap(10_000, charging = true))!!
        assertTrue(s.charging)
        assertEquals(0f, s.totalMah, 0f)
    }

    @Test
    fun tinyIntervalIsDropped() {
        assertNull(EnergyAttributor.attribute(snap(0), snap(100)))
    }

    @Test
    fun noSensorFallsBackToModel() {
        val s = EnergyAttributor.attribute(snap(0, currentMa = null), snap(10_000, currentMa = null))!!
        assertTrue(!s.measured)
        assertTrue(s.totalMah > 0f)
    }

    @Test
    fun splitScalesDownWhenMeasuredBelowModel() {
        val m = PowerEstimate(cpu = 400f, gpu = 100f, display = 400f, network = 50f, base = 50f) // 1000
        val r = EnergyAttributor.split(m, 500f)
        assertEquals(500f, r.total, 0.01f)
        assertEquals(200f, r.cpu, 0.01f)
    }

    @Test
    fun splitPutsExcessIntoOther() {
        val m = PowerEstimate(cpu = 400f, gpu = 100f, display = 400f, network = 50f, base = 50f)
        val r = EnergyAttributor.split(m, 1500f)
        assertEquals(400f, r.cpu, 0.01f)
        assertEquals(550f, r.base, 0.01f)
    }

    @Test
    fun brighterScreenGetsMoreDisplayShare() {
        val dim = EnergyAttributor.attribute(snap(0, brightness = 0.1f), snap(10_000))!!
        val bright = EnergyAttributor.attribute(snap(0, brightness = 1f), snap(10_000))!!
        assertTrue(bright.displayMah > dim.displayMah)
    }

    @Test
    fun cellularGetsMoreNetworkShareThanWifi() {
        val wifi = EnergyAttributor.attribute(snap(0, net = NetType.WIFI), snap(10_000, net = NetType.WIFI, rx = 5_000_000))!!
        val cell = EnergyAttributor.attribute(snap(0, net = NetType.CELLULAR), snap(10_000, net = NetType.CELLULAR, rx = 5_000_000))!!
        assertTrue(cell.networkMah > wifi.networkMah)
    }

    // ---------- Analyzer ----------

    private fun sample(start: Long, dur: Long, pkg: String, mah: Float, net: NetType = NetType.WIFI, b: Float = 0.5f) =
        Sample(
            start = start, end = start + dur, pkg = pkg, screenOn = pkg != SCREEN_OFF_PKG, brightness = b,
            autoBrightness = false, cpuLoad = 0.2f, gpuLoad = 0.1f, netType = net, rxBytes = 0, txBytes = 0,
            charging = false, measured = true, avgPowerMw = 1000f, totalMah = mah,
            cpuMah = mah * 0.4f, gpuMah = mah * 0.1f, displayMah = mah * 0.3f, networkMah = mah * 0.1f,
            otherMah = mah * 0.1f, levelStart = 80f, levelEnd = 79f, temperatureC = 30f,
        )

    @Test
    fun reportGroupsByAppAndSorts() {
        val list = listOf(
            sample(0, 60_000, "a", 5f),
            sample(60_000, 60_000, "b", 9f),
            sample(120_000, 60_000, "a", 2f),
        )
        val r = Analyzer.report(list, 0, 180_000)
        assertEquals(listOf("b", "a"), r.apps.map { it.pkg })
        assertEquals(7f, r.apps[1].totalMah, 0.001f)
        assertEquals(16f, r.total.total, 0.001f)
    }

    @Test
    fun clipProratesAcrossHourBoundary() {
        val hour = 3_600_000L
        val s = sample(hour - 30_000, 60_000, "a", 10f)
        val h = Analyzer.hourly(listOf(s), 0, hours = 2)
        assertEquals(5f, h[0].breakdown.total, 0.001f)
        assertEquals(5f, h[1].breakdown.total, 0.001f)
    }

    @Test
    fun detailSplitsByNetworkAndSessions() {
        val list = listOf(
            sample(0, 600_000, "a", 50f, NetType.WIFI),
            sample(600_000, 600_000, "a", 100f, NetType.CELLULAR),
            // 10분 공백 후 새 세션
            sample(1_800_000, 600_000, "a", 40f, NetType.WIFI),
        )
        val d = Analyzer.detail(list, "a", 0, 3_600_000, capacityMah = 4000f)
        assertNotNull(d)
        d!!
        assertEquals(2, d.sessions.size)
        assertEquals(90f, d.usage.byNetwork[NetType.WIFI]!!.mah, 0.001f)
        assertEquals(600f, d.usage.byNetwork[NetType.CELLULAR]!!.mahPerHour, 0.5f)
        assertTrue(d.insights.any { it.contains("모바일 데이터") })
    }
}
