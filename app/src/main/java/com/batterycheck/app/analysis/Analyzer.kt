package com.batterycheck.app.analysis

import com.batterycheck.app.model.Component
import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.SCREEN_OFF_PKG
import com.batterycheck.app.model.Sample
import kotlin.math.max
import kotlin.math.min

/** 구성 요소별 소모량(mAh) */
data class Breakdown(
    val cpu: Float = 0f,
    val gpu: Float = 0f,
    val display: Float = 0f,
    val network: Float = 0f,
    val other: Float = 0f,
) {
    val total: Float get() = cpu + gpu + display + network + other

    operator fun get(c: Component): Float = when (c) {
        Component.CPU -> cpu
        Component.GPU -> gpu
        Component.DISPLAY -> display
        Component.NETWORK -> network
        Component.OTHER -> other
    }

    operator fun plus(o: Breakdown) = Breakdown(
        cpu + o.cpu, gpu + o.gpu, display + o.display, network + o.network, other + o.other,
    )

    fun largest(): Component = Component.entries.maxBy { this[it] }

    companion object {
        fun of(s: Sample, f: Float = 1f) =
            Breakdown(s.cpuMah * f, s.gpuMah * f, s.displayMah * f, s.networkMah * f, s.otherMah * f)
    }
}

/** 어떤 조건(네트워크 종류, 밝기 구간 등)에서의 사용 시간과 소모량 */
data class ConditionStat(val durationMs: Long, val mah: Float, val breakdown: Breakdown) {
    /** 시간당 소모량(mAh/h) */
    val mahPerHour: Float get() = if (durationMs > 0) mah / (durationMs / 3_600_000f) else 0f
}

data class AppUsage(
    val pkg: String,
    val durationMs: Long,
    val breakdown: Breakdown,
    /** 0..1, 모르면 null */
    val avgCpu: Float?,
    val avgGpu: Float?,
    val avgBrightness: Float?,
    val autoBrightnessRatio: Float,
    val byNetwork: Map<NetType, ConditionStat>,
    val rxBytes: Long,
    val txBytes: Long,
    /** 실측(센서) 기반 비율 0..1 */
    val measuredRatio: Float,
    val avgPowerMw: Float,
) {
    val totalMah: Float get() = breakdown.total
}

data class Session(
    val pkg: String,
    val start: Long,
    val end: Long,
    val breakdown: Breakdown,
    val avgCpu: Float?,
    val avgGpu: Float?,
    val avgBrightness: Float?,
    val byNetwork: Map<NetType, ConditionStat>,
    val levelStart: Float,
    val levelEnd: Float,
) {
    val durationMs: Long get() = end - start
    val totalMah: Float get() = breakdown.total
    val mainNetwork: NetType get() = byNetwork.maxByOrNull { it.value.durationMs }?.key ?: NetType.NONE
}

data class BrightnessBucket(val label: String, val from: Float, val to: Float)

data class AppDetail(
    val usage: AppUsage,
    val byBrightness: List<Pair<BrightnessBucket, ConditionStat>>,
    val sessions: List<Session>,
    val insights: List<String>,
)

data class RangeReport(
    val from: Long,
    val to: Long,
    val apps: List<AppUsage>,
    val total: Breakdown,
    val chargingMs: Long,
    val measuredRatio: Float,
    /** 구간 내 배터리 잔량 변화 (시작 %, 끝 %) */
    val levelStart: Float?,
    val levelEnd: Float?,
    /** 같은 기간 배터리 전하량 카운터 기준 소모(mAh). 카운터 정보가 부족하면 null */
    val counterMah: Float? = null,
    /** 방전 구간 중 카운터 정보가 있는 시간 비율 */
    val counterCoverage: Float = 0f,
    /** 방전 중 잔량이 줄어든 양(%p) — 충전 구간의 상승은 제외 */
    val levelDropPct: Float = 0f,
    /** 출처별 소모량 */
    val bySource: Map<com.batterycheck.app.model.EnergySource, Float> = emptyMap(),
)

data class HourBucket(val hourStart: Long, val breakdown: Breakdown, val topPkg: String?)

object Analyzer {

    val BRIGHTNESS_BUCKETS = listOf(
        BrightnessBucket("0~25%", 0f, 0.25f),
        BrightnessBucket("25~50%", 0.25f, 0.5f),
        BrightnessBucket("50~75%", 0.5f, 0.75f),
        BrightnessBucket("75~100%", 0.75f, 1.01f),
    )

    /** 세션 분리 기준: 같은 앱이라도 이보다 긴 공백이 있으면 다른 세션 */
    const val SESSION_GAP_MS = 2 * 60_000L

