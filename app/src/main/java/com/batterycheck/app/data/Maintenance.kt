package com.batterycheck.app.data

import android.content.Context

/**
 * 저장 공간 관리. 측정 서비스가 주기적으로 부른다.
 *  1. 보관 기간이 지난 기록 삭제
 *  2. [RAW_DAYS] 일보다 오래된 10초 단위 원본을 15분 요약으로 합치기 (리포트 합계는 그대로)
 *  3. 이벤트 로그 정리
 *  4. 빈 공간이 많으면 파일 크기 줄이기 (충전 중에만 — 디스크를 다시 쓰는 작업이라)
 *
 * 충전 중이면 6시간마다, 아니면 하루에 한 번만 돈다.
 */
object Maintenance {
    /** 원본(10초 단위)을 그대로 두는 기간. 진단 로그·세션 목록이 이 기간은 정밀하다 */
    const val RAW_DAYS = 3
    private const val LOG_KEEP = 3000
    private const val CHARGING_EVERY_MS = 6 * 3_600_000L
    private const val BATTERY_EVERY_MS = 24 * 3_600_000L

    fun isDue(prefs: Prefs, now: Long, charging: Boolean): Boolean {
        val last = prefs.lastMaintenance
        return now - last >= if (charging) CHARGING_EVERY_MS else BATTERY_EVERY_MS
    }

    fun run(ctx: Context, now: Long, charging: Boolean): String {
        val prefs = Prefs(ctx)
        val db = SampleDb.get(ctx)
        val t0 = System.currentTimeMillis()
        val sizeBefore = db.fileBytes()
        db.deleteOlderThan(now - prefs.retentionDays * 86_400_000L)
        val (raw, rolled) = db.rollupBefore(now - RAW_DAYS * 86_400_000L)
        db.trimLogs(LOG_KEEP)
        val freed = if (charging) db.vacuumIfWorth() else 0L
        prefs.lastMaintenance = now
        val msg = "정리: 원본 ${raw}행 → 요약 ${rolled}행, 파일 ${kb(sizeBefore)} → ${kb(db.fileBytes())}" +
            (if (freed > 0) " (압축 ${kb(freed)})" else "") + ", ${System.currentTimeMillis() - t0}ms"
        AppLog.i(ctx, "storage", msg)
        return msg
    }

    fun kb(b: Long) = if (b >= 1 shl 20) "%.1fMB".format(b / 1048576f) else "${b / 1024}KB"
}
