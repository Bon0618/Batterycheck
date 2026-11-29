package com.batterycheck.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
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
import com.batterycheck.app.ui.TimeUtil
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
 * 가짜 하루치 데이터를 실제 계산 파이프라인(EnergyAttributor)으로 만들어 넣고
 * 리포트/상세 화면을 PNG 로 캡처한다. 실행: ./gradlew testDebugUnitTest -Pscreenshots
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h1400dp-xxhdpi")
class ScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private val ctx get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val day = TimeUtil.addDays(TimeUtil.startOfDay(System.currentTimeMillis()), -1)

    private data class Seg(
        val fromH: Float, val toH: Float, val pkg: String?, val cpu: Float, val gpu: Float,
        val bright: Float, val net: NetType, val bytesPerSec: Long,
    )

    @Before
    fun seed() {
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

        val segs = listOf(
            Seg(0f, 7f, null, 0.02f, 0f, 0f, NetType.WIFI, 200),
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
        val rnd = Random(7)
        val profile = PowerProfile()
        var level = 100f
        var rx = 0L
        var prev: Snapshot? = null
        for (seg in segs) {
            val on = seg.pkg != null
            val step = if (on) 10_000L else 600_000L
            var t = (seg.fromH * 3_600_000).toLong()
            val end = (seg.toH * 3_600_000).toLong()
            while (t < end) {
                val cpu = (seg.cpu * (0.7f + rnd.nextFloat() * 0.6f)).coerceIn(0f, 1f)
                val gpu = (seg.gpu * (0.7f + rnd.nextFloat() * 0.6f)).coerceIn(0f, 1f)
                val est = PowerModel.estimate(profile, on, seg.bright, cpu, gpu, seg.net, seg.bytesPerSec.toFloat())
                val ma = est.total * 0.75f / 3.85f
                rx += seg.bytesPerSec * step / 1000
                val s = Snapshot(
                    wallTime = day + t, elapsed = t, pkg = seg.pkg, screenOn = on,
                    brightness = if (on) seg.bright else null, autoBrightness = false,
                    cpuLoad = cpu, gpuLoad = gpu, netType = seg.net, rxTotal = rx, txTotal = rx / 10,
                    currentMa = ma, voltageMv = 3850, levelPct = level, charging = false,
                    chargeCounterMah = level / 100f * 4500f, temperatureC = 31f,
                )
                prev?.let { p -> EnergyAttributor.attribute(p, s, profile, 4500f)?.let(db::insert) }
                level -= ma * step / 3_600_000f / 4500f * 100f
                prev = s
                t += step
            }
        }
    }

    @Test
    fun reportDay() {
        compose.setContent {
            BatteryTheme { ReportScreen(Modifier, day, null, {}, {}, { _, _, _ -> }) }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTextExists("앱별 소모") }
        compose.onRoot().captureRoboImage("screenshots/report_day.png")
    }

    @Test
    fun reportHour() {
        compose.setContent {
            BatteryTheme { ReportScreen(Modifier, day, 19, {}, {}, { _, _, _ -> }) }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTextExists("앱별 소모") }
        compose.onRoot().captureRoboImage("screenshots/report_hour19.png")
    }

    @Test
    fun appDetail() {
        compose.setContent {
            BatteryTheme { AppDetailScreen("com.android.chrome", day, TimeUtil.addDays(day, 1)) {} }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTextExists("어디에 썼나") }
        compose.onRoot().captureRoboImage("screenshots/detail_chrome.png")
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextExists(t: String) =
        onAllNodes(androidx.compose.ui.test.hasText(t, substring = true)).fetchSemanticsNodes().isNotEmpty()
}