    /** 범위 경계에 걸친 구간은 겹친 비율만큼만 반영한다. */
    fun clip(s: Sample, from: Long, to: Long): Pair<Sample, Float>? {
        val a = max(s.start, from)
        val b = min(s.end, to)
        if (b <= a || s.durationMs <= 0) return null
        val f = (b - a).toFloat() / s.durationMs
        if (f >= 0.999f) return s to 1f
        return s.copy(
            start = a, end = b,
            rxBytes = (s.rxBytes * f).toLong(), txBytes = (s.txBytes * f).toLong(),
            totalMah = s.totalMah * f,
            cpuMah = s.cpuMah * f, gpuMah = s.gpuMah * f, displayMah = s.displayMah * f,
            networkMah = s.networkMah * f, otherMah = s.otherMah * f,
            counterDropMah = s.counterDropMah?.times(f), rawMah = s.rawMah * f,
            awakeMs = if (s.awakeMs >= 0L) (s.awakeMs * f).toLong() else -1L,
        ) to f
    }

    private fun clipAll(samples: List<Sample>, from: Long, to: Long): List<Sample> =
        samples.mapNotNull { clip(it, from, to)?.first }

    /** 충전 중이 아닌(실제로 배터리를 쓴) 구간만 */
    private fun List<Sample>.discharging() = filter { !it.charging }

    fun report(samples: List<Sample>, from: Long, to: Long): RangeReport {
        val clipped = clipAll(samples, from, to)
        val dis = clipped.discharging()
        val apps = dis.groupBy { it.pkg }
            .map { (pkg, list) -> usageOf(pkg, list) }
            .sortedByDescending { it.totalMah }
        val total = dis.fold(Breakdown()) { acc, s -> acc + Breakdown.of(s) }
        val sorted = clipped.sortedBy { it.start }
        return RangeReport(
            from = from, to = to,
            apps = apps,
            total = total,
            chargingMs = clipped.filter { it.charging }.sumOf { it.durationMs },
            measuredRatio = weightedRatio(dis) { it.measured },
            levelStart = sorted.firstOrNull()?.levelStart,
            levelEnd = sorted.lastOrNull()?.levelEnd,
            counterMah = counterTotal(dis),
            counterCoverage = weightedRatio(dis) { it.counterDropMah != null },
            levelDropPct = dis.sumOf { (it.levelStart - it.levelEnd).coerceAtLeast(0f).toDouble() }.toFloat(),
            bySource = dis.groupBy { it.source }.mapValues { (_, l) -> l.sumOf { it.totalMah.toDouble() }.toFloat() },
        )
    }

    /** 카운터 정보가 90% 이상 있을 때만 합계를 낸다 */
    private fun counterTotal(dis: List<Sample>): Float? {
        if (dis.isEmpty() || weightedRatio(dis) { it.counterDropMah != null } < 0.9f) return null
        return dis.sumOf { (it.counterDropMah ?: 0f).toDouble() }.toFloat()
    }

    fun hourly(samples: List<Sample>, dayStart: Long, hours: Int = 24): List<HourBucket> =
        (0 until hours).map { h ->
            val a = dayStart + h * 3_600_000L
            val b = a + 3_600_000L
            val dis = clipAll(samples, a, b).discharging()
            val top = dis.filter { it.pkg != SCREEN_OFF_PKG }
                .groupBy { it.pkg }
                .maxByOrNull { (_, l) -> l.sumOf { it.totalMah.toDouble() } }?.key
            HourBucket(a, dis.fold(Breakdown()) { acc, s -> acc + Breakdown.of(s) }, top)
        }

    /**
     * 임의의 구간 목록별 소모량 (그래프 막대용, 충전 구간 제외).
     * [buckets] 는 시작 시각 순으로 이어져 있다고 가정. 샘플을 한 번만 훑고 복사본을 만들지 않는다.
     */
    fun buckets(samples: List<Sample>, buckets: List<ChartBucket>): List<Breakdown> {
        val n = buckets.size
        if (n == 0) return emptyList()
        val acc = Array(5) { FloatArray(n) } // cpu, gpu, display, network, other
        val starts = LongArray(n) { buckets[it].start }
        for (s in samples) {
            if (s.charging || s.durationMs <= 0) continue
            // 이 샘플과 겹치는 첫 막대
            var i = starts.binarySearch(s.start).let { if (it >= 0) it else maxOf(0, -it - 2) }
            while (i < n && buckets[i].start < s.end) {
                val b = buckets[i]
                val overlap = minOf(s.end, b.end) - maxOf(s.start, b.start)
                if (overlap > 0) {
                    val f = overlap.toFloat() / s.durationMs
                    acc[0][i] += s.cpuMah * f
                    acc[1][i] += s.gpuMah * f
                    acc[2][i] += s.displayMah * f
                    acc[3][i] += s.networkMah * f
                    acc[4][i] += s.otherMah * f
                }
                i++
            }
        }
        return List(n) { Breakdown(acc[0][it], acc[1][it], acc[2][it], acc[3][it], acc[4][it]) }
    }

