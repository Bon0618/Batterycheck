package com.batterycheck.app.analysis

import kotlin.math.roundToInt

/** 커널 wake lock·wakeup 이유를 하드웨어/기능별로 묶은 것 */
enum class WakeSource(val label: String, val howTo: String) {
    MODEM("통신 모뎀",
        "신호가 약한 곳에서 특히 심합니다. 가능하면 Wi-Fi에 연결하고, '설정 > 연결 > 모바일 네트워크'에서 네트워크 방식을 LTE 우선으로 바꿔 보세요."),
    WIFI("Wi-Fi",
        "Wi-Fi 신호가 약한 곳이면 연결을 끊거나 공유기에 가깝게 두세요. 근처 네트워크 자동 검색·알림도 꺼 보세요."),
    BLUETOOTH("블루투스",
        "안 쓰는 블루투스 기기(워치·이어폰·차량 등)의 연결을 끊거나 블루투스를 끄고, '위치 서비스 > 블루투스 검색'도 꺼 보세요."),
    SENSOR("센서",
        "'설정 > 유용한 기능 > 모션 및 제스처'의 들어서 켜기·두 번 두드려 켜기 같은 동작 기능 중 안 쓰는 것을 끄세요."),
    TOUCH("터치 화면",
        "'두 번 두드려 화면 켜기'를 끄고, '설정 > 디스플레이 > 오작동 방지'를 켜서 주머니 속 터치를 막으세요."),
    ALARM("알람(타이머)",
        "앱이 정해 둔 시간마다 폰을 깨우고 있습니다. 아래 앱 목록에서 알람이 많은 앱을 제한하세요."),
    AUDIO("오디오",
        "화면을 끄기 전에 음악·영상·녹음을 멈추고, 항상 듣고 있는 음성 호출(예: Bixby 음성 호출)을 끄세요."),
    NFC("NFC", "NFC를 쓰지 않는다면 끄세요."),
    USB("USB", "쓰지 않을 때는 USB 액세서리나 케이블을 빼 두세요."),
    GPS("GPS", "위치를 계속 쓰는 앱(내비·운동 기록·위치 공유)을 끄거나, 위치 권한을 '앱 사용 중에만'으로 바꾸세요."),
    DISPLAY("화면 장치", "AOD나 알림 때문에 화면이 자주 켜지는지 확인하세요."),
    FINGERPRINT("지문 센서", "화면이 꺼진 상태에서 지문 아이콘을 계속 표시하는 설정이 있으면 꺼 보세요."),
    CHARGER("충전·전원 관리", "전원 관리 장치의 동작이라 사용자가 바꿀 것은 거의 없습니다."),
    OTHER("기타", "특정 장치로 분류되지 않는 항목입니다.");

    companion object {
        // 위에서부터 먼저 맞는 것을 쓴다 (예: xhci 는 USB, hci 는 블루투스)
        private val rules = listOf(
            DISPLAY to listOf("mdss", "mmss", "drm", "sde_", "display", "panel", "decon"),
            USB to listOf("usb", "xhci", "dwc3", "typec", "ucsi"),
            BLUETOOTH to listOf("bluetooth", "bt_", "btfm", "bluesleep", "hci"),
            WIFI to listOf("wlan", "wifi", "wcnss", "cnss"),
            NFC to listOf("nfc"),
            GPS to listOf("gnss", "gps"),
            FINGERPRINT to listOf("finger", "qbt", "fp_"),
            TOUCH to listOf("touch", "sec_ts", "fts_ts", "goodix", "synaptics"),
            SENSOR to listOf("sensor", "slpi", "ssc", "sns_", "chub", "ssp"),
            ALARM to listOf("alarm", "rtc"),
            AUDIO to listOf("audio", "snd", "lpass", "adsp", "sound", "codec", "wcd"),
            MODEM to listOf("rmnet", "ipa", "qmi", "modem", "mpss", "mss", "radio", "rild", "ril_", "mhi", "umts", "qcril"),
            CHARGER to listOf("batt", "charg", "muic", "power_supply", "pmic"),
        )

        fun classify(name: String): WakeSource {
            val n = name.lowercase()
            return rules.firstOrNull { (_, keys) -> keys.any { it in n } }?.first ?: OTHER
        }
    }
}

