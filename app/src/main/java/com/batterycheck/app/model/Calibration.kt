package com.batterycheck.app.model

import kotlin.math.abs

/**
 * BATTERY_PROPERTY_CURRENT_NOW 단위 판정.
 *
 * 표준은 µA 이지만 일부 기기는 mA 로 준다. 예전에는 값마다 "1만 미만이면 mA" 로 판단했는데,
 * µA 기기가 잠깐 8,500 µA(8.5mA) 를 주면 8,500mA 로 1000배 부풀려지는 문제가 있었다.
 * 이제는 기기 단위로 한 번 판정해 고정한다.
 *  - |값| > 20,000 이 한 번이라도 나오면 µA (스마트폰이 20A 를 쓸 일은 없음)
 *  - 0 이 아닌 |값| < 1,000 이 나오면 mA (µA 라면 1mA 미만 — 깨어 있는 기기에선 불가능)
 *  - 판정 전에는 µA 로 가정 (표준)
 */
enum class CurrentUnit { UNKNOWN, MICRO_AMP, MILLI_AMP }

object CurrentNormalizer {

    fun observe(unit: CurrentUnit, raw: Int): CurrentUnit {
        if (unit != CurrentUnit.UNKNOWN || !valid(raw)) return unit
        val a = abs(raw.toLong())
        return when {
            a > 20_000 -> CurrentUnit.MICRO_AMP
            a < 1_000 -> CurrentUnit.MILLI_AMP
            else -> CurrentUnit.UNKNOWN
        }
    }

    /** 방전 전류(mA, 양수). 비정상 값이면 null */
    fun toMa(raw: Int, unit: CurrentUnit): Float? {
        if (!valid(raw)) return null
        val a = abs(raw.toLong())
        val ma = if (unit == CurrentUnit.MILLI_AMP) a.toFloat() else a / 1000f
        return ma.takeIf { it in 0.5f..15_000f }
    }

    private fun valid(raw: Int) = raw != 0 && raw != Int.MIN_VALUE && raw != Int.MAX_VALUE
}

/**
 * 전류 적분값을 배터리 전하량 카운터(쿨롱 카운터)에 맞추는 보정.
 *
 * 전류 센서는 "측정하는 순간"의 값이라 앱이 깨어나는 순간의 높은 전류가 과대 반영되거나,
 * 센서 자체 오차가 있을 수 있다. 전하량 카운터는 연료 게이지가 계속 누적한 값이라 총량이 더 정확하다.
 * 방전 중 카운터가 [WINDOW_MAH] 이상 줄어들 때마다 (카운터 감소 / 전류 적분) 비율을 구해
 * 이동 평균으로 보정계수를 갱신하고, 이후 구간의 전류 적분값에 곱한다.
 */
class CounterCalibration(var ratio: Float = 1f, var windows: Int = 0) {

    var windowIntegrated = 0f
        private set
    var windowCounter = 0f
        private set

    /** 마지막으로 끝난 창의 (적분, 카운터) — 로그용 */
    var lastWindow: Pair<Float, Float>? = null
        private set

    /**
     * 전류로 계산된 구간 하나를 반영. 보정계수가 갱신되면 true.
     * [integratedMah] 는 보정 전 값, [counterDropMah] 는 같은 구간의 카운터 감소량.
     */
    fun observe(integratedMah: Float, counterDropMah: Float?, charging: Boolean): Boolean {
        if (charging || counterDropMah == null) {
            reset(); return false
        }
        windowIntegrated += integratedMah
        windowCounter += counterDropMah
        if (windowCounter < WINDOW_MAH) return false
        val done = windowIntegrated to windowCounter
        reset()
        lastWindow = done
        if (done.first <= 0f) return false
        val r = (done.second / done.first).coerceIn(MIN_RATIO, MAX_RATIO)
        ratio = if (windows == 0) r else ratio * 0.7f + r * 0.3f
        windows++
        return true
    }

    fun reset() {
        windowIntegrated = 0f
        windowCounter = 0f
    }

    companion object {
        const val WINDOW_MAH = 30f
        const val MIN_RATIO = 0.5f
        const val MAX_RATIO = 2f
    }
}
