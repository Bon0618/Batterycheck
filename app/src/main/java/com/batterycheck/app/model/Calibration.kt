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
 * 방전 중 카운터가 [WINDOW_MAH] 이상 줄어들 때마다 그 창의 전류 적분과 카운터 감소를 누적하고,
 * (카운터 감소 합계 / 전류 적분 합계) 를 이후 구간의 전류 적분값에 곱한다. 오래된 창은 [DECAY] 만큼씩 옅어진다.
 *
 * 창마다 비율을 구해 평균 내면 튀는 창 때문에 위로 치우친다 (0.5배와 2배의 평균은 1.25배).
 */
class CounterCalibration(sumIntegrated: Float = 0f, sumCounter: Float = 0f, var windows: Int = 0) {

    var sumIntegrated = sumIntegrated
        private set
    var sumCounter = sumCounter
        private set

    val ratio: Float get() = ratioOf(sumIntegrated, sumCounter)

    var windowIntegrated = 0f
        private set
    var windowCounter = 0f
        private set

    /** 카운터가 한 번 바뀐 뒤부터 창을 센다 */
    private var aligned = false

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
        // 카운터는 계단식으로 갱신된다. 처음 바뀐 값에는 그 전(자던 동안 등)의 몫이 섞여 있어 버린다.
        if (!aligned) {
            aligned = counterDropMah != 0f
            return false
        }
        windowIntegrated += integratedMah
        windowCounter += counterDropMah
        if (windowCounter < WINDOW_MAH) return false
        val done = windowIntegrated to windowCounter
        // 창은 카운터가 바뀐 시점에 끝났으므로 다음 창은 바로 이어서 센다
        windowIntegrated = 0f
        windowCounter = 0f
        lastWindow = done
        if (done.first <= 0f) return false
        sumIntegrated = sumIntegrated * DECAY + done.first
        sumCounter = sumCounter * DECAY + done.second
        windows++
        return true
    }

    fun reset() {
        windowIntegrated = 0f
        windowCounter = 0f
        aligned = false
    }

    companion object {
        const val WINDOW_MAH = 30f
        const val MIN_RATIO = 0.5f
        const val MAX_RATIO = 2f
        /** 창 하나가 새로 쌓일 때 이전 합계에 곱하는 값 (최근 약 20개 창이 중심) */
        const val DECAY = 0.95f

        fun ratioOf(integrated: Float, counter: Float): Float =
            if (integrated > 0f) (counter / integrated).coerceIn(MIN_RATIO, MAX_RATIO) else 1f
    }
}
