package com.batterycheck.app.analysis

/**
 * `dumpsys batterystats -c` (checkin 형식) 해석.
 *
 * 한 줄은 `9,<uid>,<분류>,<종류>,값...` 이며 "l" 분류가 마지막 충전(초기화) 이후의 합계다.
 * 시간 단위는 ms. 형식이 다르거나 모르는 줄은 조용히 건너뛴다.
 */

data class WakeStat(val name: String, val ms: Long, val count: Int)

/** 앱(UID) 하나가 마지막 충전 이후에 한 일 */
class UidStat(val uid: Int) {
    /** 화면이 꺼진 동안 폰을 깨워 둔 시간 (partial wake lock) */
    var wakelockMs = 0L
    val wakelocks = ArrayList<WakeStat>()
    /** 화면이 꺼진 동안 폰을 깨운 알람 횟수 */
    var alarms = 0
    /** 화면이 꺼진 동안 쓴 CPU 시간 */
    var screenOffCpuMs = 0L
    /** 통신 수신으로 폰이 깨어난 횟수 */
    var netWakeups = 0
    /** 위치(GPS) 사용 시간 — 화면 켜짐 포함 */
    var gpsMs = 0L
    var syncCount = 0
    var jobCount = 0
}

data class BatteryStatsDump(
    /** 통계를 모으기 시작한 시각(epoch ms), 모르면 0 */
    val startClockMs: Long,
    val screenOffMs: Long,
    /** 화면이 꺼진 동안 CPU 가 깨어 있던 시간 */
    val screenOffAwakeMs: Long,
    /** 화면 꺼짐 동안 소모(mAh), 모르면 null */
    val screenOffMah: Float?,
    /** 깊은 절전(deep doze)에 들어가 있던 시간 */
    val deepDozeMs: Long,
    val kernelWakelocks: List<WakeStat>,
    val wakeupReasons: List<WakeStat>,
    /** 신호 세기별 시간 [없음, 약함, 보통, 좋음, 아주 좋음] */
    val signalMs: List<Long>,
    val uids: Map<Int, UidStat>,
    /** appId → 패키지 이름들 */
    val packages: Map<Int, List<String>>,
)

class BatteryStatsParser {
    private var sawBattery = false
    private var startClockMs = 0L
    private var screenOffMs = 0L
    private var screenOffAwakeMs = 0L
    private var screenOffMah: Float? = null
    private var deepDozeMs = 0L
    private val kernel = ArrayList<WakeStat>()
    private val reasons = ArrayList<WakeStat>()
    private var signal: List<Long> = emptyList()
    private val uids = HashMap<Int, UidStat>()
    private val packages = HashMap<Int, ArrayList<String>>()

    fun feed(line: String) {
        // 기록(history) 줄은 양이 많고 쓰지 않는다
        if (!line.startsWith("9,") || line.startsWith("9,h")) return
        val f = split(line)
        if (f.size < 5) return
        val uid = f[1].toIntOrNull() ?: return
        val category = f[2]
        val type = f[3]
        val d = f.subList(4, f.size)
        if (category == "i") {
            if (type == "uid" && d.size >= 2) {
                val id = d[0].toIntOrNull() ?: return
                packages.getOrPut(id) { ArrayList() }.add(d[1])
            }
            return
        }
        if (category != "l") return
        fun long(i: Int) = d.getOrNull(i)?.toLongOrNull() ?: 0L
        fun int(i: Int) = d.getOrNull(i)?.toIntOrNull() ?: 0
        fun stat() = uids.getOrPut(uid) { UidStat(uid) }

        when (type) {
            "bt" -> if (d.size >= 8) {
                sawBattery = true
                startClockMs = long(5)
                screenOffMs = long(6)
                screenOffAwakeMs = long(7)
            }
            "dc" -> screenOffMah = d.getOrNull(5)?.toFloatOrNull()?.takeIf { it > 0f }
            "m" -> deepDozeMs = long(9)
            "sgt" -> signal = d.map { it.toLongOrNull() ?: 0L }
            "kwl" -> if (d.size >= 3) kernel += WakeStat(d[0], long(1), int(2))
            "wr" -> if (d.size >= 3) reasons += WakeStat(d[0], long(1), int(2))
            "wl" -> {
                // 이름 뒤에 [시간, 종류, 횟수, 현재, 최대, 총시간] 6개씩. 종류 "p" 가 partial wake lock
                var i = 1
                while (i + 5 < d.size) {
                    if (d[i + 1] == "p") {
                        val ms = long(i)
                        if (ms > 0L) {
                            val s = stat()
                            s.wakelockMs += ms
                            s.wakelocks += WakeStat(d[0], ms, int(i + 2))
                        }
                    }
                    i += 6
                }
            }
            "wua" -> if (d.size >= 2) stat().alarms += int(1)
            "ctf" -> if (d.size >= 2 && d[0] == "A") {
                // 주파수 n개의 전체 시간 다음에 화면 꺼짐 시간 n개
                val n = int(1)
                if (n > 0 && d.size >= 2 + 2 * n) {
                    var sum = 0L
                    for (i in 2 + n until 2 + 2 * n) sum += long(i)
                    if (sum > 0L) stat().screenOffCpuMs += sum
                }
            }
            // [12] 모바일, [13] Wi-Fi 수신으로 깨운 횟수
            "nt" -> if (d.size >= 14) {
                val n = int(12) + int(13)
                if (n > 0) stat().netWakeups += n
            }
            "sr" -> if (int(0) == GPS_SENSOR && long(1) > 0L) stat().gpsMs += long(1)
            "sy" -> if (d.size >= 3) stat().syncCount += int(2)
            "jb" -> if (d.size >= 3) stat().jobCount += int(2)
        }
    }

    /** 배터리 요약 줄이 하나도 없으면(권한 거부·다른 형식) null */
    fun finish(): BatteryStatsDump? {
        if (!sawBattery) return null
        return BatteryStatsDump(
            startClockMs, screenOffMs, screenOffAwakeMs, screenOffMah, deepDozeMs,
            kernel, reasons, signal, uids, packages,
        )
    }

    companion object {
        private const val GPS_SENSOR = -10000

        /** 쉼표로 나누되 따옴표로 감싼 이름 안의 쉼표는 유지 */
        fun split(line: String): List<String> {
            if (line.indexOf('"') < 0) return line.split(',')
            val out = ArrayList<String>()
            var i = 0
            while (true) {
                if (i < line.length && line[i] == '"') {
                    val end = line.indexOf("\",", i + 1)
                    if (end < 0) {
                        out += line.substring(i + 1).removeSuffix("\"")
                        break
                    }
                    out += line.substring(i + 1, end)
                    i = end + 2
                } else {
                    val comma = line.indexOf(',', i)
                    if (comma < 0) {
                        out += line.substring(i)
                        break
                    }
                    out += line.substring(i, comma)
                    i = comma + 1
                }
            }
            return out
        }
    }
}