data class SourceUsage(val source: WakeSource, val ms: Long, val count: Int)

data class AppWake(
    /** 패키지 이름, 시스템 UID 는 "#uid:1000" */
    val key: String,
    val stat: UidStat,
) {
    /** 순위용 점수(대략 초 단위) */
    val score: Double get() = stat.wakelockMs / 1000.0 + stat.screenOffCpuMs / 1000.0 +
        stat.alarms * 2.0 + stat.netWakeups * 2.0 + stat.gpsMs / 5000.0
}

data class WakeReport(
    val startClockMs: Long,
    val screenOffMs: Long,
    val awakeRatio: Float?,
    val screenOffMah: Float?,
    val deepDozeRatio: Float?,
    val apps: List<AppWake>,
    val sources: List<SourceUsage>,
    val items: List<Advice>,
)

/** 시스템 배터리 기록에서 화면 꺼짐 동안 폰을 깨운 원인과 줄이는 방법을 뽑는다 */
object WakeAnalysis {

    private const val MIN_WAKELOCK_MS = 60_000L
    private const val MIN_CPU_MS = 60_000L
    private const val MIN_ALARMS = 10
    private const val MIN_WAKEUPS = 10
    private const val MIN_GPS_MS = 5 * 60_000L
    private const val MAX_APPS = 6
    private const val WEAK_SIGNAL_SHARE = 0.2f
    private const val GMS = "com.google.android.gms"

    private val email = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val longNumber = Regex("\\+?\\d{6,}")

    /** 작업 이름에 섞여 있을 수 있는 계정·전화번호를 지운다 */
    fun sanitize(name: String): String {
        var s = name
        // 동기화 이름은 "권한/계정/계정종류" 꼴이라 권한 부분만 남긴다
        if (s.startsWith("*sync*/")) s = "*sync*/" + s.removePrefix("*sync*/").substringBefore('/')
        s = longNumber.replace(email.replace(s, "(계정)"), "(번호)")
        return if (s.length > 40) s.take(39) + "…" else s
    }

    /** UID → 표시 키. 같은 UID 를 여러 앱이 공유하면 대표 하나 */
    fun keyOf(uid: Int, packages: Map<Int, List<String>>): String {
        val appId = uid % 100_000
        if (appId < 10_000) return "#uid:$appId"
        val list = packages[appId] ?: return "#uid:$uid"
        return if (GMS in list) GMS else list.first()
    }

    /** 순위를 매긴 앱 (노이즈 수준은 제외) */
    fun apps(dump: BatteryStatsDump, ownPackage: String): List<AppWake> = dump.uids.values
        .filter { it.uid != 0 }
        .filter {
            it.wakelockMs >= MIN_WAKELOCK_MS || it.screenOffCpuMs >= MIN_CPU_MS || it.alarms >= MIN_ALARMS ||
                it.netWakeups >= MIN_WAKEUPS || it.gpsMs >= MIN_GPS_MS
        }
        .map { AppWake(keyOf(it.uid, dump.packages), it) }
        .filter { it.key != ownPackage }
        .sortedByDescending { it.score }
        .take(MAX_APPS)

    fun sources(dump: BatteryStatsDump): List<SourceUsage> {
        val ms = HashMap<WakeSource, Long>()
        val count = HashMap<WakeSource, Int>()
        // PowerManagerService.* 는 앱 wake lock 을 합친 것이라 중복
        for (k in dump.kernelWakelocks) {
            if (k.name.startsWith("PowerManagerService")) continue
            val s = WakeSource.classify(k.name)
            ms[s] = (ms[s] ?: 0L) + k.ms
        }
        for (r in dump.wakeupReasons) {
            val s = WakeSource.classify(r.name)
            count[s] = (count[s] ?: 0) + r.count
        }
        return WakeSource.entries.map { SourceUsage(it, ms[it] ?: 0L, count[it] ?: 0) }
            .filter { it.ms > 0L || it.count > 0 }
            .sortedByDescending { it.ms + it.count * 1000L }
    }

