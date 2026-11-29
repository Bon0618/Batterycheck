package com.batterycheck.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.batterycheck.app.data.Prefs

/** 재부팅/앱 업데이트 후, 사용자가 측정을 켜 두었다면 다시 시작 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            if (Prefs(context).monitoringEnabled) {
                try {
                    MonitorService.start(context)
                } catch (e: Exception) {
                    // 백그라운드 시작 제한 등 — 다음에 앱을 열면 다시 시작됨
                }
            }
        }
    }
}
