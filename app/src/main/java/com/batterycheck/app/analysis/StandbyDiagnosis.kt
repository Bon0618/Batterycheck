package com.batterycheck.app.analysis

import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.Sample
import kotlin.math.roundToInt

/** 화면 꺼짐 진단에 쓰는 기기 설정. 기기가 알려 주지 않으면 null */
data class StandbySettings(
    /** 화면이 꺼져도 AOD 가 계속 켜져 있는지 ('탭해서 보기'면 false) */
    val aodAlwaysOn: Boolean? = null,
    val wifiScanAlways: Boolean? = null,
    val bleScanAlways: Boolean? = null,
    /** 배터리 최적화에서 제외된(제한 없이 동작하는) 앱 */
    val unrestricted: Set<String> = emptySet(),
    /** 런처 아이콘이 없는 시스템 구성 요소 — 제한하라고 권하지 않는다 */
    val systemComponents: Set<String> = emptySet(),
)

data class StandbySummary(
    val durationMs: Long,
    val mah: Float,
    /** 시간당 배터리 %. 용량을 모르면 null */
    val pctPerHour: Float?,
    /** 화면이 꺼진 동안 CPU 가 깨어 있던 비율 0..1. 기록이 부족하면 null */
    val awakeRatio: Float?,
    /** 화면이 꺼진 동안 기기 전체 통신량 */
    val bytes: Long,
)

data class StandbyResult(val summary: StandbySummary, val items: List<Advice>)

/**
 * 측정 기록만으로(추가 권한 없이) 화면 꺼짐 소모의 원인을 추정하고 줄이는 방법을 고른다.
 * 여기 나오는 원인은 "추정"이다. 어떤 앱이 폰을 깨웠는지는 [WakeAnalysis] 가 시스템 기록으로 확인한다.
 */
object StandbyDiagnosis {

    /** 화면 꺼짐 기록이 이보다 짧으면 판단하지 않는다 */
    const val MIN_DURATION_MS = 30 * 60_000L
    /** 이 이하면 대기 소모는 정상 범위로 본다 (%/h) */
    const val NORMAL_PCT_PER_HOUR = 0.8f
    /** CPU 가 이 비율 이상 깨어 있으면 백그라운드 작업이 많은 편 */
    const val AWAKE_HIGH = 0.10f
    /** 이 비율 미만이면 CPU 는 대부분 잠들어 있었던 것 */
    const val AWAKE_LOW = 0.05f

    private const val HOUR = 3_600_000f
    private const val MIN_COMPARE_MS = 3_600_000L
    private const val MIN_SUSPECT_BYTES = 5L shl 20
    private const val MIN_SUSPECT_FGS_MS = 10 * 60_000L

