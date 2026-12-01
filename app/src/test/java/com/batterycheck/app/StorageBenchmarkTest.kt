package com.batterycheck.app

import androidx.test.core.app.ApplicationProvider
import com.batterycheck.app.data.SampleDb
import com.batterycheck.app.model.EnergySource
import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.SCREEN_OFF_PKG
import com.batterycheck.app.model.Sample
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 저장 공간 측정용 (일반 테스트에서는 제외, ./gradlew testDebugUnitTest -Pbench).
 * 35일: 하루 화면 켜짐 6시간(10초 간격) + 꺼짐 18시간(약 1분 간격).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StorageBenchmarkTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    fun seed(db: SampleDb, days: Int, now: Long, offStepMs: Long) {
        val apps = listOf("com.android.chrome", "com.google.android.youtube", "com.kakao.talk", "com.example.game")
        val w = db.writableDatabase
        w.beginTransaction()
        var t = now - days * 86_400_000L
        var i = 0
        while (t < now) {
            val hourOfDay = ((t / 3_600_000L) % 24).toInt()
            val on = hourOfDay in 8..13
            val step = if (on) 10_000L else offStepMs
            val pkg = if (on) apps[(t / 1_800_000L % apps.size).toInt()] else SCREEN_OFF_PKG
            val mah = if (on) 1.2f else 0.4f * step / 60_000f
            db.insert(Sample(
                start = t, end = t + step, pkg = pkg, screenOn = on, brightness = if (on) (i % 4) / 4f + 0.1f else -1f,
                autoBrightness = false, cpuLoad = 0.3f, gpuLoad = 0.1f,
                netType = if (t / 7_200_000L % 3 == 0L) NetType.CELLULAR else NetType.WIFI,
                rxBytes = 12345, txBytes = 1234, charging = false, measured = true, avgPowerMw = 1500f,
                totalMah = mah, cpuMah = mah * 0.4f, gpuMah = mah * 0.1f, displayMah = mah * 0.3f,
                networkMah = mah * 0.1f, otherMah = mah * 0.1f, levelStart = 80f, levelEnd = 79.9f, temperatureC = 31.5f,
                source = EnergySource.CURRENT, currentMa = 432.1f, currentRaw = -432100, counterDropMah = mah,
                counterEndMah = 3000f, rawMah = mah, calibration = 1f,
            ))
            t += step; i++
        }
        w.setTransactionSuccessful(); w.endTransaction()
    }

    fun dbBytes(): Long {
        val f = ctx.getDatabasePath("samples.db")
        return listOf(f, File(f.path + "-wal"), File(f.path + "-journal")).sumOf { if (it.exists()) it.length() else 0L }
    }

    private fun scenario(name: String, offStepMs: Long, rollup: Boolean): String {
        SampleDb.resetForTests()
        val db = SampleDb.get(ctx)
        db.clear()
        db.writableDatabase.execSQL("VACUUM")
        val now = 1_764_400_000_000L
        seed(db, 35, now, offStepMs)
        if (rollup) db.rollupBefore(now - com.batterycheck.app.data.Maintenance.RAW_DAYS * 86_400_000L)
        db.writableDatabase.execSQL("VACUUM")
        db.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        val rows = db.count()
        val size = db.fileBytes()
        return "$name: rows=$rows bytes=$size (${size / 1024}KB) perDay=${size / 35 / 1024}KB"
    }

    @Test
    fun measure() {
        val before = scenario("BEFORE (off 1min, no rollup)", 60_000L, rollup = false)
        val after = scenario("AFTER (off 5min, rollup >3d)", 300_000L, rollup = true)
        println(before); println(after)
        File("build/storage-bench.txt").writeText("$before\n$after\n")
    }
}
