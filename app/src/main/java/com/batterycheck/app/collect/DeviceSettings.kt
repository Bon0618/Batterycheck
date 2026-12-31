package com.batterycheck.app.collect

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.PowerManager
import android.provider.Settings
import com.batterycheck.app.analysis.StandbySettings

/** 화면 꺼짐 소모와 관련된 기기 설정 읽기. 제조사마다 키가 달라 모르면 null */
object DeviceSettings {

    /** AOD 가 화면이 꺼진 동안 계속 켜져 있는지. 삼성 '탭해서 보기'는 false */
    fun aodAlwaysOn(ctx: Context): Boolean? {
        val cr = ctx.contentResolver
        fun system(key: String) = try { Settings.System.getInt(cr, key) } catch (e: Exception) { null }
        val samsung = system("aod_mode")
        if (samsung != null) return samsung == 1 && system("aod_tap_to_show_mode") != 1
        val aosp = try { Settings.Secure.getInt(cr, "doze_always_on") } catch (e: Exception) { null }
        return aosp?.let { it == 1 }
    }

    private fun globalFlag(ctx: Context, key: String): Boolean? =
        try { Settings.Global.getInt(ctx.contentResolver, key) == 1 } catch (e: Exception) { null }

    /** @param packages 원인 후보 앱들 — 배터리 최적화 제외 여부와 시스템 구성 요소 여부를 확인한다 */
    fun standby(ctx: Context, packages: Collection<String>): StandbySettings {
        val power = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val unrestricted = packages.filter { pkg ->
            try { power?.isIgnoringBatteryOptimizations(pkg) == true } catch (e: Exception) { false }
        }.toSet()
        return StandbySettings(
            aodAlwaysOn = aodAlwaysOn(ctx),
            wifiScanAlways = globalFlag(ctx, "wifi_scan_always_enabled"),
            bleScanAlways = globalFlag(ctx, "ble_scan_always_enabled"),
            unrestricted = unrestricted,
            systemComponents = packages.filter { isSystemComponent(ctx, it) }.toSet(),
        )
    }

    /** 런처 아이콘이 없는 시스템 앱 (미리 설치된 YouTube·인터넷 같은 일반 앱은 제외) */
    fun isSystemComponent(ctx: Context, pkg: String): Boolean = try {
        val pm = ctx.packageManager
        val info = pm.getApplicationInfo(pkg, 0)
        info.flags and ApplicationInfo.FLAG_SYSTEM != 0 && pm.getLaunchIntentForPackage(pkg) == null
    } catch (e: Exception) {
        false
    }
}
