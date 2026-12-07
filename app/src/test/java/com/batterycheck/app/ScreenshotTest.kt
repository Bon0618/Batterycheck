package com.batterycheck.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import com.batterycheck.app.analysis.PeriodType
import com.batterycheck.app.analysis.Periods
import com.batterycheck.app.data.Prefs
import com.batterycheck.app.data.SampleDb
import com.batterycheck.app.model.EnergyAttributor
import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.PowerModel
import com.batterycheck.app.model.PowerProfile
import com.batterycheck.app.model.Snapshot
import com.batterycheck.app.ui.AppDetailScreen
import com.batterycheck.app.ui.BatteryTheme
import com.batterycheck.app.ui.ReportScreen
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.random.Random

/**
 * 가짜 열흘치 데이터(매일 새벽 충전)를 실제 계산 파이프라인(EnergyAttributor)으로 만들어 넣고
 * 리포트/상세 화면을 PNG 로 캡처한다. 실행: ./gradlew testDebugUnitTest -Pscreenshots
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h1400dp-xxhdpi")
class ScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val now = System.currentTimeMillis()
    private val today = Periods.startOfDay(now)
    private val yesterday = Periods.addDays(today, -1)

    private data class Seg(
        val fromH: Float, val toH: Float, val pkg: String?, val cpu: Float, val gpu: Float,
        val bright: Float, val net: NetType, val bytesPerSec: Long, val charging: Boolean = false,
    )

    private val dayPattern = listOf(
        Seg(0f, 6f, null, 0.02f, 0f, 0f, NetType.WIFI, 200, charging = true),
        Seg(6f, 7f, null, 0.02f, 0f, 0f, NetType.WIFI, 200),
        Seg(7f, 7.5f, "com.kakao.talk", 0.15f, 0.05f, 0.45f, NetType.WIFI, 3_000),
        Seg(7.5f, 8.5f, "com.android.chrome", 0.35f, 0.12f, 0.7f, NetType.WIFI, 150_000),
        Seg(8.5f, 9.2f, "com.google.android.youtube", 0.2f, 0.25f, 0.8f, NetType.CELLULAR, 600_000),
        Seg(9.2f, 12f, null, 0.02f, 0f, 0f, NetType.CELLULAR, 300),
        Seg(12f, 12.6f, "com.android.chrome", 0.3f, 0.1f, 0.9f, NetType.CELLULAR, 120_000),
        Seg(12.6f, 13f, "com.kakao.talk", 0.12f, 0.05f, 0.9f, NetType.CELLULAR, 5_000),
        Seg(13f, 19f, null, 0.02f, 0f, 0f, NetType.WIFI, 200),
        Seg(19f, 20.2f, "com.example.game", 0.55f, 0.75f, 0.85f, NetType.WIFI, 20_000),
        Seg(20.2f, 21f, "com.google.android.youtube", 0.18f, 0.22f, 0.4f, NetType.WIFI, 500_000),
        Seg(21f, 21.5f, "com.android.chrome", 0.28f, 0.08f, 0.3f, NetType.WIFI, 90_000),
        Seg(21.5f, 24f, null, 0.02f, 0f, 0f, NetType.WIFI, 200),
    )

    @Before
    fun seed() {
        SampleDb.resetForTests()
        val pm = shadowOf(ctx.packageManager)
        mapOf(
            "com.android.chrome" to "Chrome",
            "com.google.android.youtube" to "YouTube",
            "com.example.game" to "레이싱 게임",
            "com.kakao.talk" to "카카오톡",
        ).forEach { (p, l) ->
            pm.installPackage(PackageInfo().apply {
                packageName = p
                applicationInfo = ApplicationInfo().apply { packageName = p; nonLocalizedLabel = l }
            })
        }
        Prefs(ctx).manualCapacityMah = 4500
        val db = SampleDb.get(ctx)
        db.clear()

        val rnd = Random(7)
        val profile = PowerProfile()
        var level = 100f
        var rx = 0L
        var prev: Snapshot? = null
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            for (d in -10..0) {
                val dayStart = Periods.addDays(today, d)
                val usage = 0.7f + rnd.nextFloat() * 0.6f // 날마다 사용량이 다르게
                for (seg in dayPattern) {
                    val on = seg.pkg != null
                    val step = if (on) 30_000L else 600_000L
                    var t = dayStart + (seg.fromH * 3_600_000).toLong()
                    val end = dayStart + (seg.toH * 3_600_000).toLong()
                    while (t < end && t < now) {
                        val cpu = (seg.cpu * usage * (0.7f + rnd.nextFloat() * 0.6f)).coerceIn(0f, 1f)
                        val gpu = (seg.gpu * usage * (0.7f + rnd.nextFloat() * 0.6f)).coerceIn(0f, 1f)
                        val est = PowerModel.estimate(profile, on, seg.bright, cpu, gpu, seg.net, seg.bytesPerSec.toFloat())
                        val ma = est.total * 0.75f / 3.85f
                        rx += seg.bytesPerSec * step / 1000
                        if (seg.charging) level = minOf(100f, level + 1.5f)
                        val s = Snapshot(
                            wallTime = t, elapsed = t - Periods.addDays(today, -11), pkg = seg.pkg, screenOn = on,
                            brightness = if (on) seg.bright else null, autoBrightness = false,
                            cpuLoad = cpu, gpuLoad = gpu, netType = seg.net, rxTotal = rx, txTotal = rx / 10,
                            currentMa = if (seg.charging) null else ma, voltageMv = 3850, levelPct = level,
                            charging = seg.charging, chargeCounterMah = level / 100f * 4500f, temperatureC = 31f,
                        )
                        prev?.let { p -> EnergyAttributor.attribute(p, s, profile, 4500f)?.let(db::insert) }
                        if (!seg.charging) level = maxOf(1f, level - ma * step / 3_600_000f / 4500f * 100f)
                        prev = s
                        t += step
                    }
                }
            }
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }

    private fun report(type: PeriodType, anchor: Long, sel: Int? = null, name: String) {
        compose.setContent {
            BatteryTheme {
                ReportScreen(Modifier, type, anchor, sel, {}, {}, {}, { _, _, _ -> })
            }
        }
        try {
            compose.waitUntil(60_000) { compose.exists("앱별 소모") }
        } finally {
            compose.onRoot().captureRoboImage("screenshots/$name.png")
        }
    }

    @Test fun sinceCharge() = report(PeriodType.SINCE_CHARGE, now, name = "report_since_charge")
    @Test fun day() = report(PeriodType.DAY, yesterday, name = "report_day")
    @Test fun dayHour() = report(PeriodType.DAY, yesterday, 19, name = "report_hour19")
    @Test fun week() = report(PeriodType.WEEK, Periods.startOfWeek(yesterday), name = "report_week")
    @Test fun month() = report(PeriodType.MONTH, Periods.startOfMonth(yesterday), name = "report_month")

    @Test
    fun appDetailWeek() {
        compose.setContent {
            BatteryTheme { AppDetailScreen("com.android.chrome", Periods.addDays(today, -6), now) {} }
        }
        compose.waitUntil(60_000) { compose.exists("어디에 썼나") }
        compose.onRoot().captureRoboImage("screenshots/detail_chrome.png")
    }

    @Test
    fun screenOffDetail() {
        compose.setContent {
            BatteryTheme { AppDetailScreen(com.batterycheck.app.model.SCREEN_OFF_PKG, yesterday, today) {} }
        }
        try {
            compose.waitUntil(60_000) { compose.exists("백그라운드에서 활동한 앱") }
        } finally {
            compose.onRoot().captureRoboImage("screenshots/detail_screen_off.png")
        }
    }

    @Test
    fun standbyAdviceCard() {
        val adv = com.batterycheck.app.analysis.Advisor.analyze(
            emptyList(), 4500f,
        ).let { _ ->
            com.batterycheck.app.analysis.Advice(
                "standby", com.batterycheck.app.analysis.AdviceKind.SAVE, "화면 꺼진 동안의 소모 줄이기",
                "화면이 꺼져 있을 때 시간당 2.5%씩 닳습니다 (보통 0.3~0.8%). 1시간 넘게 꺼 둔 동안에도 시간당 2.2%로, " +
                    "기기가 깊은 절전에 들어가지 못하고 있습니다. Wi-Fi 대기 중에도 2.1%로 높아, 통신 신호만의 문제는 아닙니다." +
                    "\n\n추정 원인:\n• 무언가가 폰을 계속 깨우고 있습니다.\n• 아래 앱들이 이 기간 백그라운드에서 통신하거나 서비스를 실행했습니다.",
                "1. 아래 앱 중 잘 안 쓰는 앱은 '앱 정보 > 배터리'에서 '제한'으로 바꾸세요.\n2. 블루투스·위치를 끄세요.\n3. 원인 가리기: 비행기 모드 1시간.",
                919f, com.batterycheck.app.analysis.AdviceAction.BatteryUsage,
                suspects = listOf(
                    com.batterycheck.app.analysis.BgSuspect("com.kakao.talk", 42_000_000, 0, 30_000_000, 0),
                    com.batterycheck.app.analysis.BgSuspect("com.google.android.youtube", 0, 0, 0, 95 * 60_000L),
                    com.batterycheck.app.analysis.BgSuspect("#uid:1000", 8_000_000, 0, 0, 0),
                ),
            )
        }
        compose.setContent {
            BatteryTheme {
                androidx.compose.foundation.layout.Box(Modifier.padding(16.dp)) {
                    com.batterycheck.app.ui.AdviceCard(adv, 4500f)
                }
            }
        }
        compose.waitUntil(60_000) { compose.exists("원인 후보") }
        compose.onRoot().captureRoboImage("screenshots/advice_standby.png")
    }

    @Test
    fun advice() {
        compose.setContent { BatteryTheme { com.batterycheck.app.ui.AdviceScreen(Modifier) } }
        try {
            compose.waitUntil(60_000) { compose.exists("하루 평균 소모") }
        } finally {
            compose.onRoot().captureRoboImage("screenshots/advice.png")
        }
    }

    @Test
    fun settings() {
        compose.setContent { BatteryTheme { com.batterycheck.app.ui.SettingsScreen(Modifier) {} } }
        compose.waitUntil(60_000) { compose.exists("진단 로그") }
        compose.onRoot().captureRoboImage("screenshots/settings.png")
    }

    @Test
    fun logs() {
        com.batterycheck.app.data.AppLog.i(ctx, "service", "측정 시작 (간격 10초)")
        com.batterycheck.app.data.AppLog.w(ctx, "anomaly", "비정상적으로 큰 전류 8500 mA (원본 -8500, 단위 UNKNOWN)")
        compose.setContent { BatteryTheme { com.batterycheck.app.ui.LogScreen {} } }
        try {
            compose.waitUntil(60_000) { compose.exists("=== 배터리 체크 진단") }
        } finally {
            compose.onRoot().captureRoboImage("screenshots/logs.png")
        }
    }

    private fun ComposeContentTestRule.exists(t: String) =
        onAllNodes(hasText(t, substring = true)).fetchSemanticsNodes().isNotEmpty()
}
