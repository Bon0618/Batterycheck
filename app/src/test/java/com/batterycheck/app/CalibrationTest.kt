package com.batterycheck.app

import com.batterycheck.app.model.CounterCalibration
import com.batterycheck.app.model.CurrentNormalizer
import com.batterycheck.app.model.CurrentUnit
import com.batterycheck.app.model.EnergyAttributor
import com.batterycheck.app.model.EnergySource
import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationTest {

    @Test
    fun microAmpDeviceSmallReadingIsNotInflated() {
        // 예전 버그: µA 기기가 8,500(=8.5mA)을 주면 8,500mA 로 읽었다
        var unit = CurrentUnit.UNKNOWN
        unit = CurrentNormalizer.observe(unit, -450_000) // 450mA 방전 → µA 확정
        assertEquals(CurrentUnit.MICRO_AMP, unit)
        assertEquals(8.5f, CurrentNormalizer.toMa(-8_500, unit)!!, 0.001f)
        assertEquals(450f, CurrentNormalizer.toMa(-450_000, unit)!!, 0.001f)
    }

    @Test
    fun milliAmpDeviceIsDetected() {
        var unit = CurrentUnit.UNKNOWN
        unit = CurrentNormalizer.observe(unit, 5_000) // 애매한 값 → 아직 모름
        assertEquals(CurrentUnit.UNKNOWN, unit)
        unit = CurrentNormalizer.observe(unit, 420)    // 420 → mA 기기
        assertEquals(CurrentUnit.MILLI_AMP, unit)
        assertEquals(420f, CurrentNormalizer.toMa(-420, unit)!!, 0.001f)
        // 한 번 정해지면 바뀌지 않는다
        assertEquals(CurrentUnit.MILLI_AMP, CurrentNormalizer.observe(unit, 500_000))
    }

    @Test
    fun undecidedUnitDefaultsToStandardMicroAmp() {
        assertEquals(5f, CurrentNormalizer.toMa(5_000, CurrentUnit.UNKNOWN)!!, 0.001f)
        assertNull(CurrentNormalizer.toMa(0, CurrentUnit.MICRO_AMP))
        assertNull(CurrentNormalizer.toMa(Int.MIN_VALUE, CurrentUnit.MICRO_AMP))
    }

    @Test
    fun calibrationConvergesToCounterRatio() {
        val c = CounterCalibration()
        // 전류 적분이 카운터보다 20% 크게 나오는 센서
        repeat(200) { assertFalse(c.observe(1.2f, 1.0f, charging = false) && c.windows > 100) }
        assertEquals(1f / 1.2f, c.ratio, 0.01f)
        assertTrue(c.windows >= 5)
    }

    @Test
    fun chargingResetsWindowAndRatioIsClamped() {
        val c = CounterCalibration()
        c.observe(10f, 20f, false)
        c.observe(10f, 20f, true) // 충전 → 창 초기화
        assertEquals(0f, c.windowCounter, 0f)
        repeat(10) { c.observe(1f, 10f, false) } // 10배 차이 → 2.0 으로 제한
        assertEquals(CounterCalibration.MAX_RATIO, c.ratio, 0.001f)
    }

    @Test
    fun outlierWindowsDoNotBiasRatioUpward() {
        val c = CounterCalibration()
        c.observe(1f, 1f, false) // 첫 카운터 변화에 맞춤
        // 2배 창과 0.67배 창이 번갈아 → 합계로는 1.0 (비율 평균이면 1.33)
        repeat(100) { i -> c.observe(if (i % 2 == 0) 15f else 45f, 30f, false) }
        assertEquals(1f, c.ratio, 0.03f)
    }

    @Test
    fun firstCounterStepAfterResetIsDiscarded() {
        val c = CounterCalibration()
        c.observe(1f, 0f, false)
        c.observe(1f, 46.6f, false) // 자던 동안의 몫이 뒤늦게 반영됨 → 버림
        assertEquals(0, c.windows)
        repeat(30) { c.observe(1f, 1f, false) }
        assertEquals(1, c.windows)
        assertEquals(1f, c.ratio, 0.001f)
    }

    private fun snap(t: Long, ma: Float?, counter: Float?) = Snapshot(
        wallTime = 1_700_000_000_000L + t, elapsed = t, pkg = "a", screenOn = true, brightness = 0.5f,
        autoBrightness = false, cpuLoad = 0.2f, gpuLoad = 0f, netType = NetType.WIFI, rxTotal = 0, txTotal = 0,
        currentMa = ma, currentRaw = ma?.let { -(it * 1000).toInt() }, voltageMv = 3850, levelPct = 80f,
        charging = false, chargeCounterMah = counter, temperatureC = 30f,
    )

    @Test
    fun attributorAppliesScaleAndRecordsCounter() {
        val s = EnergyAttributor.attribute(snap(0, 360f, 3000f), snap(10_000, 360f, 2999f), currentScale = 0.8f)!!
        assertEquals(EnergySource.CURRENT, s.source)
        assertEquals(1f, s.rawMah, 0.001f)          // 360mA × 10초 = 1mAh
        assertEquals(0.8f, s.totalMah, 0.001f)      // 보정 적용
        assertEquals(0.8f, s.calibration, 0f)
        assertEquals(1f, s.counterDropMah!!, 0.001f)
        assertEquals(-360000, s.currentRaw)
        val sum = s.cpuMah + s.gpuMah + s.displayMah + s.networkMah + s.otherMah
        assertEquals(s.totalMah, sum, 0.001f)
    }
}
