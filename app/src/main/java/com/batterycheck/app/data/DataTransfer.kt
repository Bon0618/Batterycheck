package com.batterycheck.app.data

import android.content.Context
import android.net.Uri
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * 측정 기록 내보내기/가져오기 (CSV).
 *
 * 형식: 첫 줄 "#batterycheck,<형식버전>", 둘째 줄 열 이름, 이후 한 행에 구간 하나.
 * 엑셀 등에서 바로 열 수 있고, 가져올 때는 이미 있는 구간(시작 시각 + 앱 같음)은 건너뛴다.
 */
object DataTransfer {
    private const val MAGIC = "#batterycheck"
    private const val FORMAT = 2

    data class ImportResult(val inserted: Int, val skipped: Int, val invalid: Int)

    fun export(ctx: Context, uri: Uri, onProgress: (Int) -> Unit = {}): Int {
        val db = SampleDb.get(ctx).readableDatabase
        val cols = SampleDb.CSV_COLUMNS
        var n = 0
        val out = ctx.contentResolver.openOutputStream(uri, "wt") ?: error("파일을 열 수 없습니다")
        OutputStreamWriter(out, Charsets.UTF_8).buffered(1 shl 16).use { w ->
            w.write("$MAGIC,$FORMAT\n")
            w.write(cols.joinToString(",")); w.write("\n")
            db.rawQuery("SELECT ${cols.joinToString(",")} FROM samples ORDER BY start_ms", null).use { c ->
                val row = StringBuilder()
                while (c.moveToNext()) {
                    row.setLength(0)
                    for (i in cols.indices) {
                        if (i > 0) row.append(',')
                        if (!c.isNull(i)) row.append(c.getString(i))
                    }
                    row.append('\n')
                    w.write(row.toString())
                    if (++n % 5000 == 0) onProgress(n)
                }
            }
        }
        AppLog.i(ctx, "data", "내보내기 ${n}개 구간")
        return n
    }

    fun import(ctx: Context, uri: Uri, onProgress: (Int) -> Unit = {}): ImportResult {
        val db = SampleDb.get(ctx).writableDatabase
        val known = SampleDb.CSV_COLUMNS.toSet()
        var inserted = 0
        var skipped = 0
        var invalid = 0
        val input = ctx.contentResolver.openInputStream(uri) ?: error("파일을 열 수 없습니다")
        BufferedReader(InputStreamReader(input, Charsets.UTF_8), 1 shl 16).use { r ->
            val first = r.readLine() ?: error("빈 파일입니다")
            require(first.startsWith(MAGIC)) { "배터리 체크에서 내보낸 파일이 아닙니다" }
            val header = (r.readLine() ?: error("열 이름이 없습니다")).split(',')
            // 파일의 열 중 이 버전이 아는 것만 사용 (구버전 파일도 가져올 수 있게)
            val use = header.withIndex().filter { it.value in known }
            require(use.any { it.value == "start_ms" } && use.any { it.value == "pkg" }) { "필수 열(start_ms, pkg)이 없습니다" }
            val colNames = use.map { it.value }
            val placeholders = colNames.joinToString(",") { "?" }
            val stmt = db.compileStatement(
                "INSERT INTO samples (${colNames.joinToString(",")}) " +
                    "SELECT $placeholders WHERE NOT EXISTS (SELECT 1 FROM samples WHERE start_ms = ? AND pkg = ?)"
            )
            val startIdx = colNames.indexOf("start_ms")
            val pkgIdx = colNames.indexOf("pkg")
            db.beginTransaction()
            try {
                var line = r.readLine()
                var rows = 0
                while (line != null) {
                    if (line.isNotBlank()) {
                        val parts = line.split(',')
                        if (parts.size != header.size) {
                            invalid++
                        } else {
                            stmt.clearBindings()
                            use.forEachIndexed { i, col ->
                                val v = parts[col.index]
                                if (v.isEmpty()) stmt.bindNull(i + 1) else stmt.bindString(i + 1, v)
                            }
                            stmt.bindString(colNames.size + 1, parts[use[startIdx].index])
                            stmt.bindString(colNames.size + 2, parts[use[pkgIdx].index])
                            try {
                                if (stmt.executeInsert() == -1L) skipped++ else inserted++
                            } catch (e: android.database.SQLException) {
                                invalid++ // 필수 값이 비어 있는 행 등
                            }
                        }
                        if (++rows % 5000 == 0) {
                            onProgress(rows)
                            db.setTransactionSuccessful(); db.endTransaction(); db.beginTransaction()
                        }
                    }
                    line = r.readLine()
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        AppLog.i(ctx, "data", "가져오기: 추가 $inserted, 중복 건너뜀 $skipped, 형식 오류 $invalid")
        return ImportResult(inserted, skipped, invalid)
    }
}
