package com.batterycheck.app.collect

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import com.batterycheck.app.analysis.BackgroundRanking
import com.batterycheck.app.analysis.BgSuspect
import com.batterycheck.app.analysis.FgsEvent
import com.batterycheck.app.analysis.NetRecord
import com.batterycheck.app.data.AppLog

/** 시스템 통계에서 [start, end] 동안 백그라운드로 활동한 앱을 찾는다 (사용 정보 접근 권한 필요) */
object BackgroundCollector {

    data class Result(
        val suspects: List<BgSuspect>,
        val networkOk: Boolean,
        val fgsOk: Boolean,
    )

    fun collect(ctx: Context, start: Long, end: Long): Result {
        val net = ArrayList<NetRecord>()
        var networkOk = false
        val nsm = ctx.getSystemService(Context.NETWORK_STATS_SERVICE) as? NetworkStatsManager
        if (nsm != null) {
            // NetworkStatsManager 는 아직 이 상수로 망 종류를 받는다
            @Suppress("DEPRECATION")
            val types = listOf(ConnectivityManager.TYPE_WIFI to false, ConnectivityManager.TYPE_MOBILE to true)
            for ((type, mobile) in types) {
                try {
                    // subscriberId=null: Android 10 이상에서 모든 모바일 망 합계
                    val stats = nsm.querySummary(type, null, start, end)
                    try {
                        val b = NetworkStats.Bucket()
                        while (stats.hasNextBucket()) {
                            stats.getNextBucket(b)
                            net += NetRecord(
                                uid = b.uid, rxBytes = b.rxBytes, txBytes = b.txBytes,
                                background = b.state != NetworkStats.Bucket.STATE_FOREGROUND, mobile = mobile,
                            )
                        }
                    } finally {
                        stats.close()
                    }
                    networkOk = true
                } catch (e: Exception) {
                    AppLog.w(ctx, "background", "네트워크 통계 조회 실패(${if (mobile) "모바일" else "Wi-Fi"}): ${e.javaClass.simpleName}")
                }
            }
        }

        val fgs = ArrayList<FgsEvent>()
        var fgsOk = false
        if (Build.VERSION.SDK_INT >= 29 && ForegroundAppTracker.hasUsageAccess(ctx)) {
            try {
                val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
                // 구간 전에 시작해 아직 돌던 서비스도 잡도록 6시간 앞부터
                val events = usm.queryEvents(start - 6 * 3_600_000L, end)
                val e = UsageEvents.Event()
                while (events.hasNextEvent()) {
                    events.getNextEvent(e)
                    when (e.eventType) {
                        UsageEvents.Event.FOREGROUND_SERVICE_START -> fgs += FgsEvent(e.packageName, e.timeStamp, true)
                        UsageEvents.Event.FOREGROUND_SERVICE_STOP -> fgs += FgsEvent(e.packageName, e.timeStamp, false)
                    }
                }
                fgsOk = true
            } catch (e: Exception) {
                AppLog.w(ctx, "background", "서비스 기록 조회 실패: ${e.javaClass.simpleName}")
            }
        }

        val pm = ctx.packageManager
        val suspects = BackgroundRanking.rank(net, fgs, start, end, uidToKey = { uid ->
            BackgroundRanking.systemUidName(uid)?.let { "#uid:$uid" }
                ?: pm.getPackagesForUid(uid)?.firstOrNull()
                ?: "#uid:$uid"
        }).filter { it.key != ctx.packageName }
        return Result(suspects, networkOk, fgsOk)
    }

    /** 표시 이름 */
    fun label(ctx: Context, key: String): String {
        if (key.startsWith("#uid:")) {
            val uid = key.removePrefix("#uid:").toIntOrNull() ?: return key
            return BackgroundRanking.systemUidName(uid) ?: "앱 UID $uid"
        }
        return com.batterycheck.app.ui.AppLabels.label(ctx, key)
    }
}
