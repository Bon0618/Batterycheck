package com.batterycheck.app.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.batterycheck.app.BatteryCheckApp
import com.batterycheck.app.R
import com.batterycheck.app.collect.SnapshotCollector
import com.batterycheck.app.data.Prefs
import com.batterycheck.app.data.SampleDb
import com.batterycheck.app.model.EnergyAttributor
import com.batterycheck.app.model.Sample
import com.batterycheck.app.model.Snapshot
import com.batterycheck.app.ui.AppLabels
import com.batterycheck.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** 화면에 보여줄 실시간 상태 */
data class LiveState(
    val running: Boolean = false,
    val snapshot: Snapshot? = null,
    val lastSample: Sample? = null,
    val cpuSource: String = "-",
    val gpuSource: String = "-",
    val currentSensor: Boolean = false,
    val samplesToday: Int = 0,
)

/**
 * 주기적으로 기기 상태를 측정해 구간별 소모량을 DB 에 기록하는 포그라운드 서비스.
 * 화면 켜짐/꺼짐, 충전기 연결 변화 시에는 즉시 측정해 구간 경계를 정확히 맞춘다.
 */
class MonitorService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val trigger = Channel<Unit>(Channel.CONFLATED)
    private lateinit var collector: SnapshotCollector
    private lateinit var prefs: Prefs
    private lateinit var db: SampleDb

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            trigger.trySend(Unit)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        collector = SnapshotCollector(this)
        prefs = Prefs(this)
        db = SampleDb.get(this)
        startInForeground(buildNotification("측정 준비 중…"))
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch { loop() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            prefs.monitoringEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(receiver)
        scope.cancel()
        _live.value = _live.value.copy(running = false)
        super.onDestroy()
    }

    private suspend fun loop() {
        var prev = collector.snapshot()
        var count = 0
        var lastCleanup = 0L
        publish(prev, null, count)
        while (scope.isActive) {
            withTimeoutOrNull(prefs.intervalSec.coerceIn(3, 120) * 1000L) { trigger.receive() }
            val cur = collector.snapshot()
            val sample = EnergyAttributor.attribute(prev, cur, capacityMah = prefs.capacityMah)
            if (sample != null) {
                db.insert(sample)
                count++
                prev = cur
            }
            publish(cur, sample, count)
            if (cur.wallTime - lastCleanup > 6 * 3_600_000L) {
                lastCleanup = cur.wallTime
                db.deleteOlderThan(cur.wallTime - prefs.retentionDays * 86_400_000L)
            }
        }
    }

    private fun publish(s: Snapshot, sample: Sample?, count: Int) {
        _live.value = LiveState(
            running = true,
            snapshot = s,
            lastSample = sample ?: _live.value.lastSample,
            cpuSource = collector.cpu.source.label,
            gpuSource = collector.gpu.sourceLabel,
            currentSensor = collector.battery.currentSupported,
            samplesToday = count,
        )
        if (s.screenOn) {
            val power = sample?.avgPowerMw?.roundToInt()
            val app = s.pkg?.let { AppLabels.label(this, it) } ?: "-"
            val text = if (s.charging) "충전 중 · ${s.levelPct.roundToInt()}%"
            else "$app · ${power ?: "-"} mW · ${s.levelPct.roundToInt()}%"
            try {
                NotificationManagerCompat.from(this).notify(NOTIF_ID, buildNotification(text))
            } catch (e: SecurityException) {
                // 알림 권한이 없으면 업데이트만 생략
            }
        }
    }

    private fun startInForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MonitorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, BatteryCheckApp.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle("배터리 소모 측정 중")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "측정 중지", stop)
            .build()
    }

    companion object {
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.batterycheck.app.STOP"

        private val _live = MutableStateFlow(LiveState())
        val live: StateFlow<LiveState> = _live

        fun start(ctx: Context) {
            Prefs(ctx).monitoringEnabled = true
            ContextCompat.startForegroundService(ctx, Intent(ctx, MonitorService::class.java))
        }

        fun stop(ctx: Context) {
            Prefs(ctx).monitoringEnabled = false
            ctx.stopService(Intent(ctx, MonitorService::class.java))
        }
    }
}
