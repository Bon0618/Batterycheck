package com.batterycheck.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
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
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS samples")
        onCreate(db)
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
        )
    }

    companion object {
        private const val VERSION = 1

        @Volatile
        private var instance: SampleDb? = null

        fun get(ctx: Context): SampleDb =
            instance ?: synchronized(this) { instance ?: SampleDb(ctx).also { instance = it } }
    }
}
