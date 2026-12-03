package com.batterycheck.app.model

import kotlin.math.min

/**
 * 구성 요소별 소비 전력(mW) 추정치.
 * [base] 는 SoC 대기 전력·센서·모뎀 대기 등 특정 요소에 귀속하기 어려운 기본 전력.
 */
data class PowerEstimate(
    val cpu: Float,
    val gpu: Float,
    val display: Float,
    val network: Float,
    val base: Float,
) {
    val variable: Float get() = cpu + gpu + display + network
    val total: Float get() = variable + base
}

/**
 * 일반적인 스마트폰 기준 전력 모델 계수 (mW).
 *
 * 안드로이드 일반 앱은 구성 요소별 전력을 직접 읽을 수 없으므로,
 * 이 모델로 "어떤 요소가 얼마만큼의 비중을 차지했는지" 를 추정하고
 * 전체 크기는 배터리 전류 센서로 실측한 값에 맞춘다 ([EnergyAttributor]).
 */
data class PowerProfile(
    /** CPU 전체 코어 최대 부하 시 전력 */
    val cpuMaxMw: Float = 2200f,
    /** GPU 최대 부하 시 전력 */
    val gpuMaxMw: Float = 1500f,
    /** 화면이 켜져 있을 때 밝기와 무관한 패널 기본 전력 */
    val displayBaseMw: Float = 120f,
    /** 밝기 100% 일 때 추가되는 전력 */
    val displayMaxExtraMw: Float = 750f,
    /** Wi-Fi 연결 유지 전력 */
    val wifiIdleMw: Float = 15f,
    /** Wi-Fi 최대 통신 시 추가 전력 */
    val wifiActiveMw: Float = 450f,
    /** 모바일 데이터 연결 유지 전력 */
    val cellIdleMw: Float = 40f,
    /** 모바일 데이터 최대 통신 시 추가 전력 */
    val cellActiveMw: Float = 1200f,
    /** 모바일 통신 시 라디오가 고전력 상태로 머무는 꼬리(tail) 전력 */
    val cellTailMw: Float = 250f,
    /** 이 속도(바이트/초)에서 통신 전력이 최대에 도달한다고 가정 */
    val netRefBytesPerSec: Float = 1_000_000f,
    /** 화면 켜짐 상태 기본 전력 */
    val baseScreenOnMw: Float = 90f,
    /** 화면 꺼짐(대기) 상태 기본 전력 */
    val baseScreenOffMw: Float = 25f,
    /** 공칭 전압 (전압 센서가 없을 때 사용) */
    val nominalVoltageMv: Int = 3850,
)

object PowerModel {

    fun estimate(
        profile: PowerProfile,
        screenOn: Boolean,
        brightness: Float?,
        cpuLoad: Float?,
        gpuLoad: Float?,
        netType: NetType,
        bytesPerSec: Float,
    ): PowerEstimate {
        // 화면이 꺼져 있으면 기기는 대부분 깊은 절전 상태(CPU 정지). 깨어나 일한 몫은 측정 총량과의 차이로
        // "시스템/기타"(백그라운드 활동)에 들어가게 0 으로 둔다
        val cpu = (cpuLoad ?: if (screenOn) 0.1f else 0f).coerceIn(0f, 1f) * profile.cpuMaxMw
        val gpu = (gpuLoad ?: 0f).coerceIn(0f, 1f) * profile.gpuMaxMw
        val display = if (screenOn) {
            profile.displayBaseMw + (brightness ?: 0.5f).coerceIn(0f, 1f) * profile.displayMaxExtraMw
        } else 0f

        val activity = min(1f, bytesPerSec.coerceAtLeast(0f) / profile.netRefBytesPerSec)
        val network = when (netType) {
            NetType.WIFI, NetType.OTHER -> profile.wifiIdleMw + activity * profile.wifiActiveMw
            NetType.CELLULAR -> {
                val tail = if (bytesPerSec > 1024f) profile.cellTailMw else 0f
                profile.cellIdleMw + tail + activity * profile.cellActiveMw
            }
            NetType.NONE -> 0f
        }
        val base = if (screenOn) profile.baseScreenOnMw else profile.baseScreenOffMw
        return PowerEstimate(cpu, gpu, display, network, base)
    }
}