    fun usageOf(pkg: String, list: List<Sample>): AppUsage {
        val duration = list.sumOf { it.durationMs }
        val bd = list.fold(Breakdown()) { acc, s -> acc + Breakdown.of(s) }
        val hours = duration / 3_600_000f
        val powerMw = list.sumOf { it.avgPowerMw.toDouble() * it.durationMs }.toFloat() /
            max(1L, duration)
        return AppUsage(
            pkg = pkg,
            durationMs = duration,
            breakdown = bd,
            avgCpu = weightedAvg(list) { it.cpuLoad },
            avgGpu = weightedAvg(list) { it.gpuLoad },
            avgBrightness = weightedAvg(list.filter { it.screenOn }) { it.brightness },
            autoBrightnessRatio = weightedRatio(list.filter { it.screenOn }) { it.autoBrightness },
            byNetwork = conditionMap(list) { it.netType },
            rxBytes = list.sumOf { it.rxBytes },
            txBytes = list.sumOf { it.txBytes },
            measuredRatio = weightedRatio(list) { it.measured },
            avgPowerMw = if (hours > 0f) powerMw else 0f,
        )
    }

    fun detail(samples: List<Sample>, pkg: String, from: Long, to: Long, capacityMah: Float?): AppDetail? {
        val list = clipAll(samples, from, to).discharging().filter { it.pkg == pkg }.sortedBy { it.start }
        if (list.isEmpty()) return null
        val usage = usageOf(pkg, list)
        val byBrightness = BRIGHTNESS_BUCKETS.mapNotNull { b ->
            val sub = list.filter { it.screenOn && it.brightness >= b.from && it.brightness < b.to }
            if (sub.isEmpty()) null else b to statOf(sub)
        }
        val sessions = sessions(list)
        return AppDetail(usage, byBrightness, sessions, Insights.forApp(usage, byBrightness, capacityMah))
    }

    /** 연속으로 사용한 구간을 세션으로 묶는다. [list] 는 한 앱의 샘플, 시작 시각 순. */
    fun sessions(list: List<Sample>): List<Session> {
        val out = mutableListOf<Session>()
        var cur = mutableListOf<Sample>()
        fun flush() {
            if (cur.isEmpty()) return
            val u = usageOf(cur.first().pkg, cur)
            out += Session(
                pkg = u.pkg,
                start = cur.first().start,
                end = cur.last().end,
                breakdown = u.breakdown,
                avgCpu = u.avgCpu,
                avgGpu = u.avgGpu,
                avgBrightness = u.avgBrightness,
                byNetwork = u.byNetwork,
                levelStart = cur.first().levelStart,
                levelEnd = cur.last().levelEnd,
            )
            cur = mutableListOf()
        }
        for (s in list) {
            val last = cur.lastOrNull()
            if (last != null && s.start - last.end > SESSION_GAP_MS) flush()
            cur += s
        }
        flush()
        return out.sortedByDescending { it.start }
    }

    private fun statOf(list: List<Sample>) = ConditionStat(
        durationMs = list.sumOf { it.durationMs },
        mah = list.sumOf { it.totalMah.toDouble() }.toFloat(),
        breakdown = list.fold(Breakdown()) { acc, s -> acc + Breakdown.of(s) },
    )

    private fun <K> conditionMap(list: List<Sample>, key: (Sample) -> K): Map<K, ConditionStat> =
        list.groupBy(key).mapValues { (_, l) -> statOf(l) }

    /** 시간 가중 평균. 음수(모름) 값은 제외. */
    private fun weightedAvg(list: List<Sample>, v: (Sample) -> Float): Float? {
        var sum = 0.0
        var w = 0L
        for (s in list) {
            val x = v(s)
            if (x >= 0f) {
                sum += x * s.durationMs; w += s.durationMs
            }
        }
        return if (w > 0) (sum / w).toFloat() else null
    }

    private fun weightedRatio(list: List<Sample>, p: (Sample) -> Boolean): Float {
        val total = list.sumOf { it.durationMs }
        if (total <= 0) return 0f
        return list.filter(p).sumOf { it.durationMs }.toFloat() / total
    }
}
