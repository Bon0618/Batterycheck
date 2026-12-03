package com.batterycheck.app

import com.batterycheck.app.analysis.BackgroundRanking
import com.batterycheck.app.analysis.FgsEvent
import com.batterycheck.app.analysis.NetRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundRankingTest {

    private val keys = mapOf(10100 to "com.cloud.sync", 10200 to "com.chat", 10300 to "com.music", 1000 to "#uid:1000")
    private fun key(uid: Int) = keys[uid] ?: "#uid:$uid"

    @Test
    fun ranksByBackgroundTrafficAndServiceTime() {
        val net = listOf(
            NetRecord(10100, 30_000_000, 2_000_000, background = true, mobile = true),   // 동기화 앱: 32MB 백그라운드
            NetRecord(10100, 1_000_000, 0, background = false, mobile = false),
            NetRecord(10200, 200_000, 100_000, background = true, mobile = false),       // 메신저 300KB
            NetRecord(1000, 10_000, 0, background = true, mobile = false),               // 너무 작음 → 제외
        )
        val fgs = listOf(
            FgsEvent("com.music", 0L, true),          // 구간 전에 시작해 계속 실행
            FgsEvent("com.chat", 10 * 60_000L, true),
            FgsEvent("com.chat", 12 * 60_000L, false), // 2분
        )
        val r = BackgroundRanking.rank(net, fgs, start = 5 * 60_000L, end = 35 * 60_000L, uidToKey = ::key)
        assertEquals(listOf("com.cloud.sync", "com.music", "com.chat"), r.map { it.key })
        val sync = r[0]
        assertEquals(32_000_000L, sync.bgBytes)
        assertEquals(1_000_000L, sync.fgBytes)
        assertEquals(32_000_000L, sync.mobileBytes)
        assertEquals(30 * 60_000L, r[1].fgsMs)   // 5분~35분 전체
        assertEquals(2 * 60_000L, r[2].fgsMs)
        assertTrue(r.none { it.key == "#uid:1000" })
    }

    @Test
    fun serviceOutsideWindowIsIgnored() {
        val fgs = listOf(FgsEvent("com.music", 0L, true), FgsEvent("com.music", 60_000L, false))
        val r = BackgroundRanking.rank(emptyList(), fgs, start = 10 * 60_000L, end = 20 * 60_000L, uidToKey = ::key)
        assertTrue(r.isEmpty())
    }

    @Test
    fun systemUidsHaveNames() {
        assertEquals("전화·모뎀 (radio)", BackgroundRanking.systemUidName(1001))
        assertEquals(null, BackgroundRanking.systemUidName(10123))
    }
}
