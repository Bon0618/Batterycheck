package com.batterycheck.app.data

import android.content.Context
import android.util.Log

/**
 * 진단용 이벤트 로그. DB 의 logs 테이블에 저장하고 최근 [KEEP] 개만 유지한다.
 * (측정 시작/중지, 화면·충전 상태 변화, 단위 판정, 보정계수 변경, 이상값, 오류 등)
 */
object AppLog {
    private const val KEEP = 3000
    private var writes = 0

    fun i(ctx: Context, tag: String, msg: String) = write(ctx, "I", tag, msg)
    fun w(ctx: Context, tag: String, msg: String) = write(ctx, "W", tag, msg)
    fun e(ctx: Context, tag: String, msg: String, t: Throwable? = null) =
        write(ctx, "E", tag, if (t != null) "$msg: ${t.javaClass.simpleName}: ${t.message}" else msg)

    @Synchronized
    private fun write(ctx: Context, level: String, tag: String, msg: String) {
        when (level) {
            "E" -> Log.e("BatteryCheck/$tag", msg)
            "W" -> Log.w("BatteryCheck/$tag", msg)
            else -> Log.i("BatteryCheck/$tag", msg)
        }
        try {
            val db = SampleDb.get(ctx)
            db.addLog(System.currentTimeMillis(), level, tag, msg)
            if (++writes % 200 == 0) db.trimLogs(KEEP)
        } catch (e: Exception) {
            Log.e("BatteryCheck/log", "로그 저장 실패", e)
        }
    }
}
