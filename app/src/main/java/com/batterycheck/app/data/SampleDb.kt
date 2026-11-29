package com.batterycheck.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.batterycheck.app.analysis.ChargeWindow
import com.batterycheck.app.model.EnergySource
import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.Sample

/** 측정 구간(Sample) 저장소. 10초 간격 기준 하루 약 8,600행. */
class SampleDb private constructor(ctx: Context) :
    SQLiteOpenHelper(ctx.applicationContext, "samples.db", null, VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE samples (
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              start_ms INTEGER NOT NULL,
              end_ms INTEGER NOT NULL,
              pkg TEXT NOT NULL,
              screen_on INTEGER NOT NULL,
              brightness REAL NOT NULL,
              auto_brightness INTEGER NOT NULL,
              cpu REAL NOT NULL,
              gpu REAL NOT NULL,
              net INTEGER NOT NULL,
              rx INTEGER NOT NULL,
              tx INTEGER NOT NULL,
              charging INTEGER NOT NULL,
              measured INTEGER NOT NULL,
              power_mw REAL NOT NULL,
              total_mah REAL NOT NULL,
              cpu_mah REAL NOT NULL,
              gpu_mah REAL NOT NULL,
              display_mah REAL NOT NULL,
              network_mah REAL NOT NULL,
              other_mah REAL NOT NULL,
              level_start REAL NOT NULL,
              level_end REAL NOT NULL,
              temp_c REAL NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_samples_start ON samples(start_ms)")
        db.execSQL("CREATE INDEX idx_samples_end ON samples(end_ms)")
        addV2(db)
    }

    /**
     * 버전 업그레이드 시 기존 기록을 지우지 않고 열만 추가한다.
     * (v1 → v2: 진단용 열 + 로그 테이블)
     */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) addV2(db)
    }

    private fun addV2(db: SQLiteDatabase) {
        V2_COLUMNS.forEach { (name, type) -> db.execSQL("ALTER TABLE samples ADD COLUMN $name $type") }
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS logs (
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              ts INTEGER NOT NULL,
              level TEXT NOT NULL,
              tag TEXT NOT NULL,
              msg TEXT NOT NULL
            )
            """.trimIndent()
        )
    }

    fun insert(s: Sample) {
        val v = ContentValues().apply {
            put("start_ms", s.start)
            put("end_ms", s.end)
            put("pkg", s.pkg)
            put("screen_on", if (s.screenOn) 1 else 0)
            put("brightness", s.brightness)
            put("auto_brightness", if (s.autoBrightness) 1 else 0)
            put("cpu", s.cpuLoad)
            put("gpu", s.gpuLoad)
            put("net", s.netType.code)
            put("rx", s.rxBytes)
            put("tx", s.txBytes)
            put("charging", if (s.charging) 1 else 0)
            put("measured", if (s.measured) 1 else 0)
            put("power_mw", s.avgPowerMw)
            put("total_mah", s.totalMah)
            put("cpu_mah", s.cpuMah)
            put("gpu_mah", s.gpuMah)
            put("display_mah", s.displayMah)
            put("network_mah", s.networkMah)
            put("other_mah", s.otherMah)
            put("level_start", s.levelStart)
            put("level_end", s.levelEnd)
            put("temp_c", s.temperatureC)
            put("source", s.source.code)
            put("current_ma", s.currentMa)
            put("current_raw", s.currentRaw)
            if (s.counterDropMah != null) put("counter_drop", s.counterDropMah) else putNull("counter_drop")
            put("counter_end", s.counterEndMah)
            put("raw_mah", s.rawMah)
            put("calib", s.calibration)
        }
        writableDatabase.insert("samples", null, v)
    }

    /** [from, to) 와 겹치는 모든 구간 */
    fun query(from: Long, to: Long): List<Sample> {
        val out = ArrayList<Sample>()
        readableDatabase.rawQuery(
            "SELECT * FROM samples WHERE end_ms > ? AND start_ms < ? ORDER BY start_ms",
            arrayOf(from.toString(), to.toString()),
        ).use { c -> while (c.moveToNext()) out += c.toSample() }
        return out
    }

    /**
     * 기간이 길면(주간·월간) 같은 조건의 구간을 15분 단위로 합쳐서 가져온다.
     * 합계(mAh, 시간, 통신량)는 그대로, 평균값(CPU·GPU·밝기·전력)은 시간 가중 평균으로 보존된다.
     */
    fun queryForRange(from: Long, to: Long): List<Sample> =
        if (to - from > COMPACT_THRESHOLD_MS) queryCompact(from, to, COMPACT_BUCKET_MS) else query(from, to)

    fun queryCompact(from: Long, to: Long, bucketMs: Long): List<Sample> {
        val dur = "(end_ms - start_ms)"
        fun wAvg(col: String, alias: String) =
            "SUM(CASE WHEN $col >= 0 THEN $col * $dur ELSE 0 END) AS ${alias}_w, " +
                "SUM(CASE WHEN $col >= 0 THEN $dur ELSE 0 END) AS ${alias}_d"
        val sql = """
            SELECT pkg, screen_on, net, charging, measured, auto_brightness,
              CAST(brightness * 4 AS INTEGER) AS bb,
              start_ms / $bucketMs AS tb,
              MIN(start_ms) AS s,
              SUM($dur) AS dur,
              ${wAvg("brightness", "br")}, ${wAvg("cpu", "cp")}, ${wAvg("gpu", "gp")},
              SUM(rx) AS rx, SUM(tx) AS tx,
              SUM(power_mw * $dur) AS pw,
              SUM(total_mah) AS t, SUM(cpu_mah) AS c, SUM(gpu_mah) AS g,
              SUM(display_mah) AS d, SUM(network_mah) AS n, SUM(other_mah) AS o,
              MAX(level_start) AS ls, MIN(level_end) AS le, AVG(temp_c) AS tc,
              MIN(source) AS src,
              ${wAvg("current_ma", "cm")},
              CASE WHEN COUNT(counter_drop) = COUNT(*) THEN SUM(counter_drop) END AS cd,
              MIN(counter_end) AS ce,
              SUM(CASE WHEN raw_mah >= 0 THEN raw_mah ELSE total_mah END) AS rm,
              SUM(calib * $dur) AS cw
            FROM samples WHERE end_ms > ? AND start_ms < ?
            GROUP BY pkg, screen_on, net, charging, measured, auto_brightness, bb, tb
            ORDER BY s
        """.trimIndent()
        val out = ArrayList<Sample>()
        readableDatabase.rawQuery(sql, arrayOf(from.toString(), to.toString())).use { c ->
            fun l(n: String) = c.getLong(c.getColumnIndexOrThrow(n))
            fun d(n: String) = c.getDouble(c.getColumnIndexOrThrow(n))
            fun i(n: String) = c.getInt(c.getColumnIndexOrThrow(n))
            fun avg(alias: String): Float {
                val w = d("${alias}_d")
                return if (w > 0) (d("${alias}_w") / w).toFloat() else -1f
            }
            while (c.moveToNext()) {
                val start = l("s")
                val duration = l("dur").coerceAtLeast(1)
                out += Sample(
                    start = start,
                    end = start + duration,
                    pkg = c.getString(c.getColumnIndexOrThrow("pkg")),
                    screenOn = i("screen_on") == 1,
                    brightness = avg("br"),
                    autoBrightness = i("auto_brightness") == 1,
                    cpuLoad = avg("cp"),
                    gpuLoad = avg("gp"),
                    netType = NetType.fromCode(i("net")),
                    rxBytes = l("rx"),
                    txBytes = l("tx"),
                    charging = i("charging") == 1,
                    measured = i("measured") == 1,
                    avgPowerMw = (d("pw") / duration).toFloat(),
                    totalMah = d("t").toFloat(),
                    cpuMah = d("c").toFloat(),
                    gpuMah = d("g").toFloat(),
                    displayMah = d("d").toFloat(),
                    networkMah = d("n").toFloat(),
                    otherMah = d("o").toFloat(),
                    levelStart = d("ls").toFloat(),
                    levelEnd = d("le").toFloat(),
                    temperatureC = d("tc").toFloat(),
                    source = EnergySource.fromCode(i("src")),
                    currentMa = avg("cm"),
                    counterDropMah = c.getColumnIndexOrThrow("cd").let { if (c.isNull(it)) null else c.getFloat(it) },
                    counterEndMah = d("ce").toFloat(),
                    rawMah = d("rm").toFloat(),
                    calibration = (d("cw") / duration).toFloat(),
                )
            }
        }
        return out
    }

    /**
     * 마지막으로 충전기를 뺀 뒤의 방전 구간.
     * 지금 충전 중이면 그 직전의 방전 구간(이전 충전 해제 ~ 이번 충전 시작)을 돌려준다.
     */
    fun chargeWindow(now: Long): ChargeWindow? {
        val lastDischargeEnd = scalarLong("SELECT MAX(end_ms) FROM samples WHERE charging = 0") ?: return null
        val prevChargeEnd = scalarLong(
            "SELECT MAX(end_ms) FROM samples WHERE charging = 1 AND end_ms <= ?", lastDischargeEnd,
        )
        val chargingNow = scalarLong("SELECT charging FROM samples ORDER BY end_ms DESC LIMIT 1") == 1L
        val start = prevChargeEnd
            ?: scalarLong("SELECT MIN(start_ms) FROM samples WHERE charging = 0")
            ?: return null
        val end = if (!chargingNow && now - lastDischargeEnd < 10 * 60_000L) now else lastDischargeEnd
        return ChargeWindow(start, end, hasCharge = prevChargeEnd != null, chargingNow = chargingNow)
    }

    private fun scalarLong(sql: String, vararg args: Long): Long? =
        readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }

    fun firstSampleTime(): Long? =
        readableDatabase.rawQuery("SELECT MIN(start_ms) FROM samples", null).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }

    fun deleteOlderThan(ts: Long) {
        writableDatabase.delete("samples", "end_ms < ?", arrayOf(ts.toString()))
    }

    fun clear() {
        writableDatabase.delete("samples", null, null)
    }

    private fun Cursor.toSample(): Sample {
        fun i(n: String) = getInt(getColumnIndexOrThrow(n))
        fun l(n: String) = getLong(getColumnIndexOrThrow(n))
        fun f(n: String) = getFloat(getColumnIndexOrThrow(n))
        return Sample(
            start = l("start_ms"),
            end = l("end_ms"),
            pkg = getString(getColumnIndexOrThrow("pkg")),
            screenOn = i("screen_on") == 1,
            brightness = f("brightness"),
            autoBrightness = i("auto_brightness") == 1,
            cpuLoad = f("cpu"),
            gpuLoad = f("gpu"),
            netType = NetType.fromCode(i("net")),
            rxBytes = l("rx"),
            txBytes = l("tx"),
            charging = i("charging") == 1,
            measured = i("measured") == 1,
            avgPowerMw = f("power_mw"),
            totalMah = f("total_mah"),
            cpuMah = f("cpu_mah"),
            gpuMah = f("gpu_mah"),
            displayMah = f("display_mah"),
            networkMah = f("network_mah"),
            otherMah = f("other_mah"),
            levelStart = f("level_start"),
            levelEnd = f("level_end"),
            temperatureC = f("temp_c"),
            source = EnergySource.fromCode(i("source")),
            currentMa = f("current_ma"),
            currentRaw = i("current_raw"),
            counterDropMah = getColumnIndexOrThrow("counter_drop").let { if (isNull(it)) null else getFloat(it) },
            counterEndMah = f("counter_end"),
            rawMah = f("raw_mah"),
            calibration = f("calib"),
        )
    }

    /** 가장 최근 구간 n개 (진단용, 최신순) */
    fun latest(n: Int): List<Sample> {
        val out = ArrayList<Sample>()
        readableDatabase.rawQuery("SELECT * FROM samples ORDER BY start_ms DESC LIMIT $n", null)
            .use { c -> while (c.moveToNext()) out += c.toSample() }
        return out
    }

    fun count(): Long = scalarLong("SELECT COUNT(*) FROM samples") ?: 0L

    // ---------- 로그 ----------

    fun addLog(ts: Long, level: String, tag: String, msg: String) {
        writableDatabase.insert("logs", null, ContentValues().apply {
            put("ts", ts); put("level", level); put("tag", tag); put("msg", msg)
        })
    }

    data class LogEntry(val ts: Long, val level: String, val tag: String, val msg: String)

    /** 최근 로그 n개 (오래된 것부터) */
    fun logs(n: Int): List<LogEntry> {
        val out = ArrayList<LogEntry>()
        readableDatabase.rawQuery("SELECT ts, level, tag, msg FROM logs ORDER BY id DESC LIMIT $n", null).use { c ->
            while (c.moveToNext()) out += LogEntry(c.getLong(0), c.getString(1), c.getString(2), c.getString(3))
        }
        return out.asReversed()
    }

    fun trimLogs(keep: Int) {
        writableDatabase.execSQL(
            "DELETE FROM logs WHERE id <= (SELECT id FROM logs ORDER BY id DESC LIMIT 1 OFFSET $keep)"
        )
    }

    fun clearLogs() {
        writableDatabase.delete("logs", null, null)
    }

    companion object {
        private const val VERSION = 2

        /** v2 에서 추가된 열 (진단·교차검증용) */
        private val V2_COLUMNS = listOf(
            "source" to "INTEGER NOT NULL DEFAULT 0",
            "current_ma" to "REAL NOT NULL DEFAULT -1",
            "current_raw" to "INTEGER NOT NULL DEFAULT 0",
            "counter_drop" to "REAL",
            "counter_end" to "REAL NOT NULL DEFAULT -1",
            "raw_mah" to "REAL NOT NULL DEFAULT -1",
            "calib" to "REAL NOT NULL DEFAULT 1",
        )

        /** 내보내기/가져오기 CSV 열 순서 (id 제외) */
        val CSV_COLUMNS = listOf(
            "start_ms", "end_ms", "pkg", "screen_on", "brightness", "auto_brightness", "cpu", "gpu", "net",
            "rx", "tx", "charging", "measured", "power_mw", "total_mah", "cpu_mah", "gpu_mah", "display_mah",
            "network_mah", "other_mah", "level_start", "level_end", "temp_c",
        ) + V2_COLUMNS.map { it.first }

        /** 이보다 긴 기간은 압축 조회 */
        const val COMPACT_THRESHOLD_MS = 2 * 86_400_000L
        const val COMPACT_BUCKET_MS = 15 * 60_000L

        @Volatile
        private var instance: SampleDb? = null

        /** 테스트마다 새 Application 이 만들어지므로 싱글턴을 비운다 */
        internal fun resetForTests() = synchronized(this) {
            instance?.close()
            instance = null
        }

        fun get(ctx: Context): SampleDb =
            instance ?: synchronized(this) { instance ?: SampleDb(ctx).also { instance = it } }
    }
}
