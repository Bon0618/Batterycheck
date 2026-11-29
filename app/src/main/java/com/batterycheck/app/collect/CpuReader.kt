package com.batterycheck.app.collect

import java.io.File

/**
 * CPU 부하(0..1) 측정.
 *
 * 1순위: /proc/stat — 실제 사용률. (Android 8 이상 일반 앱은 대부분 차단됨)
 * 2순위: 코어별 현재 클럭 — (현재-최소)/(최대-최소) 를 코어 최대 클럭으로 가중 평균.
 *        큰 코어일수록 전력을 많이 쓰므로 가중치를 크게 준다.
 *        CPU 거버너는 부하에 맞춰 클럭을 올리므로 부하의 좋은 대리 지표가 된다.
 */
class CpuReader {

    enum class Source(val label: String) {
        PROC_STAT("/proc/stat 실측"),
        FREQUENCY("코어 클럭 기반 추정"),
        NONE("지원 안 됨"),
    }

    private data class Core(val dir: File, val minKhz: Long, val maxKhz: Long)

    private var prevTotal = -1L
    private var prevIdle = -1L
    private var procStatOk = true

    private val cores: List<Core> by lazy {
        val dirs = File("/sys/devices/system/cpu").listFiles { f -> f.name.matches(Regex("cpu\\d+")) }
            ?: emptyArray()
        dirs.sortedBy { it.name.removePrefix("cpu").toInt() }.mapNotNull { d ->
            val max = readLong(File(d, "cpufreq/cpuinfo_max_freq")) ?: return@mapNotNull null
            val min = readLong(File(d, "cpufreq/cpuinfo_min_freq")) ?: 0L
            if (max <= min) null else Core(d, min, max)
        }
    }

    var source: Source = Source.NONE
        private set

    val coreCount: Int get() = cores.size

    fun read(): Float? {
        readProcStat()?.let { source = Source.PROC_STAT; return it }
        readFrequency()?.let { source = Source.FREQUENCY; return it }
        source = Source.NONE
        return null
    }

    private fun readProcStat(): Float? {
        if (!procStatOk) return null
        val line = try {
            File("/proc/stat").bufferedReader().use { it.readLine() }
        } catch (e: Exception) {
            procStatOk = false; return null
        } ?: run { procStatOk = false; return null }
        val parts = line.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
        if (parts.size < 4) {
            procStatOk = false; return null
        }
        val idle = parts[3] + (parts.getOrNull(4) ?: 0L) // idle + iowait
        val total = parts.sum()
        val dTotal = total - prevTotal
        val dIdle = idle - prevIdle
        val first = prevTotal < 0
        prevTotal = total; prevIdle = idle
        if (first || dTotal <= 0) return null
        return (1f - dIdle.toFloat() / dTotal).coerceIn(0f, 1f)
    }

    private fun readFrequency(): Float? {
        if (cores.isEmpty()) return null
        var weighted = 0.0
        var weightSum = 0.0
        var anyRead = false
        for (c in cores) {
            val w = c.maxKhz.toDouble()
            weightSum += w
            // 오프라인 코어는 파일 읽기가 실패 → 부하 0
            val cur = readLong(File(c.dir, "cpufreq/scaling_cur_freq")) ?: continue
            anyRead = true
            val load = ((cur - c.minKhz).toDouble() / (c.maxKhz - c.minKhz)).coerceIn(0.0, 1.0)
            weighted += load * w
        }
        if (!anyRead || weightSum <= 0) return null
        return (weighted / weightSum).toFloat()
    }

    companion object {
        fun readLong(f: File): Long? = try {
            f.readText().trim().toLongOrNull()
        } catch (e: Exception) {
            null
        }
    }
}
