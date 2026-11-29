package com.batterycheck.app.data

import android.content.Context
import android.content.SharedPreferences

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
        get() = sp.getInt("retention", 14)
        set(v) = sp.edit().putInt("retention", v).apply()

    /** 사용자가 직접 입력한 배터리 용량(mAh), 0 = 자동 */
    var manualCapacityMah: Int
        get() = sp.getInt("capacity_manual", 0)
        set(v) = sp.edit().putInt("capacity_manual", v).apply()

    /** 자동 추정된 배터리 용량(mAh), 0 = 아직 모름 */
    var estimatedCapacityMah: Float
        get() = sp.getFloat("capacity_est", 0f)
        set(v) = sp.edit().putFloat("capacity_est", v).apply()

    val capacityMah: Float?
        get() = when {
            manualCapacityMah > 0 -> manualCapacityMah.toFloat()
            estimatedCapacityMah > 0f -> estimatedCapacityMah
            else -> null
        }
}
