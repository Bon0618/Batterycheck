package com.batterycheck.app.analysis

import com.batterycheck.app.model.Component
import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.PowerProfile
import com.batterycheck.app.model.SCREEN_OFF_PKG
import com.batterycheck.app.model.Sample
import com.batterycheck.app.model.UNKNOWN_PKG
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 추천을 따르기 위해 열어 줄 시스템 화면 */
sealed class AdviceAction(val label: String) {
    object DisplaySettings : AdviceAction("화면 설정 열기")
    object WifiSettings : AdviceAction("Wi-Fi 설정 열기")
    object BatteryUsage : AdviceAction("배터리 사용량 보기")
    object BatterySettings : AdviceAction("배터리 설정 열기")
    object NetworkSettings : AdviceAction("연결 설정 열기")
    object LocationSettings : AdviceAction("위치 설정 열기")
    class AppDetails(val pkg: String) : AdviceAction("앱 정보 열기")
}

enum class AdviceKind { SAVE, HEALTH, INFO }

data class Advice(
    val id: String,
    val kind: AdviceKind,
    val title: String,
    /** 측정 데이터에서 찾은 근거 */
    val evidence: String,
    /** 무엇을 하면 되는지 */
    val howTo: String,
    /** 하루 예상 절약량(mAh). 수치로 말하기 어려우면 null */
    val savingMahPerDay: Float?,
    val action: AdviceAction?,
    val pkg: String? = null,
    /** 원인 후보 앱 (화면 꺼짐 추천에서 사용) */
    val suspects: List<BgSuspect> = emptyList(),
)

data class AdviceReport(
    val days: Float,
    val dailyMah: Float,
    val dailyScreenOnMs: Long,
    val items: List<Advice>,
    /** 겹치는 효과를 고려해 하루 사용량의 50% 이하로 제한한 합계 */
    val totalSavingMahPerDay: Float,
    /** 분석에 필요한 데이터가 부족하면 이유 */
    val notEnoughData: String? = null,
)

/** 기기 설정 상태 (UI 계층에서 읽어 넘긴다) */
data class DeviceContext(
    /** 시스템 다크 모드 사용 중인지, 모르면 null */
    val darkMode: Boolean? = null,
    /** 항상 켜진 화면(AOD) 사용 중인지, 기기가 알려 주지 않으면 null */
    val aodOn: Boolean? = null,
    /** 분석 기간 동안 백그라운드 통신·서비스가 많았던 앱 (시스템 기록) */
    val backgroundSuspects: List<BgSuspect> = emptyList(),
    /** 현재 화면 주사율(Hz), 모르면 null */
    val refreshRateHz: Float? = null,
)

/**
 * 측정 기록을 분석해 배터리 소모를 줄이는 방법을 추천한다.
 * 절약량은 측정된 구성 요소별 소모(mAh)에 보수적인 절감 비율을 곱한 추정치다.
 */
object Advisor {

    private const val HOUR = 3_600_000f
    private const val DAY = 86_400_000f
    /** 분석에 필요한 최소 방전 기록 */
    private const val MIN_DISCHARGE_MS = 3 * 3_600_000L

