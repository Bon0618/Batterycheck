package com.batterycheck.app

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.batterycheck.app.analysis.Analyzer
import com.batterycheck.app.data.AppLog
import com.batterycheck.app.data.DataTransfer
import com.batterycheck.app.data.Diagnostics
import com.batterycheck.app.data.SampleDb
import com.batterycheck.app.model.EnergySource
import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.Sample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DataTransferTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val t0 = 1_764_000_000_000L

    @Before
    fun setUp() {
        SampleDb.resetForTests()
    }

    private fun s(i: Int, counter: Float?) = Sample(
        start = t0 + i * 10_000L, end = t0 + (i + 1) * 10_000L, pkg = if (i % 2 == 0) "com.a" else "com.b",
        screenOn = true, brightness = 0.5f, autoBrightness = false, cpuLoad = 0.3f, gpuLoad = 0.1f,
        netType = NetType.WIFI, rxBytes = 100, txBytes = 10, charging = false, measured = true, avgPowerMw = 1500f,
        totalMah = 1f, cpuMah = 0.4f, gpuMah = 0.1f, displayMah = 0.3f, networkMah = 0.1f, otherMah = 0.1f,
        levelStart = 80f, levelEnd = 80f, temperatureC = 30f, source = EnergySource.CURRENT, currentMa = 360f,
        currentRaw = -360000, counterDropMah = counter, counterEndMah = 3000f - i, rawMah = 1.2f, calibration = 0.833f,
    )

    @Test
    fun exportImportRoundTripSkipsDuplicates() {
        val db = SampleDb.get(ctx)
        db.clear()
        repeat(100) { db.insert(s(it, if (it == 5) null else 1f)) }
        val file = File(ctx.cacheDir, "export.csv")
        val n = DataTransfer.export(ctx, Uri.fromFile(file))
        assertEquals(100, n)
        assertTrue(file.readText().startsWith("#batterycheck,2\nstart_ms,end_ms,pkg"))

        // 그대로 다시 가져오면 전부 중복
        val again = DataTransfer.import(ctx, Uri.fromFile(file))
        assertEquals(0, again.inserted)
        assertEquals(100, again.skipped)

        // 비운 뒤 가져오면 값이 그대로 복원
        val before = db.query(0, Long.MAX_VALUE)
        db.clear()
        val r = DataTransfer.import(ctx, Uri.fromFile(file))
        assertEquals(100, r.inserted)
        val after = db.query(0, Long.MAX_VALUE)
        assertEquals(before, after)
        assertNull(after[5].counterDropMah)
    }

    @Test
    fun upgradeFromV1KeepsExistingData() {
        // v1 스키마로 DB 를 직접 만든 뒤 앱이 열면 열만 추가되고 기록은 남아야 한다
        val path = ctx.getDatabasePath("samples.db")
        path.parentFile?.mkdirs()
        path.delete()
        SQLiteDatabase.openOrCreateDatabase(path, null).use { v1 ->
            v1.execSQL(
                """CREATE TABLE samples (id INTEGER PRIMARY KEY AUTOINCREMENT, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL,
                pkg TEXT NOT NULL, screen_on INTEGER NOT NULL, brightness REAL NOT NULL, auto_brightness INTEGER NOT NULL,
                cpu REAL NOT NULL, gpu REAL NOT NULL, net INTEGER NOT NULL, rx INTEGER NOT NULL, tx INTEGER NOT NULL,
                charging INTEGER NOT NULL, measured INTEGER NOT NULL, power_mw REAL NOT NULL, total_mah REAL NOT NULL,
                cpu_mah REAL NOT NULL, gpu_mah REAL NOT NULL, display_mah REAL NOT NULL, network_mah REAL NOT NULL,
                other_mah REAL NOT NULL, level_start REAL NOT NULL, level_end REAL NOT NULL, temp_c REAL NOT NULL)"""
            )
            val v = ContentValues()
            listOf("start_ms" to t0, "end_ms" to t0 + 10_000).forEach { (k, x) -> v.put(k, x) }
            v.put("pkg", "com.old")
            listOf("screen_on", "auto_brightness", "net", "rx", "tx", "charging", "measured").forEach { v.put(it, 1) }
            listOf("brightness", "cpu", "gpu", "power_mw", "cpu_mah", "gpu_mah", "display_mah", "network_mah",
                "other_mah", "level_start", "level_end", "temp_c").forEach { v.put(it, 0.5) }
            v.put("total_mah", 2.5)
            v1.insert("samples", null, v)
            v1.version = 1
        }
        val db = SampleDb.get(ctx)
        val rows = db.query(0, Long.MAX_VALUE)
        assertEquals(1, rows.size)
        assertEquals("com.old", rows[0].pkg)
        assertEquals(2.5f, rows[0].totalMah, 0.001f)
        assertEquals(EnergySource.CURRENT, rows[0].source)
        assertNull(rows[0].counterDropMah)
        // 새 열·로그 테이블도 사용 가능
        db.insert(s(1, 1f))
        AppLog.i(ctx, "test", "hello")
        assertEquals(1, db.logs(10).size)
    }

    @Test
    fun reportCrossChecksAgainstChargeCounter() {
        val db = SampleDb.get(ctx)
        db.clear()
        repeat(60) { db.insert(s(it, 0.8f)) } // 센서 합계 60mAh, 카운터 48mAh
        val r = Analyzer.report(db.query(0, Long.MAX_VALUE), 0, Long.MAX_VALUE)
        assertEquals(60f, r.total.total, 0.01f)
        assertEquals(48f, r.counterMah!!, 0.01f)
        assertEquals(1f, r.counterCoverage, 0.001f)
        // 압축 조회에서도 같은 값
        val c = Analyzer.report(db.queryCompact(0, Long.MAX_VALUE, SampleDb.COMPACT_BUCKET_MS), 0, Long.MAX_VALUE)
        assertEquals(48f, c.counterMah!!, 0.01f)

        val text = Diagnostics.build(ctx)
        assertTrue(text.contains("=== 배터리 체크 진단"))
        assertTrue(text.contains("com.a"))
    }
}
