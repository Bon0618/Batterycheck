package com.batterycheck.app

import androidx.test.core.app.ApplicationProvider
import com.batterycheck.app.analysis.Analyzer
import com.batterycheck.app.analysis.Breakdown
import com.batterycheck.app.analysis.ChartBucket
import com.batterycheck.app.data.SampleDb
import com.batterycheck.app.model.Component
import com.batterycheck.app.model.Sample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RollupTest {

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val now = 1_764_400_000_000L - 1_764_400_000_000L % 86_400_000L

    /** 큰 합계는 float 누적 오차가 있으므로 상대 오차로 비교 */
    private fun near(expected: Float, actual: Float) =
        assertEquals(expected, actual, maxOf(0.05f, kotlin.math.abs(expected) * 1e-4f))

    @Before
    fun setUp() {
        SampleDb.resetForTests()
    }

    @Test
    fun rollupKeepsReportTotalsAndShrinksRows() {
        val db = SampleDb.get(ctx)
        db.clear()
        StorageBenchmarkTest().seed(db, days = 5, now = now, offStepMs = 60_000L)
        val from = now - 5 * 86_400_000L
        val before = db.query(from, now)
        val dayBuckets = (0 until 5).map { ChartBucket(from + it * 86_400_000L, from + (it + 1) * 86_400_000L, "", null) }
        val hourBuckets = (0 until 48).map { ChartBucket(from + it * 3_600_000L, from + (it + 1) * 3_600_000L, "", null) }
        val r0 = Analyzer.report(before, from, now)
        val d0 = Analyzer.buckets(before, dayBuckets)
        val h0 = Analyzer.buckets(before, hourBuckets)
        val detail0 = Analyzer.detail(before, "com.android.chrome", from, now, 4000f)!!

        val (raw, rolled) = db.rollupBefore(now - 3 * 86_400_000L)
        assertTrue("rows $raw -> $rolled", rolled * 10 < raw)
        // 두 번 해도 바뀌지 않는다
        assertEquals(0 to 0, db.rollupBefore(now - 3 * 86_400_000L))

        val after = db.query(from, now)
        val r1 = Analyzer.report(after, from, now)
        near(r0.total.total, r1.total.total)
        near(r0.counterMah!!, r1.counterMah!!)
        assertEquals(r0.apps.size, r1.apps.size)
        for (a in r0.apps) {
            val b = r1.apps.first { it.pkg == a.pkg }
            near(a.totalMah, b.totalMah)
            assertEquals(a.durationMs.toDouble(), b.durationMs.toDouble(), 1000.0)
            assertEquals(a.avgCpu!!, b.avgCpu!!, 0.001f)
            assertEquals(a.avgBrightness ?: -1f, b.avgBrightness ?: -1f, 0.001f)
            for ((net, st) in a.byNetwork) near(st.mah, b.byNetwork.getValue(net).mah)
        }
        Analyzer.buckets(after, dayBuckets).zip(d0).forEach { (x, y) -> near(y.total, x.total) }
        // 시간대별 막대도 15분 단위로 합쳤으니 정시 경계에서 그대로
        Analyzer.buckets(after, hourBuckets).zip(h0).forEach { (x, y) -> near(y.total, x.total) }
        val detail1 = Analyzer.detail(after, "com.android.chrome", from, now, 4000f)!!
        detail0.byBrightness.zip(detail1.byBrightness).forEach { (x, y) ->
            assertEquals(x.first, y.first); near(x.second.mah, y.second.mah)
        }
        // 최근 3일 원본은 그대로
        assertEquals(db.query(now - 3 * 86_400_000L, now).count { true },
            before.count { it.start >= now - 3 * 86_400_000L })
    }

    @Test
    fun maintenanceRunShrinksFileWhileCharging() {
        val db = SampleDb.get(ctx)
        db.clear()
        StorageBenchmarkTest().seed(db, days = 10, now = now, offStepMs = 60_000L)
        db.writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        val before = db.fileBytes()
        val total0 = Analyzer.report(db.query(0, Long.MAX_VALUE), 0, Long.MAX_VALUE).total.total
        val prefs = com.batterycheck.app.data.Prefs(ctx)
        prefs.retentionDays = 35
        prefs.lastMaintenance = 0
        assertTrue(com.batterycheck.app.data.Maintenance.isDue(prefs, now, charging = false))
        val msg = com.batterycheck.app.data.Maintenance.run(ctx, now, charging = true)
        assertTrue(msg, msg.startsWith("정리"))
        assertTrue("$before -> ${db.fileBytes()}", db.fileBytes() < before / 2)
        near(total0, Analyzer.report(db.query(0, Long.MAX_VALUE), 0, Long.MAX_VALUE).total.total)
        // 방금 돌았으니 충전 중이 아니면 하루 동안 다시 돌지 않는다
        assertTrue(!com.batterycheck.app.data.Maintenance.isDue(prefs, now + 3_600_000L, charging = false))
        assertTrue(db.logs(5).any { it.tag == "storage" })
    }

    @Test
    fun singlePassBucketsMatchClipBasedReference() {
        val rnd = Random(3)
        var t = 1_000_000L
        val samples = (0 until 3000).map {
            val d = if (rnd.nextInt(20) == 0) rnd.nextLong(60_000, 7_200_000) else 10_000L
            val m = rnd.nextFloat()
            val s = Sample(
                start = t, end = t + d, pkg = "p", screenOn = true, brightness = 0.5f, autoBrightness = false,
                cpuLoad = 0.2f, gpuLoad = 0.1f, netType = com.batterycheck.app.model.NetType.WIFI, rxBytes = 0, txBytes = 0,
                charging = rnd.nextInt(10) == 0, measured = true, avgPowerMw = 1f, totalMah = m * 5,
                cpuMah = m, gpuMah = m, displayMah = m, networkMah = m, otherMah = m,
                levelStart = 1f, levelEnd = 1f, temperatureC = 1f,
            )
            t += d
            s
        }
        val buckets = (0 until 30).map { ChartBucket(1_000_000L + it * 3_600_000L, 1_000_000L + (it + 1) * 3_600_000L, "", null) }
        val fast = Analyzer.buckets(samples, buckets)
        val ref = buckets.map { b ->
            samples.filter { !it.charging }.mapNotNull { Analyzer.clip(it, b.start, b.end)?.first }
                .fold(Breakdown()) { acc, s -> acc + Breakdown.of(s) }
        }
        fast.zip(ref).forEach { (x, y) -> Component.entries.forEach { c -> assertEquals(y[c], x[c], 0.01f) } }
    }
}
