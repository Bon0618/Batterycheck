package com.batterycheck.app.model

/** 네트워크 종류 */
enum class NetType(val code: Int, val label: String) {
    NONE(0, "연결 없음"),
    WIFI(1, "Wi-Fi"),
    CELLULAR(2, "모바일 데이터"),
    OTHER(3, "기타(이더넷 등)");

    companion object {
        fun fromCode(code: Int): NetType = entries.firstOrNull { it.code == code } ?: NONE
    }
}

/** 배터리를 소모시키는 구성 요소 */
enum class Component(val label: String) {
    CPU("CPU"),
    GPU("GPU"),
    DISPLAY("화면"),
    NETWORK("네트워크"),
    OTHER("시스템/기타"),
}

/** 구간 소모량의 출처 */
enum class EnergySource(val code: Int, val label: String) {
    /** 전류 센서 × 시간 */
    CURRENT(0, "전류"),
    /** 전하량 카운터 차이 (기기가 잠들었던 긴 구간) */
    COUNTER(1, "전하량"),
    /** 잔량 % 차이 × 용량 */
    LEVEL(2, "잔량"),
    /** 센서 없음 — 전력 모델 추정 */
    MODEL(3, "모델"),
    /** 충전 중 (소모 0) */
    CHARGING(4, "충전");

    companion object {
        fun fromCode(c: Int) = entries.firstOrNull { it.code == c } ?: CURRENT
    }
}

/** 화면이 꺼진 동안의 소모를 모으는 가상 패키지 이름 */
const val SCREEN_OFF_PKG = "#screen_off"

/** 화면은 켜져 있지만 포그라운드 앱을 알 수 없는 경우 */
const val UNKNOWN_PKG = "#unknown"

/**
 * 한 시점에 측정한 기기 상태 (순간값).
 * 두 스냅샷 사이의 구간이 하나의 [Sample] 이 된다.
 */
data class Snapshot(
    /** System.currentTimeMillis() */
    val wallTime: Long,
    /** SystemClock.elapsedRealtime() — 구간 길이 계산용(시계 변경에 영향 없음) */
    val elapsed: Long,
    val pkg: String?,
    val screenOn: Boolean,
    /** 0..1, 알 수 없으면 null */
    val brightness: Float?,
    val autoBrightness: Boolean,
    /** 0..1, 알 수 없으면 null */
    val cpuLoad: Float?,
    /** 0..1, 알 수 없으면 null */
    val gpuLoad: Float?,
    val netType: NetType,
    /** 기기 전체 누적 수신/송신 바이트 */
    val rxTotal: Long,
    val txTotal: Long,
    /** 방전 전류(mA, 양수 = 방전). 센서 미지원이면 null */
    val currentMa: Float?,
    /** 센서 원본값 (단위·부호 보정 전, 진단용) */
    val currentRaw: Int? = null,
    val voltageMv: Int?,
    /** 0..100 */
    val levelPct: Float,
    /** 충전기 연결 여부 */
    val charging: Boolean,
    /** 잔여 전하량(mAh). 미지원이면 null */
    val chargeCounterMah: Float?,
    val temperatureC: Float?,
    /** SystemClock.uptimeMillis() — 깊은 잠(절전) 동안에는 늘지 않는다. 모르면 -1 */
    val uptime: Long = -1L,
)

/**
 * 두 스냅샷 사이 구간 하나. DB 한 행에 해당.
 * mAh 값들은 모두 이 구간에서 소모된 양.
 */
data class Sample(
    val start: Long,
    val end: Long,
    val pkg: String,
    val screenOn: Boolean,
    /** 0..1, 모르면 -1 */
    val brightness: Float,
    val autoBrightness: Boolean,
    /** 0..1, 모르면 -1 */
    val cpuLoad: Float,
    /** 0..1, 모르면 -1 */
    val gpuLoad: Float,
    val netType: NetType,
    val rxBytes: Long,
    val txBytes: Long,
    val charging: Boolean,
    /** true = 실제 배터리 센서(전류/전하량) 기반, false = 전력 모델 추정 */
    val measured: Boolean,
    val avgPowerMw: Float,
    val totalMah: Float,
    val cpuMah: Float,
    val gpuMah: Float,
    val displayMah: Float,
    val networkMah: Float,
    val otherMah: Float,
    val levelStart: Float,
    val levelEnd: Float,
    val temperatureC: Float,
    /** 소모량을 어떻게 구했는지 */
    val source: EnergySource = EnergySource.CURRENT,
    /** 구간 평균 전류(mA), 모르면 -1 */
    val currentMa: Float = -1f,
    /** 구간 끝의 센서 원본값 (진단용) */
    val currentRaw: Int = 0,
    /** 이 구간 동안 배터리 전하량 카운터가 줄어든 양(mAh). 모르면 null. 교차 검증용 */
    val counterDropMah: Float? = null,
    /** 구간 끝의 전하량 카운터(mAh), 모르면 -1 (진단용) */
    val counterEndMah: Float = -1f,
    /** 보정 전 소모량 (전류 적분값). 보정계수가 1이면 totalMah 와 같다 */
    val rawMah: Float = -1f,
    /** 적용된 보정계수 */
    val calibration: Float = 1f,
    /** 이 구간 중 CPU 가 깨어 있던 시간(ms), 모르면 -1 */
    val awakeMs: Long = -1L,
) {
    val durationMs: Long get() = end - start

    fun mahOf(c: Component): Float = when (c) {
        Component.CPU -> cpuMah
        Component.GPU -> gpuMah
        Component.DISPLAY -> displayMah
        Component.NETWORK -> networkMah
        Component.OTHER -> otherMah
    }
}
