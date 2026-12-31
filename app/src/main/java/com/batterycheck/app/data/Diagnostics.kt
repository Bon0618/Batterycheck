package com.batterycheck.app.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.batterycheck.app.analysis.Analyzer
import com.batterycheck.app.collect.BatteryStatsReader
import com.batterycheck.app.collect.ShizukuShell
import com.batterycheck.app.collect.ForegroundAppTracker
import com.batterycheck.app.model.EnergySource
import com.batterycheck.app.service.MonitorService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 문제 확인용 진단 리포트(텍스트). 클립보드로 복사해 그대로 붙여 넣을 수 있게 만든다.
 * 개인정보: 앱 패키지 이름과 측정값만 들어가며, 화면 내용·위치 등은 없다.
 */
object Diagnostics {

    /** 이 앱 프로세스 자체가 쓴 CPU 시간과 메모리 (측정 앱 자체의 부담 확인용) */
    fun selfUsage(): String? = try {
        val stat = java.io.File("/proc/self/stat").readText()
        // 두 번째 필드(프로세스 이름)에 공백이 있을 수 있어 ')' 뒤부터 센다
        val f = stat.substring(stat.lastIndexOf(')') + 2).split(' ')
        val ticks = f[11].toLong() + f[12].toLong() // utime + stime (14, 15번째 필드)
        val cpuSec = ticks / 100.0
        val upMs = android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()
        val rt = Runtime.getRuntime()
        val heapMb = (rt.totalMemory() - rt.freeMemory()) / 1048576.0
        "앱 자체: CPU %.1f초 / 실행 %.1f시간 (%.3f%%), Java 힙 %.1fMB".format(
            Locale.ROOT, cpuSec, upMs / 3_600_000.0, cpuSec * 1000 / upMs.coerceAtLeast(1) * 100, heapMb,
        )
    } catch (e: Exception) {
        null
    }

    fun build(ctx: Context, sampleLines: Int = 120, logLines: Int = 200): String {
        val db = SampleDb.get(ctx)
        val prefs = Prefs(ctx)
        val now = System.currentTimeMillis()
        val dt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT)
        val sb = StringBuilder()
        fun line(s: String = "") = sb.append(s).append('\n')
        fun f1(v: Float) = "%.1f".format(Locale.ROOT, v)

