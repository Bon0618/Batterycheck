package com.batterycheck.app.analysis

import kotlin.math.max
import kotlin.math.min

/**
 * 화면이 꺼진 동안 "무엇이 일했는지" 추정하기 위한 자료.
 *
 * 안드로이드는 일반 앱에 다른 앱의 CPU 사용량을 알려 주지 않는다. 대신 사용 정보 접근 권한으로
 *  - 앱(UID)별 백그라운드 데이터 사용량 (NetworkStatsManager)
 *  - 앱별 포그라운드 서비스 실행 기록 (UsageStatsManager: 음악·내비·업로드·동기화 등)
 * 은 볼 수 있다. 백그라운드 CPU 작업 대부분은 통신을 동반하므로 원인 앱을 찾는 단서가 된다.
 */
data class NetRecord(
    val uid: Int,
    val rxBytes: Long,
    val txBytes: Long,
    /** true = 앱이 백그라운드일 때의 통신 */
    val background: Boolean,
    val mobile: Boolean,
)

/** 포그라운드 서비스 시작/종료 이벤트 */
data class FgsEvent(val pkg: String, val ts: Long, val start: Boolean)

data class BgSuspect(
    /** 패키지 이름, 시스템 UID 이면 "#uid:1000" 형태 */
    val key: String,
    val bgBytes: Long,
    val fgBytes: Long,
    val mobileBytes: Long,
    val fgsMs: Long,
) {
    val score: Double get() = bgBytes.toDouble() + fgsMs / 60_000.0 * 200_000.0
}

object BackgroundRanking {

    /**
     * @param uidToKey UID → 패키지 이름(또는 표시용 키). 같은 UID 를 여러 앱이 공유하면 첫 번째
     */
    fun rank(
        net: List<NetRecord>,
        fgs: List<FgsEvent>,
        start: Long,
        end: Long,
        uidToKey: (Int) -> String,
        limit: Int = 8,
    ): List<BgSuspect> {
        val acc = HashMap<String, LongArray>() // bg, fg, mobile, fgsMs
        fun slot(k: String) = acc.getOrPut(k) { LongArray(4) }

        for (r in net) {
            val bytes = r.rxBytes + r.txBytes
            if (bytes <= 0) continue
            val a = slot(uidToKey(r.uid))
            if (r.background) a[0] += bytes else a[1] += bytes
            if (r.mobile) a[2] += bytes
        }

        // 포그라운드 서비스 실행 구간과 [start, end] 가 겹치는 시간
        val open = HashMap<String, Long>()
        for (e in fgs.sortedBy { it.ts }) {
            if (e.start) {
                open.putIfAbsent(e.pkg, e.ts)
            } else {
                val s = open.remove(e.pkg) ?: continue
                val o = min(e.ts, end) - max(s, start)
                if (o > 0) slot(e.pkg)[3] += o
            }
        }
        for ((pkg, s) in open) { // 아직 실행 중
            val o = end - max(s, start)
            if (o > 0) slot(pkg)[3] += o
        }

        return acc.map { (k, a) -> BgSuspect(k, a[0], a[1], a[2], a[3]) }
            .filter { it.bgBytes >= 50_000 || it.fgsMs >= 60_000 }
            .sortedByDescending { it.score }
            .take(limit)
    }

    /** 알려진 시스템 UID 의 이름 */
    fun systemUidName(uid: Int): String? = when (uid) {
        0 -> "커널·root 프로세스"
        1000 -> "Android 시스템"
        1001 -> "전화·모뎀 (radio)"
        1002 -> "블루투스"
        1010 -> "Wi-Fi"
        1013 -> "미디어 서버"
        1021 -> "GPS"
        1027 -> "NFC"
        1041 -> "오디오 서버"
        1051 -> "네트워크 DNS"
        1073 -> "네트워크 스택"
        2000 -> "shell (ADB·Shizuku)"
        -4 -> "삭제된 앱"
        -5 -> "테더링(핫스팟)"
        else -> null
    }
}
