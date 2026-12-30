package com.batterycheck.app.data

import android.content.Context
import android.content.SharedPreferences
import com.batterycheck.app.model.CounterCalibration

class Prefs(ctx: Context) {
    private val sp: SharedPreferences =
        ctx.applicationContext.getSharedPreferences("battery_check", Context.MODE_PRIVATE)

    /** 사용자가 측정을 켜 두었는지 (부팅 후 자동 재시작 판단용) */
    var monitoringEnabled: Boolean
        get() = sp.getBoolean("monitoring", false)
        set(v) = sp.edit().putBoolean("monitoring", v).apply()

    /** 화면이 켜져 있을 때 측정 간격(초) */
    var intervalSec: Int
        get() = sp.getInt("interval", 10)
        set(v) = sp.edit().putInt("interval", v).apply()

    /** 데이터 보관 기간(일) */
    var retentionDays: Int
        get() = sp.getInt("retention", 35)
        set(v) = sp.edit().putInt("retention", v).apply()

    /** 사용자가 직접 입력한 배터리 용량(mAh), 0 = 자동 */
    var manualCapacityMah: Int
        get() = sp.getInt("capacity_manual", 0)
        set(v) = sp.edit().putInt("capacity_manual", v).apply()

    /** 자동 추정된 배터리 용량(mAh), 0 = 아직 모름 */
    var estimatedCapacityMah: Float
        get() = sp.getFloat("capacity_est", 0f)
        set(v) = sp.edit().putFloat("capacity_est", v).apply()

    /** 전류 센서 단위 판정 결과 (CurrentUnit 이름) */
    var currentUnit: String
        get() = sp.getString("current_unit", "UNKNOWN") ?: "UNKNOWN"
        set(v) = sp.edit().putString("current_unit", v).apply()

    /**
     * 전하량 카운터 기반 보정: 창 합계와 반영된 창 개수.
     * 예전 방식(1.6.0 까지)의 "calib_ratio" 값은 읽지 않으므로 업데이트하면 1.0 부터 다시 시작한다.
     */
    var calibrationSumIntegrated: Float
        get() = sp.getFloat("calib2_integrated", 0f)
        set(v) = sp.edit().putFloat("calib2_integrated", v).apply()

    var calibrationSumCounter: Float
        get() = sp.getFloat("calib2_counter", 0f)
        set(v) = sp.edit().putFloat("calib2_counter", v).apply()

    var calibrationWindows: Int
        get() = sp.getInt("calib2_windows", 0)
        set(v) = sp.edit().putInt("calib2_windows", v).apply()

    val calibrationRatio: Float
        get() = CounterCalibration.ratioOf(calibrationSumIntegrated, calibrationSumCounter)

    /** 마지막 저장 공간 정리 시각 */
    var lastMaintenance: Long
        get() = sp.getLong("last_maintenance", 0L)
        set(v) = sp.edit().putLong("last_maintenance", v).apply()

    val capacityMah: Float?
        get() = when {
            manualCapacityMah > 0 -> manualCapacityMah.toFloat()
            estimatedCapacityMah > 0f -> estimatedCapacityMah
            else -> null
        }
}
