package com.batterycheck.app.analysis

import com.batterycheck.app.model.Component
import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.SCREEN_OFF_PKG
import kotlin.math.roundToInt

/** 측정 결과를 사람이 읽을 수 있는 원인 설명으로 바꾼다. */
object Insights {

    private const val MIN_COMPARE_MS = 5 * 60_000L

    fun forApp(
        u: AppUsage,
        byBrightness: List<Pair<BrightnessBucket, ConditionStat>>,
        capacityMah: Float?,
    ): List<String> {
        val out = mutableListOf<String>()
        val total = u.totalMah
        if (total <= 0f) return out
        fun pct(c: Component) = (u.breakdown[c] / total * 100f).roundToInt()

        if (u.pkg == SCREEN_OFF_PKG) {
            out += "화면이 꺼진 동안의 소모입니다. 백그라운드 앱 동작, 동기화, 통신 대기 등이 포함됩니다."
            val perHour = u.totalMah / (u.durationMs / 3_600_000f)
            if (capacityMah != null && capacityMah > 0f) {
                val pctPerHour = perHour / capacityMah * 100f
                if (pctPerHour > 1.5f) {
                    out += "대기 중 시간당 약 %.1f%% 소모 — 정상(보통 0.5~1%%/h)보다 높습니다. 백그라운드 동작이 많은 앱을 확인해 보세요."
                        .format(pctPerHour)
                }
            }
            return out
        }

        when (u.breakdown.largest()) {
            Component.DISPLAY -> {
                val b = u.avgBrightness
                out += if (b != null && b >= 0.6f) {
                    "소모의 ${pct(Component.DISPLAY)}%가 화면입니다. 평균 밝기 ${(b * 100).roundToInt()}% — 밝기를 낮추거나 다크 모드를 쓰면 가장 효과가 큽니다."
                } else {
                    "소모의 ${pct(Component.DISPLAY)}%가 화면입니다. 화면을 켜 둔 시간 자체가 주된 원인입니다."
                }
            }
            Component.CPU -> {
                val c = u.avgCpu?.let { " (평균 CPU ${(it * 100).roundToInt()}%)" } ?: ""
                out += "소모의 ${pct(Component.CPU)}%가 CPU 연산입니다$c. 무거운 웹페이지·스크롤·백그라운드 처리 등이 원인일 수 있습니다."
            }
            Component.GPU -> out += "소모의 ${pct(Component.GPU)}%가 그래픽(GPU)입니다. 게임·영상·애니메이션이 많은 화면이 원인입니다."
            Component.NETWORK -> out += "소모의 ${pct(Component.NETWORK)}%가 네트워크 통신입니다. 스트리밍·대용량 다운로드가 있었는지 확인해 보세요."
            Component.OTHER -> out += "소모의 ${pct(Component.OTHER)}%가 특정 요소로 나누기 어려운 시스템 소모입니다 (카메라·GPS·스피커·모뎀 신호 세기 등)."
        }

        if (u.breakdown.largest() != Component.GPU && pct(Component.GPU) >= 20) {
            out += "GPU 사용 비중도 ${pct(Component.GPU)}%로 높은 편입니다."
        }
        if (u.breakdown.largest() != Component.NETWORK && pct(Component.NETWORK) >= 15) {
            out += "네트워크 통신 비중이 ${pct(Component.NETWORK)}%입니다."
        }

        val wifi = u.byNetwork[NetType.WIFI]
        val cell = u.byNetwork[NetType.CELLULAR]
        if (wifi != null && cell != null && wifi.durationMs >= MIN_COMPARE_MS && cell.durationMs >= MIN_COMPARE_MS &&
            wifi.mahPerHour > 0f
        ) {
            val ratio = cell.mahPerHour / wifi.mahPerHour
            out += if (ratio >= 1.1f) {
                "모바일 데이터 사용 시 시간당 소모가 Wi-Fi보다 %.1f배 많았습니다 (%.0f vs %.0f mAh/h)."
                    .format(ratio, cell.mahPerHour, wifi.mahPerHour)
            } else {
                "Wi-Fi와 모바일 데이터 사이의 소모 차이는 크지 않았습니다 (%.0f vs %.0f mAh/h)."
                    .format(wifi.mahPerHour, cell.mahPerHour)
            }
        }

        val bright = byBrightness.filter { it.second.durationMs >= MIN_COMPARE_MS }
        if (bright.size >= 2) {
            val lo = bright.first()
            val hi = bright.last()
            if (lo.second.mahPerHour > 0f && hi.second.mahPerHour > lo.second.mahPerHour * 1.1f) {
                // 라벨에 '%' 가 들어 있으므로 format 문자열에 넣지 않는다
                val ratio = "%.1f".format(hi.second.mahPerHour / lo.second.mahPerHour)
                out += "밝기 ${hi.first.label}일 때 시간당 소모가 ${lo.first.label}일 때보다 ${ratio}배 많았습니다."
            }
        }

        if (u.measuredRatio < 0.5f) {
            out += "이 기기는 배터리 전류 센서 값을 충분히 제공하지 않아, 소모량이 전력 모델 추정치에 의존합니다."
        }
        return out
    }
}