    fun analyze(dump: BatteryStatsDump, settings: StandbySettings, ownPackage: String): WakeReport {
        val apps = apps(dump, ownPackage)
        val sources = sources(dump)
        val items = mutableListOf<Advice>()
        val off = dump.screenOffMs

        apps.forEach { items += appAdvice(it, settings) }

        // 화면 꺼짐 시간의 2% 이상 깨워 두었거나 자주(시간당 6번 이상) 깨운 장치만
        val hours = (off / 3_600_000.0).coerceAtLeast(1.0)
        sources.filter { it.source != WakeSource.OTHER && it.source != WakeSource.CHARGER }
            .filter { (off > 0 && it.ms >= off * 0.02) || it.count >= hours * 6 }
            .take(3)
            .forEach { s ->
                val facts = listOfNotNull(
                    s.ms.takeIf { it >= 1000L }?.let { "깨어 있게 한 시간 ${duration(it)}" },
                    s.count.takeIf { it > 0 }?.let { "깨운 횟수 ${it}번" },
                ).joinToString(", ")
                items += Advice(
                    "wake_src_${s.source.name}", AdviceKind.SAVE, "${s.source.label} 쪽이 폰을 자주 깨워요",
                    "시스템 커널 기록: $facts.", s.source.howTo, null, actionFor(s.source),
                )
            }

        val signalTotal = dump.signalMs.sum()
        if (signalTotal > 0 && dump.signalMs.size >= 2) {
            val weak = (dump.signalMs[0] + dump.signalMs[1]).toFloat() / signalTotal
            if (weak >= WEAK_SIGNAL_SHARE) {
                items += Advice(
                    "weak_signal", AdviceKind.SAVE, "모바일 신호가 약한 시간이 많아요",
                    "마지막 충전 이후 ${(weak * 100).roundToInt()}% 동안 신호가 없거나 약했습니다 (화면 켜짐 포함). " +
                        "약한 신호에서는 모뎀이 전기를 훨씬 많이 씁니다.",
                    "실내에서는 Wi-Fi와 Wi-Fi 통화를 쓰고, 신호가 거의 없는 곳에서 오래 있으면 비행기 모드를 켠 뒤 Wi-Fi만 켜세요.",
                    null, AdviceAction.NetworkSettings,
                )
            }
        }

        if (items.isEmpty()) {
            items += Advice(
                "wake_none", AdviceKind.INFO, "눈에 띄게 폰을 깨운 앱이 없어요",
                "마지막 충전 이후 시스템 기록에서 기준 이상으로 폰을 깨운 앱이나 장치를 찾지 못했습니다.",
                "충전 직후라면 몇 시간 사용한 뒤 다시 확인해 주세요.", null, null,
            )
        }

        return WakeReport(
            startClockMs = dump.startClockMs,
            screenOffMs = off,
            awakeRatio = if (off > 0) (dump.screenOffAwakeMs.toFloat() / off).coerceIn(0f, 1f) else null,
            screenOffMah = dump.screenOffMah,
            deepDozeRatio = if (off > 0) (dump.deepDozeMs.toFloat() / off).coerceIn(0f, 1f) else null,
            apps = apps,
            sources = sources,
            items = items,
        )
    }

    private enum class Reason(val title: String, val howTo: String) {
        LOCATION("위치를 자주 사용해요",
            "'앱 정보 > 권한 > 위치'를 '앱 사용 중에만 허용'으로 바꾸고, 앱 안의 위치 공유·이동 기록 기능을 끄세요."),
        ALARM("알람으로 폰을 자주 깨워요",
            "앱 안의 주기적 새로고침·알림 간격을 늘리거나 끄고, '앱 정보 > 배터리'를 '제한'(삼성: '절전')으로 바꾸세요."),
        NETWORK("통신(푸시·동기화)으로 폰을 자주 깨워요",
            "필요 없는 알림과 자동 동기화·백업을 끄세요. '앱 정보 > 모바일 데이터'에서 백그라운드 데이터 사용을 막을 수도 있습니다."),
        AUDIO("소리 기능 때문에 계속 깨어 있어요",
            "화면을 끄기 전에 재생·녹음을 멈추고, 백그라운드 재생이 필요 없으면 끄세요."),
        WAKELOCK("폰이 잠들지 못하게 붙잡고 있어요",
            "'앱 정보 > 배터리'를 '제한'(삼성: '절전')으로 바꾸세요. 알림이 늦게 올 수 있으니 꼭 필요한 메신저는 그대로 두세요."),
        CPU("꺼진 화면에서 계속 작업해요",
            "앱 안의 자동 작업(백업·업로드·분석·위젯 갱신)을 끄고, 그래도 계속되면 '앱 정보 > 배터리'를 '제한'(삼성: '절전')으로 바꾸세요."),
    }