    fun analyze(
        samples: List<Sample>,
        capacityMah: Float?,
        device: DeviceContext = DeviceContext(),
        /** 화면 켜짐 횟수를 셀 수 있는 원본(10초 단위) 기록. 15분 요약 기록으로는 셀 수 없다 */
        recentRaw: List<Sample> = emptyList(),
        profile: PowerProfile = PowerProfile(),
    ): AdviceReport {
        val recordedMs = samples.sumOf { it.durationMs }
        val dis = samples.filter { !it.charging }
        val dischargeMs = dis.sumOf { it.durationMs }
        val days = max(recordedMs / DAY, 1f / 24f)
        val totalMah = dis.sumOf { it.totalMah.toDouble() }.toFloat()
        val dailyMah = totalMah / days
        val on = dis.filter { it.screenOn }
        val dailyOnMs = (on.sumOf { it.durationMs } / days).toLong()

        if (dischargeMs < MIN_DISCHARGE_MS) {
            return AdviceReport(days, dailyMah, dailyOnMs, emptyList(), 0f,
                notEnoughData = "방전 중 기록이 ${dischargeMs / 60_000}분뿐입니다. 3시간 이상 쌓이면 분석할 수 있습니다.")
        }

        fun perDay(mah: Float) = mah / days
        fun pct(mah: Float) = capacityMah?.takeIf { it > 0f }?.let { " (배터리 %.1f%%)".format(mah / it * 100f) } ?: ""
        val minSaving = max(8f, (capacityMah ?: 4000f) * 0.004f) // 하루 0.4% 미만은 추천하지 않음

        val out = mutableListOf<Advice>()

        // ---------- 1. 화면 밝기 ----------
        val onKnown = on.filter { it.brightness >= 0f }
        val onMs = onKnown.sumOf { it.durationMs }
        if (onMs > 0) {
            val avgB = onKnown.sumOf { it.brightness.toDouble() * it.durationMs }.toFloat() / onMs
            val autoRatio = onKnown.filter { it.autoBrightness }.sumOf { it.durationMs }.toFloat() / onMs
            // 밝기를 20%p 낮췄을 때(최저 30%) 화면 전력이 줄어드는 비율만큼 절약
            var saving = 0f
            for (s in onKnown) {
                if (s.brightness < 0.5f) continue
                val target = max(0.3f, s.brightness - 0.2f)
                val cur = profile.displayBaseMw + s.brightness * profile.displayMaxExtraMw
                saving += s.displayMah * (s.brightness - target) * profile.displayMaxExtraMw / cur
            }
            val daily = perDay(saving)
            if (avgB >= 0.55f && daily >= minSaving) {
                val display = perDay(on.sumOf { it.displayMah.toDouble() }.toFloat())
                out += if (autoRatio < 0.5f) Advice(
                    "brightness_auto", AdviceKind.SAVE, "자동 밝기 켜기",
                    "평균 화면 밝기 ${pct100(avgB)}로 높은 편이고, 자동 밝기를 거의 쓰지 않습니다. 화면이 하루 ${fmtMah(display)}를 씁니다.",
                    "설정 > 디스플레이에서 '밝기 자동 조절'을 켜세요. 실내에서는 밝기가 자동으로 낮아집니다.",
                    daily, AdviceAction.DisplaySettings,
                ) else Advice(
                    "brightness_lower", AdviceKind.SAVE, "화면 밝기 조금 낮추기",
                    "자동 밝기를 쓰고 있지만 평균 밝기가 ${pct100(avgB)}입니다. 화면이 하루 ${fmtMah(display)}를 씁니다.",
                    "자동 밝기 상태에서 밝기 막대를 한 번 왼쪽으로 옮겨 두면, 기기가 그 취향을 학습해 전체적으로 낮게 유지합니다.",
                    daily, AdviceAction.DisplaySettings,
                )
            }
        }

        val displayDaily = perDay(on.sumOf { it.displayMah.toDouble() }.toFloat())

        // ---------- 2. 다크 모드 ----------
        if (device.darkMode == false) {
            val daily = displayDaily * 0.2f
            if (daily >= minSaving) out += Advice(
                "dark_mode", AdviceKind.SAVE, "다크 모드 사용",
                "화면이 하루 ${fmtMah(displayDaily)}${pct(displayDaily)}를 쓰는데 다크 모드가 꺼져 있습니다.",
                "설정 > 디스플레이 > 다크 모드를 켜세요. OLED 화면은 검은 부분이 전기를 거의 쓰지 않습니다. " +
                    "(절약량은 OLED 기준 추정, 앱 화면 색에 따라 다름)",
                daily, AdviceAction.DisplaySettings,
            )
        }

        // ---------- 3. 화면 주사율 ----------
        val hz = device.refreshRateHz
        if (hz != null && hz > 61f) {
            val daily = displayDaily * 0.1f
            if (daily >= minSaving) out += Advice(
                "refresh_rate", AdviceKind.SAVE, "화면 주사율 표준(60Hz)으로",
                "화면이 ${hz.roundToInt()}Hz로 동작 중입니다. 높은 주사율은 화면을 부드럽게 하지만 전력을 더 씁니다.",
                "설정 > 디스플레이 > 화면 모션 부드러움(주사율)을 '표준' 또는 60Hz로 바꾸세요. 스크롤이 조금 덜 부드러워집니다.",
                daily, AdviceAction.DisplaySettings,
            )
        }

        // ---------- 4. 소모가 큰 앱 ----------
        val apps = on.filter { it.pkg != SCREEN_OFF_PKG && it.pkg != UNKNOWN_PKG }
            .groupBy { it.pkg }
            .map { (pkg, l) -> Analyzer.usageOf(pkg, l) }
            .filter { it.durationMs >= 15 * 60_000L }
        if (apps.size >= 2) {
            val rates = apps.map { it.totalMah / (it.durationMs / HOUR) }.sorted()
            val median = rates[rates.size / 2]
            apps.sortedByDescending { it.totalMah }
                .filter { a ->
                    val rate = a.totalMah / (a.durationMs / HOUR)
                    rate >= median * 1.4f && a.totalMah >= totalMah * 0.05f
                }
                .take(3)
                .forEach { a -> appAdvice(a, median, days, ::pct, minSaving)?.let { out += it } }
        }

        // ---------- 5. 모바일 데이터 vs Wi-Fi ----------
        val cellOn = on.filter { it.netType == NetType.CELLULAR }
        val wifiOn = on.filter { it.netType == NetType.WIFI }
        val cellNet = cellOn.sumOf { it.networkMah.toDouble() }.toFloat()
        val cellMs = cellOn.sumOf { it.durationMs }
        val wifiMs = wifiOn.sumOf { it.durationMs }
        if (cellMs >= 20 * 60_000L) {
            val cellRate = cellNet / (cellMs / HOUR)
            val wifiRate = if (wifiMs >= 30 * 60_000L) wifiOn.sumOf { it.networkMah.toDouble() }.toFloat() / (wifiMs / HOUR) else null
            // 실측 비교가 가능하면 그 차이, 아니면 모델상 Wi-Fi 가 모바일 데이터의 약 절반
            val reduce = if (wifiRate != null && cellRate > 0f) (1f - wifiRate / cellRate).coerceIn(0f, 0.8f) else 0.5f
            val daily = perDay(cellNet) * reduce
            if (daily >= minSaving) out += Advice(
                "use_wifi", AdviceKind.SAVE, "모바일 데이터 대신 Wi-Fi 사용",
                "화면을 켠 채 모바일 데이터로 하루 ${fmtDur((cellMs / days).toLong())} 사용하고, 그때 통신에 ${fmtMah(perDay(cellNet))}를 씁니다." +
                    (wifiRate?.let { " 통신 전력이 Wi-Fi일 때보다 %.1f배입니다.".format(cellRate / it.coerceAtLeast(0.01f)) } ?: ""),
                "집·회사처럼 오래 머무는 곳에서는 Wi-Fi에 연결하세요. 동영상은 Wi-Fi에서 미리 저장(오프라인 저장)해 두면 좋습니다.",
                daily, AdviceAction.WifiSettings,
            )
        }

        // ---------- 6. 대기(화면 꺼짐) 소모 ----------
        val off = dis.filter { !it.screenOn }
        val offMs = off.sumOf { it.durationMs }
        val cap = capacityMah
        if (cap != null && cap > 0f && offMs >= 2 * 3_600_000L) {
            val offMah = off.sumOf { it.totalMah.toDouble() }.toFloat()
            val pctPerHour = offMah / (offMs / HOUR) / cap * 100f
            val target = 0.7f
            if (pctPerHour > 1.0f) {
                val daily = (pctPerHour - target) / 100f * cap * (offMs / HOUR) / days
                fun rate(l: List<Sample>, minMs: Long): Float? {
                    val ms = l.sumOf { it.durationMs }
                    return if (ms >= minMs) l.sumOf { it.totalMah.toDouble() }.toFloat() / (ms / HOUR) / cap * 100f else null
                }
                val cellSb = rate(off.filter { it.netType == NetType.CELLULAR }, 2 * 3_600_000L)
                val wifiSb = rate(off.filter { it.netType == NetType.WIFI }, 2 * 3_600_000L)

                // 1시간 넘게 연속으로 꺼 둔 구간 = 기기가 깊은 절전(도즈)에 들어가 있어야 하는 시간
                val longIdle = longIdleSamples(off, minRunMs = 3_600_000L)
                val longRate = rate(longIdle, 2 * 3_600_000L)

                val ev = StringBuilder("화면이 꺼져 있을 때 시간당 %.1f%%씩 닳습니다 (보통 0.3~0.8%%).".format(pctPerHour))
                val causes = mutableListOf<String>()
                when {
                    longRate != null && longRate >= 1.0f -> {
                        ev.append(" 1시간 넘게 꺼 둔 동안에도 시간당 %.1f%%로, 기기가 깊은 절전에 들어가지 못하고 있습니다.".format(longRate))
                        causes += "무언가가 폰을 계속 깨우고 있습니다(앱의 동기화·위치 추적·메신저 연결, 또는 AOD·블루투스 같은 장치)."
                    }
                    longRate != null && longRate < 0.8f -> {
                        ev.append(" 오래 꺼 두면 시간당 %.1f%%로 정상이라, 화면을 끈 직후의 짧은 시간에 소모가 몰립니다.".format(longRate))
                        causes += "화면을 끌 때마다 앱들이 동기화하거나, 화면을 자주 켰다 끄는 습관이 원인일 가능성이 큽니다."
                    }
                }
                if (cellSb != null && wifiSb != null && cellSb > wifiSb * 1.3f) {
                    ev.append(" 모바일 데이터 대기 중 %.1f%%, Wi-Fi 대기 중 %.1f%%로 모바일 데이터일 때 더 빨리 닳습니다.".format(cellSb, wifiSb))
                    causes += "모바일 데이터 대기 전력이 큽니다(신호가 약한 곳이면 더 심함)."
                } else if (wifiSb != null && wifiSb >= 1.0f) {
                    ev.append(" Wi-Fi 대기 중에도 %.1f%%로 높아, 통신 신호만의 문제는 아닙니다.".format(wifiSb))
                }
                if (device.aodOn == true) causes += "항상 켜진 화면(AOD)이 켜져 있습니다. AOD만으로 시간당 0.5~1% 정도를 더 씁니다."
                val suspects = device.backgroundSuspects.take(5)
                if (suspects.isNotEmpty()) causes += "아래 앱들이 이 기간 백그라운드에서 통신하거나 서비스를 실행했습니다."
                if (causes.isNotEmpty()) ev.append("\n\n추정 원인:\n").append(causes.joinToString("\n") { "• $it" })

                val steps = mutableListOf<String>()
                if (suspects.isNotEmpty()) steps += "아래 앱 중 잘 안 쓰는 앱은 '앱 정보 > 배터리'에서 '제한'(삼성: '절전')으로 바꾸고, " +
                    "필요한 앱은 앱 안의 자동 동기화·백업·위치 공유를 끄세요."
                else steps += "배터리 사용량 화면에서 '백그라운드' 사용 시간이 긴 앱을 찾아 '제한'으로 바꾸세요."
                if (device.aodOn == true) steps += "AOD를 끄거나 '탭해서 보기'로 바꾸세요."
                steps += "블루투스·위치·주변 기기 검색 중 안 쓰는 것을 끄세요."
                steps += "원인 가리기: 화면을 끄고 1시간 동안 비행기 모드로 둔 뒤 이 앱에서 그 구간을 보세요. " +
                    "시간당 0.5% 이하로 떨어지면 통신하는 앱이 원인이고, 그대로면 AOD·센서 같은 시스템 쪽입니다."
                steps += "리포트에서 '화면 꺼짐'을 누르면 원인 분석과 앱별 방법을 더 자세히 볼 수 있습니다."
                out += Advice(
                    "standby", AdviceKind.SAVE, "화면 꺼진 동안의 소모 줄이기",
                    ev.toString(),
                    steps.mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n"),
                    daily, AdviceAction.BatteryUsage, suspects = suspects,
                )
            }
        }

        // ---------- 7. 화면을 자주 켜는 습관 ----------
        if (recentRaw.isNotEmpty()) {
            val raw = recentRaw.sortedBy { it.start }
            val rawDays = max(raw.sumOf { it.durationMs } / DAY, 1f / 24f)
            var sessions = 0
            var short = 0
            var shortMah = 0f
            var curStart = -1L
            var curEnd = -1L
            var curMah = 0f
            fun close() {
                if (curStart < 0) return
                sessions++
                if (curEnd - curStart < 60_000L) { short++; shortMah += curMah }
                curStart = -1
            }
            for (s in raw) {
                if (s.screenOn && !s.charging) {
                    if (curStart < 0 || s.start - curEnd > 30_000L) { close(); curStart = s.start; curMah = 0f }
                    curEnd = s.end; curMah += s.totalMah
                } else close()
            }
            close()
            val shortPerDay = short / rawDays
            if (rawDays >= 0.5f && shortPerDay >= 40f) {
                val daily = shortMah / rawDays * 0.5f
                out += Advice(
                    "wakeups", AdviceKind.SAVE, "알림 줄이기 (화면을 자주 켬)",
                    "하루 평균 ${(sessions / rawDays).roundToInt()}번 화면을 켜고, 그중 ${shortPerDay.roundToInt()}번은 1분도 안 돼 꺼집니다.",
                    "알림 때문에 화면이 켜지는 경우가 많습니다. 중요하지 않은 앱의 알림을 끄거나, 잠금 화면 알림 깨우기를 끄세요.",
                    daily.takeIf { it >= minSaving }, null,
                )
            }
        }

        // ---------- 8. 고온 ----------
        val hot = dis.filter { it.temperatureC >= 40f }
        val hotMs = hot.sumOf { it.durationMs }
        if (hotMs / days >= 15 * 60_000L) {
            val top = hot.filter { it.screenOn }.groupBy { it.pkg }
                .maxByOrNull { (_, l) -> l.sumOf { it.durationMs } }?.key
            out += Advice(
                "heat", AdviceKind.HEALTH, "배터리 온도가 자주 높음",
                "하루 평균 ${fmtDur((hotMs / days).toLong())} 동안 배터리가 40°C 이상이었습니다" +
                    (top?.let { " (주로 사용한 앱: %APP%)" } ?: "") + ".",
                "뜨거울수록 배터리가 빨리 닳고 수명도 줄어듭니다. 게임·영상 중에는 충전하지 말고, 두꺼운 케이스를 빼고, 직사광선을 피하세요.",
                null, top?.let { AdviceAction.AppDetails(it) }, pkg = top,
            )
        }

        // ---------- 9. 충전 습관 ----------
        val fullCharging = samples.filter { it.charging && it.levelEnd >= 99f }.sumOf { it.durationMs }
        if (fullCharging / days >= 2 * 3_600_000L) {
            out += Advice(
                "charge_limit", AdviceKind.HEALTH, "100% 상태로 오래 충전 중",
                "하루 평균 ${fmtDur((fullCharging / days).toLong())} 동안 100%인 채로 충전기에 꽂혀 있습니다.",
                "배터리 설정에서 '배터리 보호'(85% 또는 80%까지만 충전)나 '최적화된 충전'을 켜면 배터리 수명이 길어집니다.",
                null, AdviceAction.BatterySettings,
            )
        }

        // ---------- 10. 하루에 1회분 이상 사용 ----------
        if (cap != null && dailyMah >= cap * 0.95f) {
            out += Advice(
                "battery_saver", AdviceKind.INFO, "하루에 배터리 한 번 이상을 씀",
                "하루 평균 ${fmtMah(dailyMah)}${pct(dailyMah)}를 써서 하루를 버티기 어렵습니다.",
                "배터리가 30% 아래로 내려가면 절전 모드가 자동으로 켜지도록 설정해 두세요.",
                null, AdviceAction.BatterySettings,
            )
        }

        val sorted = out.sortedWith(
            compareBy<Advice> { it.kind.ordinal }.thenByDescending { it.savingMahPerDay ?: 0f }
        )
        val total = min(sorted.sumOf { (it.savingMahPerDay ?: 0f).toDouble() }.toFloat(), dailyMah * 0.5f)
        return AdviceReport(days, dailyMah, dailyOnMs, sorted, total)
    }

