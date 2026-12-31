package com.batterycheck.app.collect

import android.content.Context
import android.content.pm.PackageManager
import com.batterycheck.app.analysis.BatteryStatsDump
import com.batterycheck.app.analysis.BatteryStatsParser
import com.batterycheck.app.analysis.WakeAnalysis
import com.batterycheck.app.analysis.WakeReport
import com.batterycheck.app.data.AppLog

/**
 * 시스템 배터리 기록(`dumpsys batterystats`) 읽기.
 *
 * DUMP 권한(Shizuku 나 PC 에서 한 번 부여, 재부팅해도 유지)과 사용 정보 접근 권한이 있으면 앱이 직접 읽고,
 * 안 되면 Shizuku 의 셸 권한으로 읽는다. 출력 원문은 저장하거나 로그에 남기지 않는다.
 */
object BatteryStatsReader {

    const val DUMP_PERMISSION = "android.permission.DUMP"

    sealed class Outcome {
        class Ok(val report: WakeReport) : Outcome()
        /** DUMP 권한도 Shizuku 사용 허용도 없음 */
        object NoAccess : Outcome()
        class Failed(val reason: String) : Outcome()
    }

    fun hasDumpPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(DUMP_PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** 읽어서 분석까지. 몇 초 걸릴 수 있으므로 백그라운드 스레드에서 부른다 */
    fun analyze(ctx: Context): Outcome {
        val failures = ArrayList<String>()
        var dump: BatteryStatsDump? = null
        if (hasDumpPermission(ctx)) {
            dump = read(failures, "앱") {
                ProcessBuilder("dumpsys", "-t", "60", "batterystats", "-c").redirectErrorStream(true).start()
            }
        }
        if (dump == null && ShizukuShell.state() == ShizukuShell.State.READY) {
            dump = read(failures, "Shizuku") {
                ShizukuShell.start("sh", "-c", "dumpsys -t 60 batterystats -c 2>&1")
            }
        }
        if (dump == null) {
            if (failures.isEmpty()) return Outcome.NoAccess
            val reason = failures.joinToString(", ")
            AppLog.w(ctx, "wake", "시스템 기록 읽기 실패: $reason")
            return Outcome.Failed(reason)
        }
        val own = ctx.packageName
        val packages = WakeAnalysis.apps(dump, own).map { it.key }.filter { !it.startsWith("#") }
        val report = WakeAnalysis.analyze(dump, DeviceSettings.standby(ctx, packages), own)
        // 진단용으로는 개수만 남긴다 (작업 이름에는 개인정보가 섞일 수 있음)
        AppLog.i(ctx, "wake", "시스템 기록 분석: 앱 ${dump.uids.size}개, 커널 wake lock ${dump.kernelWakelocks.size}개, " +
            "깨움 이유 ${dump.wakeupReasons.size}개, 추천 ${report.items.size}개")
        return Outcome.Ok(report)
    }

    private fun read(failures: MutableList<String>, via: String, start: () -> Process): BatteryStatsDump? = try {
        val process = start()
        val parser = BatteryStatsParser()
        var lines = 0
        var denied = false
        try {
            process.inputStream.bufferedReader().useLines { seq ->
                seq.forEach { line ->
                    if (lines++ < 5 && "Permission Denial" in line) denied = true
                    parser.feed(line)
                }
            }
            process.waitFor()
        } finally {
            process.destroy()
        }
        val dump = parser.finish()
        if (dump == null) failures += if (denied) "$via: 권한 거부" else "$via: 해석 실패(${lines}줄)"
        dump
    } catch (e: Exception) {
        failures += "$via: ${e.javaClass.simpleName}"
        null
    }

    /** Shizuku 로 DUMP 권한을 준다. 성공 여부는 실제 권한 상태로 확인한다 */
    fun grantDump(ctx: Context): Boolean {
        try {
            val process = ShizukuShell.start("sh", "-c", "pm grant ${ctx.packageName} $DUMP_PERMISSION 2>&1")
            try {
                process.inputStream.readBytes()
                process.waitFor()
            } finally {
                process.destroy()
            }
        } catch (e: Exception) {
            AppLog.w(ctx, "wake", "DUMP 권한 부여 실패: ${e.javaClass.simpleName}")
        }
        val ok = hasDumpPermission(ctx)
        AppLog.i(ctx, "wake", "DUMP 권한 ${if (ok) "있음" else "없음"}")
        return ok
    }
}
