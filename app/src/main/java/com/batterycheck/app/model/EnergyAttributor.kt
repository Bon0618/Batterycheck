package com.batterycheck.app.model

/**
 * 두 스냅샷 사이 구간의 배터리 소모량을 계산하고 구성 요소별로 나눈다.
 *
 * 1) 실제 소모량(mAh) 결정 — 우선순위
 *    - 긴 공백(기기가 잠들어 있던 구간): 전하량 카운터 차이 → 배터리 % 차이 × 용량
 *    - 일반 구간: 시작/끝 전류 평균 × 시간
 *    - 센서가 없으면 전력 모델 추정치 사용 (measured = false)
 * 2) 구성 요소 배분
 *    - 전력 모델로 CPU/GPU/화면/네트워크/기본 전력을 추정
 *    - 실측 전력이 모델보다 크면: 남는 부분은 "시스템/기타"
 *    - 실측 전력이 모델보다 작으면: 모든 요소를 같은 비율로 축소
 */
object EnergyAttributor {

    /** 이 이상 벌어진 구간은 기기가 잠들었던 것으로 보고 전하량 기반으로 계산 */
    const val LONG_GAP_MS = 90_000L

    /** 이보다 짧은 구간은 버린다(중복 트리거 등) */
    const val MIN_INTERVAL_MS = 500L

    fun attribute(
        prev: Snapshot,
        cur: Snapshot,
        profile: PowerProfile = PowerProfile(),
        capacityMah: Float? = null,
        /** 전하량 카운터 기반 보정계수 ([CounterCalibration]). 전류 적분값에만 곱한다 */
        currentScale: Float = 1f,
    ): Sample? {
        val dtMs = cur.elapsed - prev.elapsed
        if (dtMs < MIN_INTERVAL_MS) return null
        val dtH = dtMs / 3_600_000f
        val dtS = dtMs / 1000f

        // 화면이 꺼진 구간에서는 CPU/GPU 를 측정하는 순간 = 앱이 깨어난 순간이라 항상 바쁘게 읽힌다.
        // 그 값을 구간 전체에 쓰면 CPU 몫이 크게 부풀려지므로 쓰지 않고(모델 기본값),
        // 설명되지 않는 소모는 "시스템/기타"(백그라운드 활동·모뎀 등)로 남긴다.
        val cpu = if (prev.screenOn) avgOrNull(prev.cpuLoad, cur.cpuLoad) else null
        val gpu = if (prev.screenOn) avgOrNull(prev.gpuLoad, cur.gpuLoad) else null
        val rx = (cur.rxTotal - prev.rxTotal).coerceAtLeast(0)
        val tx = (cur.txTotal - prev.txTotal).coerceAtLeast(0)
        val bytesPerSec = (rx + tx) / dtS

        // 구간의 "상황"(앱, 화면, 밝기, 네트워크)은 구간 시작 시점 상태를 따른다.
        // 화면 꺼짐 브로드캐스트 시점에 즉시 샘플을 찍으므로 경계가 정확해진다.
        val model = PowerModel.estimate(
            profile = profile,
            screenOn = prev.screenOn,
            brightness = prev.brightness,
            cpuLoad = cpu,
            gpuLoad = gpu,
            netType = prev.netType,
            bytesPerSec = bytesPerSec,
        )

        val charging = prev.charging || cur.charging
        val voltageMv = avgOrNull(prev.voltageMv?.toFloat(), cur.voltageMv?.toFloat())
            ?: profile.nominalVoltageMv.toFloat()

        var source: EnergySource
        val avgCurrent = avgOrNull(prev.currentMa, cur.currentMa)
        var rawMah = -1f
        val totalMah: Float = when {
            charging -> {
                source = EnergySource.CHARGING; 0f
            }
            dtMs >= LONG_GAP_MS && counterDrop(prev, cur) != null -> {
                source = EnergySource.COUNTER; counterDrop(prev, cur)!!
            }
            dtMs >= LONG_GAP_MS && capacityMah != null && prev.levelPct > cur.levelPct -> {
                source = EnergySource.LEVEL; (prev.levelPct - cur.levelPct) / 100f * capacityMah
            }
            avgCurrent != null && avgCurrent > 0f -> {
                source = EnergySource.CURRENT
                rawMah = avgCurrent * dtH
                rawMah * currentScale
            }
            else -> {
                // 센서 미지원: 모델 전력 → 전류로 환산
                source = EnergySource.MODEL
                model.total / voltageMv * 1000f * dtH
            }
        }
        val measured = source == EnergySource.CURRENT || source == EnergySource.COUNTER || source == EnergySource.LEVEL

        val measuredPowerMw = if (dtH > 0f) totalMah / dtH * voltageMv / 1000f else 0f
        val split = split(model, if (charging) model.total else measuredPowerMw)
        val sum = split.total
        fun share(v: Float) = if (sum > 0f) totalMah * v / sum else 0f

        val pkg = when {
            !prev.screenOn -> SCREEN_OFF_PKG
            prev.pkg.isNullOrEmpty() -> UNKNOWN_PKG
            else -> prev.pkg
        }

        return Sample(
            start = prev.wallTime,
            end = prev.wallTime + dtMs,
            pkg = pkg,
            screenOn = prev.screenOn,
            brightness = prev.brightness ?: -1f,
            autoBrightness = prev.autoBrightness,
            cpuLoad = cpu ?: -1f,
            gpuLoad = gpu ?: -1f,
            netType = prev.netType,
            rxBytes = rx,
            txBytes = tx,
            charging = charging,
            measured = measured,
            avgPowerMw = if (charging) model.total else measuredPowerMw,
            totalMah = totalMah,
            cpuMah = share(split.cpu),
            gpuMah = share(split.gpu),
            displayMah = share(split.display),
            networkMah = share(split.network),
            otherMah = share(split.base),
            levelStart = prev.levelPct,
            levelEnd = cur.levelPct,
            temperatureC = cur.temperatureC ?: prev.temperatureC ?: -1f,
            source = source,
            currentMa = avgCurrent ?: -1f,
            currentRaw = cur.currentRaw ?: 0,
            counterDropMah = rawCounterDelta(prev, cur),
            counterEndMah = cur.chargeCounterMah ?: -1f,
            rawMah = if (rawMah >= 0f) rawMah else totalMah,
            calibration = if (source == EnergySource.CURRENT) currentScale else 1f,
        )
    }

    /**
     * 모델 추정치를 실측 전력에 맞게 조정. 반환값의 base 는 "시스템/기타" 로 쓰인다.
     */
    fun split(model: PowerEstimate, measuredMw: Float): PowerEstimate {
        if (measuredMw <= 0f || model.total <= 0f) return model
        return if (measuredMw >= model.total) {
            model.copy(base = measuredMw - model.variable)
        } else {
            val k = measuredMw / model.total
            PowerEstimate(model.cpu * k, model.gpu * k, model.display * k, model.network * k, model.base * k)
        }
    }

    private fun counterDrop(prev: Snapshot, cur: Snapshot): Float? {
        val a = prev.chargeCounterMah ?: return null
        val b = cur.chargeCounterMah ?: return null
        val d = a - b
        return if (d > 0f) d else null
    }

    /** 카운터 차이(증가도 그대로) — 교차 검증용 */
    private fun rawCounterDelta(prev: Snapshot, cur: Snapshot): Float? {
        val a = prev.chargeCounterMah ?: return null
        val b = cur.chargeCounterMah ?: return null
        return a - b
    }

    private fun avgOrNull(a: Float?, b: Float?): Float? = when {
        a != null && b != null -> (a + b) / 2f
        else -> a ?: b
    }
}
