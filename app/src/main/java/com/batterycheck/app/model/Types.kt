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
    val voltageMv: Int?,
    /** 0..100 */
    val levelPct: Float,
    /** 충전기 연결 여부 */
    val charging: Boolean,
    /** 잔여 전하량(mAh). 미지원이면 null */
    val chargeCounterMah: Float?,
    val temperatureC: Float?,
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