    /** 연속으로 [minRunMs] 이상 화면이 꺼져 있던 구간에 속한 샘플만 */
    fun longIdleSamples(off: List<Sample>, minRunMs: Long): List<Sample> {
        val out = mutableListOf<Sample>()
        var run = mutableListOf<Sample>()
        fun flush() {
            if (run.isNotEmpty() && run.last().end - run.first().start >= minRunMs) out += run
            run = mutableListOf()
        }
        for (x in off.sortedBy { it.start }) {
            val last = run.lastOrNull()
            if (last != null && x.start - last.end > 60_000L) flush()
            run += x
        }
        flush()
        return out
    }

    /** 한 앱에 대한 추천: 그 앱에서 가장 큰 소모 요소에 맞춘 방법 */
    private fun appAdvice(
        a: AppUsage, medianRate: Float, days: Float, pct: (Float) -> String, minSaving: Float,
    ): Advice? {
        val rate = a.totalMah / (a.durationMs / HOUR)
        val b = a.breakdown
        val share = { c: Component -> b[c] / a.totalMah }
        // %APP% 는 UI 에서 앱 이름으로 바꾼다 (format 문자열에 넣으면 %A 로 해석되므로 템플릿으로 조립)
        val times = "%.1f".format(rate / medianRate.coerceAtLeast(1f))
        val common = "%APP% 사용 시 시간당 ${fmtMah(rate)}로, 다른 앱 평균의 ${times}배를 씁니다 " +
            "(하루 ${fmtMah(a.totalMah / days)}${pct(a.totalMah / days).replace(" (", " · ").removeSuffix(")")})."
        val (title, how, saving) = when {
            share(Component.GPU) >= 0.25f -> Triple(
                "%APP%: 그래픽 설정 낮추기",
                "GPU 사용(평균 ${pct100(a.avgGpu ?: 0f)})이 많습니다. 앱 설정에서 그래픽 품질·프레임(FPS)을 낮추거나 '절전 모드'를 켜세요. " +
                    "게임이라면 30fps 제한만으로도 소모가 크게 줄어듭니다.",
                0.3f * (b.gpu + b.cpu),
            )
            share(Component.NETWORK) >= 0.2f -> Triple(
                "%APP%: 통신량 줄이기",
                "통신 비중이 ${pct100(share(Component.NETWORK))}입니다. 동영상 화질을 낮추거나, Wi-Fi에서 미리 받아 두고 보세요.",
                0.3f * b.network,
            )
            share(Component.CPU) >= share(Component.DISPLAY) -> Triple(
                "%APP%: 처리량이 많은 앱",
                "CPU 사용(평균 ${pct100(a.avgCpu ?: 0f)})이 많습니다. 앱을 최신 버전으로 업데이트하고, 자동 재생·애니메이션 효과를 끄세요. " +
                    "계속 많이 쓴다면 앱 정보에서 캐시를 지워 보세요.",
                0.2f * b.cpu,
            )
            else -> Triple(
                "%APP%: 화면 소모가 큰 앱",
                "화면 비중이 ${pct100(share(Component.DISPLAY))}입니다. 이 앱에서 다크 테마를 쓰거나 밝기를 낮춰 보세요.",
                0.2f * b.display,
            )
        }
        val daily = saving / days
        if (daily < minSaving) return null
        return Advice("app_${a.pkg}", AdviceKind.SAVE, title, common, how, daily, AdviceAction.AppDetails(a.pkg), pkg = a.pkg)
    }

    private fun pct100(v: Float) = "${(v * 100).roundToInt()}%"
    private fun fmtMah(v: Float) = if (v >= 100f) "${v.roundToInt()} mAh" else "%.1f mAh".format(v)
    private fun fmtDur(ms: Long): String {
        val m = ms / 60_000
        return if (m >= 60) "${m / 60}시간 ${m % 60}분" else "${m}분"
    }
}