    private fun reasonOf(s: UidStat): Reason {
        if (s.gpsMs >= MIN_GPS_MS) return Reason.LOCATION
        val top = s.wakelocks.maxByOrNull { it.ms }
        if (top != null && top.ms >= MIN_WAKELOCK_MS && "audio" in top.name.lowercase()) return Reason.AUDIO
        return listOf(
            Reason.WAKELOCK to s.wakelockMs / 1000.0,
            Reason.CPU to s.screenOffCpuMs / 1000.0,
            Reason.ALARM to s.alarms * 2.0,
            Reason.NETWORK to s.netWakeups * 2.0,
        ).maxBy { it.second }.first
    }

    private fun appAdvice(a: AppWake, settings: StandbySettings): Advice {
        val s = a.stat
        val reason = reasonOf(s)
        val facts = listOfNotNull(
            s.wakelockMs.takeIf { it >= 1000L }?.let { "폰을 깨워 둔 시간 ${duration(it)}" },
            s.screenOffCpuMs.takeIf { it >= 1000L }?.let { "CPU 작업 ${duration(it)}" },
            s.alarms.takeIf { it > 0 }?.let { "알람으로 깨움 ${it}번" },
            s.netWakeups.takeIf { it > 0 }?.let { "통신으로 깨움 ${it}번" },
            s.gpsMs.takeIf { it >= 60_000L }?.let { "GPS ${duration(it)} (화면 켜짐 포함)" },
        ).joinToString(" · ")
        val names = s.wakelocks.sortedByDescending { it.ms }.filter { it.ms >= 10_000L }.take(2)
            .map { sanitize(it.name) }
        var evidence = facts
        if (names.isNotEmpty()) evidence += "\n주요 작업 이름: " + names.joinToString(", ")
        if (a.key in settings.unrestricted) evidence += "\n배터리 최적화에서 제외(제한 없음)되어 있습니다."

        val pkg = a.key.takeUnless { it.startsWith("#") }
        val how = when {
            a.key == GMS -> "Google Play 서비스는 제한하면 알림·위치가 망가질 수 있습니다. 대신 '설정 > 위치'의 Google 위치 정확도·기록과 " +
                "'설정 > 계정 및 백업'의 동기화·백업 항목 중 필요 없는 것을 끄세요."
            pkg == null || a.key in settings.systemComponents ->
                "시스템 구성 요소라 제한하지 마세요. 이 기능을 쓰는 앱의 동기화·알림·위치 사용을 줄이면 함께 줄어듭니다."
            else -> reason.howTo
        }
        val title = if (pkg != null) "%APP%: ${reason.title}" else "${systemName(a.key)}: ${reason.title}"
        return Advice(
            "wake_app_${a.stat.uid}", AdviceKind.SAVE, title, evidence, how, null,
            pkg?.let { AdviceAction.AppDetails(it) }, pkg = pkg,
        )
    }

    private fun systemName(key: String): String {
        val uid = key.removePrefix("#uid:").toIntOrNull() ?: return key
        return BackgroundRanking.systemUidName(uid) ?: "앱 UID $uid"
    }

    private fun actionFor(s: WakeSource): AdviceAction? = when (s) {
        WakeSource.MODEM, WakeSource.WIFI, WakeSource.BLUETOOTH, WakeSource.NFC -> AdviceAction.NetworkSettings
        WakeSource.GPS -> AdviceAction.LocationSettings
        WakeSource.DISPLAY, WakeSource.TOUCH, WakeSource.FINGERPRINT -> AdviceAction.DisplaySettings
        WakeSource.ALARM -> AdviceAction.BatteryUsage
        else -> null
    }

    private fun duration(ms: Long): String {
        val sec = ms / 1000
        val m = sec / 60
        return when {
            m >= 60 -> "${m / 60}시간 ${m % 60}분"
            m > 0 -> "${m}분"
            else -> "${sec}초"
        }
    }
}