    /**
     * @param samples 분석 기간의 구간 (화면 켜짐·충전 구간이 섞여 있어도 된다)
     * @param suspects 같은 기간 백그라운드에서 통신하거나 서비스를 실행한 앱 (많은 순)
     * @return 화면 꺼짐 기록이 없으면 null
     */
    fun diagnose(
        samples: List<Sample>,
        capacityMah: Float?,
        settings: StandbySettings = StandbySettings(),
        suspects: List<BgSuspect> = emptyList(),
    ): StandbyResult? {
        val off = samples.filter { !it.screenOn && !it.charging }
        val durationMs = off.sumOf { it.durationMs }
        if (durationMs <= 0L) return null
        val mah = off.sumOf { it.totalMah.toDouble() }.toFloat()
        val cap = capacityMah?.takeIf { it > 0f }
        fun rate(l: List<Sample>, minMs: Long): Float? {
            val ms = l.sumOf { it.durationMs }
            if (cap == null || ms < minMs) return null
            return l.sumOf { it.totalMah.toDouble() }.toFloat() / (ms / HOUR) / cap * 100f
        }
        val pctPerHour = rate(off, 1L)

        val known = off.filter { it.awakeMs >= 0L }
        val knownMs = known.sumOf { it.durationMs }
        val awakeRatio = if (knownMs >= MIN_DURATION_MS) {
            (known.sumOf { it.awakeMs }.toFloat() / knownMs).coerceIn(0f, 1f)
        } else null

        val summary = StandbySummary(durationMs, mah, pctPerHour, awakeRatio, off.sumOf { it.rxBytes + it.txBytes })

        if (durationMs < MIN_DURATION_MS) {
            return StandbyResult(summary, listOf(info(
                "standby_short", "아직 판단하기 어려워요",
                "이 기간의 화면 꺼짐 기록이 ${durationMs / 60_000}분뿐입니다.",
                "화면 꺼짐 기록이 30분 이상 쌓인 기간을 선택해 주세요.",
            )))
        }

        val high = pctPerHour != null && pctPerHour > NORMAL_PCT_PER_HOUR
        val items = mutableListOf<Advice>()

        // ---------- CPU 가 깨어 있던 비율 ----------
        if (awakeRatio != null && awakeRatio >= AWAKE_HIGH) {
            items += save(
                "standby_awake", "무언가 폰을 잠들지 못하게 하고 있어요",
                "화면이 꺼진 시간의 ${percent(awakeRatio)} 동안 CPU가 깨어 있었습니다 " +
                    "(10% 이상이면 백그라운드 작업이 많은 편).",
                "아래에 나오는 백그라운드 앱을 제한해 보세요. 어떤 앱이 깨웠는지는 '상세 분석'에서 확인할 수 있습니다.",
                AdviceAction.BatteryUsage,
            )
        } else if (awakeRatio != null && awakeRatio < AWAKE_LOW && pctPerHour != null && pctPerHour > 1.0f) {
            items += save(
                "standby_hardware", "앱보다 통신·화면 장치 쪽일 가능성이 커요",
                "CPU는 화면이 꺼진 시간의 ${percent(awakeRatio)}만 깨어 있었는데도 시간당 ${"%.1f".format(pctPerHour)}%씩 닳았습니다. " +
                    "모뎀(약한 신호·5G), 항상 켜진 화면, 블루투스처럼 CPU 없이 전기를 쓰는 장치가 원인일 수 있습니다.",
                "자는 동안 한 번 비행기 모드로 두고 비교해 보세요. 크게 줄면 통신(모바일·Wi-Fi)이 원인입니다.",
                AdviceAction.NetworkSettings,
            )
        }

        // ---------- 모바일 데이터 대 Wi-Fi ----------
        val cell = off.filter { it.netType == NetType.CELLULAR }
        val wifi = off.filter { it.netType == NetType.WIFI }
        val cellRate = rate(cell, MIN_COMPARE_MS)
        val wifiRate = rate(wifi, MIN_COMPARE_MS)
        val networkHow = "자는 동안이나 실내에서는 Wi-Fi에 연결하세요. 신호가 약한 곳에서는 " +
            "'설정 > 연결 > 모바일 네트워크'에서 네트워크 방식을 LTE 우선으로 바꾸면 줄어들 수 있습니다."
        if (cellRate != null && wifiRate != null && cellRate > wifiRate * 1.3f && cellRate > NORMAL_PCT_PER_HOUR) {
            items += save(
                "standby_mobile", "모바일 데이터일 때 더 빨리 닳아요",
                "화면 꺼짐 상태에서 모바일 데이터는 시간당 ${"%.1f".format(cellRate)}%, " +
                    "Wi-Fi는 ${"%.1f".format(wifiRate)}%였습니다.",
                networkHow, AdviceAction.NetworkSettings,
            )
        } else if (high && wifiRate == null && cell.sumOf { it.durationMs } >= durationMs * 0.7f) {
            items += save(
                "standby_mobile", "대부분 모바일 데이터로 대기했어요",
                "화면이 꺼진 시간 대부분이 모바일 데이터 연결이었습니다. Wi-Fi 기록이 적어 직접 비교는 못 했습니다.",
                networkHow, AdviceAction.NetworkSettings,
            )
        }

        // ---------- 백그라운드 앱 ----------
        suspects.asSequence()
            .filter { !it.key.startsWith("#") }
            .filter { it.bgBytes >= MIN_SUSPECT_BYTES || it.fgsMs >= MIN_SUSPECT_FGS_MS }
            .take(3)
            .forEach { items += suspectAdvice(it, settings) }

        // ---------- 기기 설정 ----------
        if (settings.aodAlwaysOn == true) {
            items += save(
                "standby_aod", "항상 켜진 화면(AOD)이 켜져 있어요",
                "화면을 꺼도 시계·알림을 계속 표시하느라 전기를 씁니다.",
                "'설정 > 잠금화면 > Always On Display'를 끄거나 '탭해서 보기'로 바꾸세요.",
                AdviceAction.DisplaySettings,
            )
        }
        val scans = listOfNotNull(
            "Wi-Fi".takeIf { settings.wifiScanAlways == true },
            "블루투스".takeIf { settings.bleScanAlways == true },
        )
        if (scans.isNotEmpty()) {
            val what = scans.joinToString("·")
            items += save(
                "standby_scan", "$what 주변 검색이 켜져 있어요",
                "${what}를 꺼도 위치 정확도를 위해 주변을 계속 검색할 수 있는 설정입니다.",
                "'설정 > 위치 > 위치 서비스'에서 ${scans.joinToString("·") { "'$it 검색'" }}을 끄세요. " +
                    "실내 위치 정확도는 조금 떨어질 수 있습니다.",
                AdviceAction.LocationSettings,
            )
        }

        // ---------- 공통 ----------
        if (high) {
            items += save(
                "standby_night", "잠자는 시간에는 자동으로 줄이기",
                "오래 쓰지 않는 시간에는 절전 모드만 켜도 백그라운드 작업이 줄어듭니다.",
                "'설정 > 배터리'에서 절전 모드를 켜거나, '모드 및 루틴'에서 취침 시간에 절전 모드가 자동으로 켜지게 하세요.",
                AdviceAction.BatterySettings,
            )
        }

        val verdict = when {
            pctPerHour == null -> null
            high -> null
            else -> info(
                "standby_normal", "대기 소모는 정상 범위예요",
                "화면이 꺼져 있을 때 시간당 ${"%.1f".format(pctPerHour)}%로, 보통 수준(0.3~0.8%)입니다.",
                if (items.isEmpty()) "지금은 따로 바꿀 것이 없습니다." else "더 줄이고 싶다면 아래 방법을 참고하세요.",
            )
        }
        return StandbyResult(summary, listOfNotNull(verdict) + items)
    }

