package com.batterycheck.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class BatteryCheckApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val ch = NotificationChannel(CHANNEL_ID, "배터리 측정", NotificationManager.IMPORTANCE_LOW).apply {
            description = "배터리 소모 측정이 실행 중임을 표시합니다"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    companion object {
        const val CHANNEL_ID = "monitor"
    }
}
