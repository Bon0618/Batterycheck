package com.batterycheck.app.collect

import android.content.Context
import android.os.SystemClock
import com.batterycheck.app.data.Prefs
import com.batterycheck.app.model.Snapshot

/** 모든 리더를 모아 한 시점의 [Snapshot] 을 만든다. */
class SnapshotCollector(ctx: Context) {
    val cpu = CpuReader()
    val gpu = GpuReader()
    val battery = BatteryReader(ctx)
    private val display = DisplayReader(ctx)
    private val network = NetworkReader(ctx)
    private val foreground = ForegroundAppTracker(ctx)
    private val prefs = Prefs(ctx)

    fun snapshot(): Snapshot {
        val now = System.currentTimeMillis()
        val screenOn = display.screenOn()
        val b = battery.read()
        updateCapacityEstimate(b)
        // 화면이 꺼져 있어도 이벤트는 계속 따라가야 다음 켜짐 때 앱을 정확히 안다
        val fg = foreground.current(now)
        return Snapshot(
            wallTime = now,
            elapsed = SystemClock.elapsedRealtime(),
            pkg = if (screenOn) fg else null,
            screenOn = screenOn,
            brightness = if (screenOn) display.brightness() else null,
            autoBrightness = display.autoBrightness(),
            cpuLoad = cpu.read(),
            gpuLoad = gpu.read(),
            netType = network.type(),
            rxTotal = network.rx(),
            txTotal = network.tx(),
            currentMa = b.currentMa,
            currentRaw = b.currentRaw,
            voltageMv = b.voltageMv,
            levelPct = b.levelPct,
            charging = b.charging,
            chargeCounterMah = b.chargeCounterMah,
            temperatureC = b.temperatureC,
            uptime = SystemClock.uptimeMillis(),
        )
    }

    /** 잔여 전하량 / 잔량% 로 완충 용량을 추정 (지수 이동 평균) */
    private fun updateCapacityEstimate(b: BatteryReader.Reading) {
        val cc = b.chargeCounterMah ?: return
        if (b.levelPct < 20f) return
        val full = cc / (b.levelPct / 100f)
        if (full !in 500f..30_000f) return
        val old = prefs.estimatedCapacityMah
        prefs.estimatedCapacityMah = if (old <= 0f) full else old * 0.95f + full * 0.05f
    }
}