        line("=== 배터리 체크 진단 ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(now))} ===")
        val pkg = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        line("앱 ${pkg?.versionName} / 기기 ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        val live = MonitorService.live.value
        val notif = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        line("측정 ${if (live.running) "실행 중" else "꺼짐"} (설정 ${if (prefs.monitoringEnabled) "켬" else "끔"}), 간격 ${prefs.intervalSec}초, " +
            "사용정보권한 ${if (ForegroundAppTracker.hasUsageAccess(ctx)) "O" else "X"}, 알림 ${if (notif) "O" else "X"}")
        line("CPU ${live.cpuSource}, GPU ${live.gpuSource}, 전류센서 ${if (live.currentSensor) "O" else "?"}, 전류단위 ${prefs.currentUnit}")
        line("용량: 수동 ${prefs.manualCapacityMah} / 자동추정 ${f1(prefs.estimatedCapacityMah)} mAh → 사용 ${prefs.capacityMah?.let { f1(it) } ?: "없음"}")
        line("보정계수 ${"%.3f".format(Locale.ROOT, prefs.calibrationRatio)} (반영된 창 ${prefs.calibrationWindows}개), 기록 ${db.count()}개 구간, 보관 ${prefs.retentionDays}일")
        val (rawRows, rolledRows) = db.rowCounts()
        line("저장: DB ${Maintenance.kb(db.fileBytes())}, 원본 ${rawRows}행 + 15분요약 ${rolledRows}행, " +
            "마지막 정리 ${if (prefs.lastMaintenance > 0) dt.format(Date(prefs.lastMaintenance)) else "없음"}")
        selfUsage()?.let { line(it) }
        line("상세 분석: DUMP 권한 ${if (BatteryStatsReader.hasDumpPermission(ctx)) "O" else "X"}, Shizuku ${ShizukuShell.state()}")
        live.snapshot?.let { s ->
            line("현재: 잔량 ${f1(s.levelPct)}%, 원본전류 ${s.currentRaw}, ${s.currentMa?.let { f1(it) + "mA" } ?: "-"}, " +
                "${s.voltageMv}mV, 전하량 ${s.chargeCounterMah?.let { f1(it) } ?: "-"}mAh, 충전 ${s.charging}, 화면 ${s.screenOn}")
        }

        // 마지막 충전 이후 요약: 센서 적분 vs 전하량 카운터 vs 잔량
        line()
        val w = db.chargeWindow(now)
        if (w == null) {
            line("[충전 이후] 기록 없음")
        } else {
            val samples = db.queryForRange(w.start, w.end)
            val r = Analyzer.report(samples, w.start, w.end)
            val cap = prefs.capacityMah
            line("[충전 이후] ${dt.format(Date(w.start))} ~ ${dt.format(Date(w.end))} (충전기록 ${w.hasCharge}, 지금충전 ${w.chargingNow})")
            line("  잔량 ${r.levelStart?.let { f1(it) }} → ${r.levelEnd?.let { f1(it) }}%, 방전 중 감소 합계 ${f1(r.levelDropPct)}%p, " +
                "방전시간 ${r.apps.sumOf { it.durationMs } / 60_000}분")
            val total = r.total.total
            line("  앱 표시 합계 ${f1(total)} mAh" + (cap?.let { " = ${f1(total / it * 100)}%" } ?: ""))
            line("  출처별: " + EnergySource.entries.joinToString(", ") { "${it.label} ${f1(r.bySource[it] ?: 0f)}" })
            val raw = samples.filter { !it.charging && it.source == EnergySource.CURRENT }.sumOf { it.rawMah.toDouble() }
            line("  전류 적분(보정 전) ${f1(raw.toFloat())} mAh")
            r.counterMah?.let { c ->
                line("  전하량 카운터 감소 ${f1(c)} mAh" + (cap?.let { " = ${f1(c / it * 100)}%" } ?: "") +
                    " (커버리지 ${(r.counterCoverage * 100).toInt()}%)")
                if (r.levelDropPct > 1f) line("  카운터/잔량 역산 용량 ${f1(c / (r.levelDropPct / 100f))} mAh")
            } ?: line("  전하량 카운터: 정보 부족 (커버리지 ${(r.counterCoverage * 100).toInt()}%)")

            val off = samples.filter { !it.charging && !it.screenOn }
            val known = off.filter { it.awakeMs >= 0 }
            val knownMs = known.sumOf { it.durationMs }
            line("  화면 꺼짐 ${off.sumOf { it.durationMs } / 60_000}분, CPU 깨어 있던 비율 " +
                (if (knownMs > 0) "${f1(known.sumOf { it.awakeMs } * 100f / knownMs)}% (기록 ${knownMs / 60_000}분)" else "기록 없음"))

            // 평균 전류가 가장 큰 구간 — 순간 튀는 값(단위 오판 등)이 합계를 부풀렸는지 확인용
            line()
            line("[충전 이후 평균 전류 상위 15개 구간]")
            line("시작|초|앱|화면|출처|원본전류|구간mA|mAh|카운터감소")
            samples.filter { !it.charging && it.durationMs > 0 }
                .sortedByDescending { it.totalMah / (it.durationMs / 3_600_000f) }
                .take(15)
                .forEach { x ->
                    line(listOf(
                        dt.format(Date(x.start)), (x.durationMs / 1000).toString(), x.pkg.takeLast(28),
                        if (x.screenOn) "on" else "off", x.source.label, x.currentRaw.toString(),
                        f1(x.totalMah / (x.durationMs / 3_600_000f)), "%.3f".format(Locale.ROOT, x.totalMah),
                        x.counterDropMah?.let { "%.2f".format(Locale.ROOT, it) } ?: "-",
                    ).joinToString("|"))
                }
        }

        line()
        line("[최근 구간 $sampleLines 개, 최신순]")
        line("시작|초|앱|화면|출처|원본전류|mA|보정|mAh|보정전|카운터감소|카운터|잔량|충전")
        db.latest(sampleLines).forEach { s ->
            line(listOf(
                dt.format(Date(s.start)), (s.durationMs / 1000).toString(), s.pkg.takeLast(28),
                if (s.screenOn) "on" else "off", s.source.label, s.currentRaw.toString(),
                f1(s.currentMa), "%.2f".format(Locale.ROOT, s.calibration), "%.3f".format(Locale.ROOT, s.totalMah),
                "%.3f".format(Locale.ROOT, s.rawMah), s.counterDropMah?.let { "%.2f".format(Locale.ROOT, it) } ?: "-",
                f1(s.counterEndMah), "${f1(s.levelStart)}>${f1(s.levelEnd)}", if (s.charging) "Y" else "",
            ).joinToString("|"))
        }

        line()
        line("[이벤트 로그 최근 $logLines 개]")
        db.logs(logLines).forEach { e -> line("${dt.format(Date(e.ts))} ${e.level}/${e.tag}: ${e.msg}") }
        return sb.toString()
    }
}
