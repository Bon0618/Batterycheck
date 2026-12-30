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
import com.batterycheck.app.data.AppLog
import com.batterycheck.app.data.Maintenance
import com.batterycheck.app.model.CounterCalibration
import com.batterycheck.app.model.EnergyAttributor
import com.batterycheck.app.model.EnergySource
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
            val what = when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> "화면 켜짐"
                Intent.ACTION_SCREEN_OFF -> "화면 꺼짐"
                Intent.ACTION_POWER_CONNECTED -> "충전기 연결"
                Intent.ACTION_POWER_DISCONNECTED -> "충전기 분리"
                else -> intent?.action ?: "?"
            }
            AppLog.i(this@MonitorService, "event", what)
            trigger.trySend(Unit)
        }
    }

    private lateinit var calibration: CounterCalibration

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        collector = SnapshotCollector(this)
        prefs = Prefs(this)
        db = SampleDb.get(this)
        calibration = CounterCalibration(
            prefs.calibrationSumIntegrated, prefs.calibrationSumCounter, prefs.calibrationWindows,
        )
        startInForeground(buildNotification("측정 준비 중…"))
        AppLog.i(this, "service", "측정 시작 (간격 ${prefs.intervalSec}초, 보정계수 ${"%.3f".format(calibration.ratio)})")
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
        AppLog.i(this, "service", "측정 종료")
        unregisterReceiver(receiver)
        scope.cancel()
        flush() // 모아 둔 구간 저장
        _live.value = _live.value.copy(running = false)
        super.onDestroy()
    }

    /** 아직 DB 에 쓰지 않은 구간 (1분 정도씩 모아서 한 번에 기록 → 쓰기 횟수·전력 절약) */
    private val pending = ArrayList<Sample>()

    @Synchronized
    private fun flush() {
        if (pending.isEmpty()) return
        try {
            db.insertAll(pending)
        } catch (e: Exception) {
            AppLog.e(this, "service", "기록 저장 실패 (${pending.size}개)", e)
        }
        pending.clear()
    }

    @Synchronized
    private fun enqueue(s: Sample) {
        pending += s
    }

    private suspend fun loop() {
        var prev = collector.snapshot()
        var count = 0
        AppLog.i(this, "service", "CPU: ${collector.cpu.source.label}, GPU: ${collector.gpu.sourceLabel}, " +
            "전류 단위: ${collector.battery.unit.name}, 용량: ${prefs.capacityMah?.toInt() ?: "미정"} mAh")
        publish(prev, null, count)
        var errors = 0
        while (scope.isActive) {
            // 화면이 꺼져 있으면 5분마다만 깨어난다. 그 구간은 전하량 카운터 차이로 계산하므로 정확도 손해가 없다.
            // (화면 켜짐·충전기 연결 등은 브로드캐스트로 즉시 깨어남)
            val waitMs = if (prev.screenOn) prefs.intervalSec.coerceIn(3, 120) * 1000L else SCREEN_OFF_INTERVAL_MS
            withTimeoutOrNull(waitMs) { trigger.receive() }
            try {
                val cur = collector.snapshot()
                val sample = EnergyAttributor.attribute(
                    prev, cur, capacityMah = prefs.capacityMah, currentScale = calibration.ratio,
                )
                if (sample != null) {
                    enqueue(sample)
                    count++
                    checkSample(prev, cur, sample)
                    // 상태가 바뀌었거나 충분히 모였으면 저장
                    val stateChanged = prev.screenOn != cur.screenOn || prev.charging != cur.charging
                    if (stateChanged || pending.size >= FLUSH_EVERY || !cur.screenOn) flush()
                    prev = cur
                }
                publish(cur, sample, count)
                if (Maintenance.isDue(prefs, cur.wallTime, cur.charging)) {
                    flush()
                    Maintenance.run(this, cur.wallTime, cur.charging)
                }
                errors = 0
            } catch (e: Exception) {
                // 한 번의 오류로 측정이 멈추지 않도록 기록만 하고 계속
                if (errors++ < 20) AppLog.e(this, "service", "측정 중 오류", e)
            }
        }
    }

    /** 보정계수 갱신 + 이상값 기록 */
    private fun checkSample(prev: Snapshot, cur: Snapshot, s: Sample) {
        when (s.source) {
            EnergySource.CURRENT -> {
                if (calibration.observe(s.rawMah, s.counterDropMah, s.charging)) {
                    prefs.calibrationSumIntegrated = calibration.sumIntegrated
                    prefs.calibrationSumCounter = calibration.sumCounter
                    prefs.calibrationWindows = calibration.windows
                    val (integ, counter) = calibration.lastWindow!!
                    AppLog.i(this, "calib", "보정계수 %.3f (최근 창: 전류 적분 %.1f mAh / 전하량 %.1f mAh, %d번째)"
                        .format(calibration.ratio, integ, counter, calibration.windows))
                }
            }
            else -> calibration.reset()
        }
        val dtMin = s.durationMs / 60_000
        if (dtMin >= 15) {
            AppLog.i(this, "gap", "긴 구간 ${dtMin}분 (${if (s.screenOn) "화면 켜짐" else "화면 꺼짐"}), " +
                "출처 ${s.source.label}, %.1f mAh, 잔량 %.0f→%.0f%%".format(s.totalMah, s.levelStart, s.levelEnd))
        }
        if (s.currentMa > 5000f) {
            AppLog.w(this, "anomaly", "비정상적으로 큰 전류 %.0f mA (원본 %d, 단위 %s)"
                .format(s.currentMa, s.currentRaw, collector.battery.unit.name))
        }
        if (!s.charging) {
            val drop = s.counterDropMah
            if (drop != null && drop < -5f) {
                AppLog.w(this, "anomaly", "방전 중 전하량 증가 %.1f mAh (%.1f → %.1f)"
                    .format(-drop, prev.chargeCounterMah ?: -1f, cur.chargeCounterMah ?: -1f))
            }
            if (cur.levelPct > prev.levelPct + 0.5f) {
                AppLog.w(this, "anomaly", "방전 중 잔량 증가 %.0f%% → %.0f%%".format(prev.levelPct, cur.levelPct))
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
        // 알림 갱신은 시스템 UI 를 다시 그리게 하므로 화면이 켜져 있을 때 1분에 한 번만, 내용이 바뀐 경우에만
        val now = s.wallTime
        if (s.screenOn && (now - lastNotifyAt >= NOTIFY_EVERY_MS || s.charging != lastNotifyCharging)) {
            val power = sample?.avgPowerMw?.roundToInt()
            val app = s.pkg?.let { AppLabels.label(this, it) } ?: "-"
            val text = if (s.charging) "충전 중 · ${s.levelPct.roundToInt()}%"
            else "$app · ${power ?: "-"} mW · ${s.levelPct.roundToInt()}%"
            if (text != lastNotifyText) {
                try {
                    NotificationManagerCompat.from(this).notify(NOTIF_ID, buildNotification(text))
                } catch (e: SecurityException) {
                    // 알림 권한이 없으면 업데이트만 생략
                }
                lastNotifyText = text
            }
            lastNotifyAt = now
            lastNotifyCharging = s.charging
        }
    }

    private var lastNotifyAt = 0L
    private var lastNotifyText = ""
    private var lastNotifyCharging = false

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
        const val SCREEN_OFF_INTERVAL_MS = 5 * 60_000L
        const val NOTIFY_EVERY_MS = 60_000L
        /** 화면 켜짐 10초 간격 기준 1분마다 기록 */
        const val FLUSH_EVERY = 6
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
