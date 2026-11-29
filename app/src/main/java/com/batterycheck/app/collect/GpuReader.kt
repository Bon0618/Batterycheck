package com.batterycheck.app.collect

import java.io.File

/**
 * GPU 사용률(0..1) 측정. 칩셋마다 노출 경로가 달라 여러 후보를 시도한다.
 * 기기/보안 정책(SELinux)에 따라 모두 막혀 있을 수 있으며, 그 경우 null.
 */
class GpuReader {

    private class Candidate(val label: String, val read: () -> Float?)

    private val candidates = listOf(
        // Qualcomm Adreno: "37 %"
        Candidate("Adreno 사용률") { percent("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage") },
        // Qualcomm Adreno: "busy total"
        Candidate("Adreno 사용률") {
            text("/sys/class/kgsl/kgsl-3d0/gpubusy")?.let { s ->
                val n = s.trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
                if (n.size >= 2 && n[1] > 0) (n[0].toFloat() / n[1]).coerceIn(0f, 1f) else null
            }
        },
        // Samsung Exynos (Mali): "37" 또는 "37 %"
        Candidate("Mali 사용률") { percent("/sys/kernel/gpu/gpu_busy") },
        // MediaTek: "loading idle block" 첫 숫자가 사용률
        Candidate("MediaTek 사용률") { percent("/sys/kernel/ged/hal/gpu_utilization") },
        // Google Tensor (Mali)
        Candidate("Mali 사용률") { percent("/sys/devices/platform/1c500000.mali/utilization") },
        // 클럭 기반 대체 지표
        Candidate("GPU 클럭 기반 추정") {
            freqRatio(
                "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
                "/sys/class/kgsl/kgsl-3d0/devfreq/min_freq",
                "/sys/class/kgsl/kgsl-3d0/devfreq/max_freq",
            )
        },
        Candidate("GPU 클럭 기반 추정") {
            freqRatio("/sys/kernel/gpu/gpu_clock", "/sys/kernel/gpu/gpu_min_clock", "/sys/kernel/gpu/gpu_max_clock")
        },
    )

    private var chosen: Candidate? = null
    private var probed = false

    val sourceLabel: String get() = chosen?.label ?: "지원 안 됨"

    fun read(): Float? {
        if (!probed) {
            probed = true
            chosen = candidates.firstOrNull { it.read() != null }
        }
        return chosen?.read()?.coerceIn(0f, 1f)
    }

    private fun text(path: String): String? = try {
        File(path).readText()
    } catch (e: Exception) {
        null
    }

    private fun percent(path: String): Float? {
        val s = text(path) ?: return null
        val n = Regex("\\d+").find(s)?.value?.toFloatOrNull() ?: return null
        return (n / 100f).takeIf { it in 0f..1f }
    }

    private fun freqRatio(cur: String, min: String, max: String): Float? {
        val c = CpuReader.readLong(File(cur)) ?: return null
        val hi = CpuReader.readLong(File(max)) ?: return null
        val lo = CpuReader.readLong(File(min)) ?: 0L
        if (hi <= lo) return null
        return ((c - lo).toFloat() / (hi - lo)).coerceIn(0f, 1f)
    }
}
