package com.batterycheck.app

import com.batterycheck.app.analysis.BgSuspect
import com.batterycheck.app.analysis.StandbyDiagnosis
import com.batterycheck.app.analysis.StandbySettings
import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.SCREEN_OFF_PKG
import com.batterycheck.app.model.Sample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StandbyDiagnosisTest {

    private val h = 3_600_000L
    private val cap = 4000f

    /** 화면 꺼짐 [hours] 시간, 시간당 [pctPerHour]%, 깨어 있던 비율 [awake] */
    private fun off(
        hours: Int, pctPerHour: Float, awake: Float? = null, net: NetType = NetType.WIFI, startHour: Int = 0,
    ): Sample {
        val mah = cap * pctPerHour / 100f * hours
        return Sample(
            start = startHour * h, end = (startHour + hours) * h, pkg = SCREEN_OFF_PKG, screenOn = false,
            brightness = -1f, autoBrightness = false, cpuLoad = -1f, gpuLoad = -1f, netType = net,
            rxBytes = 1000, txBytes = 1000, charging = false, measured = true, avgPowerMw = 100f, totalMah = mah,
            cpuMah = 0f, gpuMah = 0f, displayMah = 0f, networkMah = 0f, otherMah = mah,
            levelStart = 80f, levelEnd = 70f, temperatureC = 30f,
            awakeMs = awake?.let { (it * hours * h).toLong() } ?: -1L,
        )
    }

    private fun ids(samples: List<Sample>, settings: StandbySettings = StandbySettings(), suspects: List<BgSuspect> = emptyList()) =
        StandbyDiagnosis.diagnose(samples, cap, settings, suspects)!!.items.map { it.id }

    @Test
    fun ignoresScreenOnAndReturnsNullWithoutStandby() {
        val on = off(3, 5f).copy(screenOn = true, pkg = "a")
        val charging = off(3, 5f).copy(charging = true)
        assertNull(StandbyDiagnosis.diagnose(listOf(on, charging), cap))
    }

    @Test
    fun shortRecordIsNotJudged() {
        val s = off(1, 3f).copy(end = 10 * 60_000L)
        assertEquals(listOf("standby_short"), ids(listOf(s)))
    }

    @Test
    fun normalDrainSaysSo() {
        val r = StandbyDiagnosis.diagnose(listOf(off(8, 0.5f, awake = 0.03f)), cap)!!
        assertEquals(0.5f, r.summary.pctPerHour!!, 0.01f)
        assertEquals(0.03f, r.summary.awakeRatio!!, 0.001f)
        assertEquals(listOf("standby_normal"), r.items.map { it.id })
    }

    @Test
    fun highAwakeRatioPointsAtApps() {
        val ids = ids(listOf(off(5, 2f, awake = 0.3f)))
        assertTrue(ids.toString(), "standby_awake" in ids && "standby_night" in ids)
        assertTrue(ids.toString(), "standby_hardware" !in ids)
    }

    @Test
    fun sleepingCpuWithHighDrainPointsAtHardware() {
        val ids = ids(listOf(off(5, 2f, awake = 0.02f)))
        assertTrue(ids.toString(), "standby_hardware" in ids && "standby_awake" !in ids)
    }

    @Test
    fun comparesMobileWithWifi() {
        val ids = ids(listOf(off(3, 2f, net = NetType.CELLULAR), off(3, 0.5f, net = NetType.WIFI, startHour = 3)))
        assertTrue(ids.toString(), "standby_mobile" in ids)
    }

    @Test
    fun settingsAndSuspectsBecomeAdvice() {
        val suspects = listOf(
            BgSuspect("#uid:1000", 900L shl 20, 0, 0, 0),
            BgSuspect("com.cloud", 200L shl 20, 0, 50L shl 20, 0),
            BgSuspect("com.tiny", 100_000, 0, 0, 0),
            BgSuspect("com.core", 0, 0, 0, h),
        )
        val settings = StandbySettings(
            aodAlwaysOn = true, bleScanAlways = true, unrestricted = setOf("com.cloud"),
            systemComponents = setOf("com.core"),
        )
        val r = StandbyDiagnosis.diagnose(listOf(off(5, 2f)), cap, settings, suspects)!!
        val byId = r.items.associateBy { it.id }
        assertTrue(byId.keys.toString(), "standby_aod" in byId && "standby_scan" in byId)
        assertTrue(byId.getValue("standby_app_com.cloud").evidence.contains("최적화에서 제외"))
        assertTrue(byId.getValue("standby_app_com.core").howTo.startsWith("시스템 구성 요소"))
        assertTrue(byId.keys.none { "com.tiny" in it || "#uid" in it })
        assertTrue(byId.getValue("standby_scan").howTo.contains("'블루투스 검색'"))
    }
}
