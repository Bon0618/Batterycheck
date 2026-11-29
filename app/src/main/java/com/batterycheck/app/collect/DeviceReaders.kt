package com.batterycheck.app.collect

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Resources
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import com.batterycheck.app.data.AppLog
import com.batterycheck.app.data.Prefs
import com.batterycheck.app.model.CurrentNormalizer
import com.batterycheck.app.model.CurrentUnit
import com.batterycheck.app.model.NetType

/** 배터리 상태: 전류, 전압, 잔량, 전하량, 온도, 충전 여부 */
class BatteryReader(private val ctx: Context) {

    data class Reading(
        val currentMa: Float?,
        val currentRaw: Int?,
        val voltageMv: Int?,
        val levelPct: Float,
        val charging: Boolean,
        val chargeCounterMah: Float?,
        val temperatureC: Float?,
    )

    private val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager

    private val prefs = Prefs(ctx)

    /** 기기별로 한 번 판정해 저장하는 전류 단위 */
    var unit: CurrentUnit = runCatching { CurrentUnit.valueOf(prefs.currentUnit) }.getOrDefault(CurrentUnit.UNKNOWN)
        private set

    /** 전류 센서가 한 번이라도 유효한 값을 줬는지 */
    var currentSupported: Boolean = false
        private set

    fun read(): Reading {
        val i: Intent? = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val voltage = i?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }
        val temp = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }?.let { it / 10f }

        // 일부 기기는 V 단위(예: 4)로 줌 → mV 로 보정
        val voltageMv = voltage?.let { if (it < 100) it * 1000 else it }

        val pct = if (level >= 0 && scale > 0) level * 100f / scale else
            bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).toFloat()

        val raw = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val newUnit = CurrentNormalizer.observe(unit, raw)
        if (newUnit != unit) {
            unit = newUnit
            prefs.currentUnit = newUnit.name
            AppLog.i(ctx, "battery", "전류 단위 판정: ${newUnit.name} (원본값 $raw)")
        }
        val current = if (plugged) null else CurrentNormalizer.toMa(raw, unit)
        if (current != null) currentSupported = true

        val counter = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            .takeIf { it > 0 && it != Int.MIN_VALUE }
            ?.let { raw ->
                // 표준은 µAh. 잔량으로 환산한 "완충 용량"이 비현실적으로 작으면 mAh 로 주는 기기.
                val fullIfMicro = raw / 1000f / (pct.coerceAtLeast(1f) / 100f)
                if (fullIfMicro < 300f) raw.toFloat() else raw / 1000f
            }

        return Reading(current, raw, voltageMv, pct, plugged, counter, temp)
    }

}

/** 화면 상태와 밝기 */
class DisplayReader(private val ctx: Context) {
    private val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager

    private val maxBrightness: Int by lazy {
        try {
            val id = Resources.getSystem().getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
            if (id != 0) Resources.getSystem().getInteger(id).takeIf { it > 0 } ?: 255 else 255
        } catch (e: Exception) {
            255
        }
    }
    private var observedMax = 0

    fun screenOn(): Boolean = pm.isInteractive

    /** 0..1 */
    fun brightness(): Float? = try {
        val v = Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        if (v > observedMax) observedMax = v
        val max = maxOf(maxBrightness, observedMax, 1)
        (v.toFloat() / max).coerceIn(0f, 1f)
    } catch (e: Exception) {
        null
    }

    fun autoBrightness(): Boolean = try {
        Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) ==
            Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    } catch (e: Exception) {
        false
    }
}

/** 네트워크 종류와 기기 전체 트래픽 */
class NetworkReader(ctx: Context) {
    private val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    fun type(): NetType {
        val caps = try {
            cm.getNetworkCapabilities(cm.activeNetwork)
        } catch (e: SecurityException) {
            null
        } ?: return NetType.NONE
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetType.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetType.CELLULAR
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetType.OTHER
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> {
                // VPN 이면 실제 하부 망을 확인
                @Suppress("DEPRECATION")
                val under = cm.allNetworks.mapNotNull { cm.getNetworkCapabilities(it) }
                when {
                    under.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } -> NetType.WIFI
                    under.any { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) } -> NetType.CELLULAR
                    else -> NetType.OTHER
                }
            }
            else -> NetType.OTHER
        }
    }

    fun rx(): Long = TrafficStats.getTotalRxBytes().coerceAtLeast(0)
    fun tx(): Long = TrafficStats.getTotalTxBytes().coerceAtLeast(0)
}

/** 현재 화면에 떠 있는 앱 (사용 정보 접근 권한 필요) */
class ForegroundAppTracker(private val ctx: Context) {
    private val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
    private var lastQuery = 0L
    private var current: String? = null

    @SuppressLint("InlinedApi")
    fun current(now: Long = System.currentTimeMillis()): String? {
        if (!hasUsageAccess(ctx)) return null
        val from = if (lastQuery == 0L) now - 6 * 3_600_000L else lastQuery - 2_000L
        try {
            val events = usm.queryEvents(from, now)
            val e = UsageEvents.Event()
            var latestTs = -1L
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED && e.timeStamp >= latestTs) {
                    latestTs = e.timeStamp
                    current = e.packageName
                }
            }
        } catch (e: Exception) {
            // 권한 회수 등
        }
        lastQuery = now
        return current
    }

    companion object {
        fun hasUsageAccess(ctx: Context): Boolean {
            val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
            } else {
                @Suppress("DEPRECATION")
                ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
            }
            return mode == AppOpsManager.MODE_ALLOWED
        }
    }
}