    private fun suspectAdvice(b: BgSuspect, settings: StandbySettings): Advice {
        val facts = mutableListOf<String>()
        if (b.bgBytes > 0) facts += "백그라운드 데이터 ${bytes(b.bgBytes)}" +
            if (b.mobileBytes > 0) " (모바일 ${bytes(b.mobileBytes)})" else ""
        if (b.fgsMs > 0) facts += "백그라운드 서비스 ${duration(b.fgsMs)} 실행"
        var evidence = "이 기간에 " + facts.joinToString(", ") + "."
        if (b.key in settings.unrestricted) {
            evidence += " 배터리 최적화에서 제외되어 있어 잠자는 중에도 제한 없이 동작할 수 있습니다."
        }
        val how = when {
            b.key in settings.systemComponents ->
                "시스템 구성 요소라 제한하지 마세요. 이 기능을 쓰는 앱의 동기화·백업을 줄이면 함께 줄어듭니다."
            b.fgsMs >= MIN_SUSPECT_FGS_MS ->
                "음악·내비·위치 공유·녹음처럼 계속 실행되는 기능이 있는지 확인하고, 안 쓸 때는 앱이나 알림에서 종료하세요. " +
                    "잘 안 쓰는 앱이면 '앱 정보 > 배터리'에서 '제한'(삼성: '절전')으로 바꾸세요."
            else ->
                "앱 안의 자동 동기화·백업·업로드를 끄거나 Wi-Fi에서만 하게 바꾸세요. " +
                    "'앱 정보 > 모바일 데이터'에서 백그라운드 데이터 사용을 막을 수도 있습니다."
        }
        return Advice(
            "standby_app_${b.key}", AdviceKind.SAVE, "%APP%: 화면 밖에서 활동이 많아요", evidence, how,
            savingMahPerDay = null, action = AdviceAction.AppDetails(b.key), pkg = b.key,
        )
    }

    private fun save(id: String, title: String, evidence: String, howTo: String, action: AdviceAction?) =
        Advice(id, AdviceKind.SAVE, title, evidence, howTo, null, action)

    private fun info(id: String, title: String, evidence: String, howTo: String) =
        Advice(id, AdviceKind.INFO, title, evidence, howTo, null, null)

    private fun percent(v: Float) = if (v > 0f && v < 0.01f) "1% 미만" else "${(v * 100).roundToInt()}%"

    private fun bytes(b: Long): String = when {
        b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toFloat())
        b >= 1L shl 20 -> "%.1f MB".format(b / (1L shl 20).toFloat())
        else -> "%.0f KB".format(b / 1024f)
    }

    private fun duration(ms: Long): String {
        val m = ms / 60_000
        return if (m >= 60) "${m / 60}시간 ${m % 60}분" else "${m}분"
    }
}
