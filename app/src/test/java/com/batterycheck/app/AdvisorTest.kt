package com.batterycheck.app

import com.batterycheck.app.analysis.AdviceAction
import com.batterycheck.app.analysis.AdviceKind
import com.batterycheck.app.analysis.Advisor
import com.batterycheck.app.analysis.DeviceContext
import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.SCREEN_OFF_PKG
import com.batterycheck.app.model.Sample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdvisorTest {

    private val H = 3_600_000L
    private val cap = 4500f

    /** 한 구간 만들기: 전류(mA) × 시간으로 mAh, 구성 요소 비율 지정 */
    private fun s(
        start: Long, dur: Long, pkg: String, ma: Float,
        cpu: Float = 0.3f, gpu: Float = 0.05f, display: Float = 0.4f, net: Float = 0.1f,
        b: Float = 0.5f, auto: Boolean = false, netType: NetType = NetType.WIFI,
        temp: Float = 30f, charging: Boolean = false, level: Float = 70f,
    ): Sample {
        val mah = if (charging) 0f else ma * dur / H.toFloat()
        val other = (1f - cpu - gpu - display - net).coerceAtLeast(0f)
        return Sample(
            start = start, end = start + dur, pkg = pkg, screenOn = pkg != SCREEN_OFF_PKG,
            brightness = if (pkg == SCREEN_OFF_PKG) -1f else b, autoBrightness = auto,
            cpuLoad = 0.3f, gpuLoad = gpu, netType = netType, rxBytes = 0, txBytes = 0, charging = charging,
            measured = true, avgPowerMw = ma * 3.85f, totalMah = mah,
            cpuMah = mah * cpu, gpuMah = mah * gpu, displayMah = mah * display, networkMah = mah * net, otherMah = mah * other,
            levelStart = level, levelEnd = level, temperatureC = temp,
        )
    }

    /** 배터리를 많이 쓰는 사용자: 밝은 화면·자동밝기 끔, 모바일 데이터 동영상, GPU 많은 게임, 높은 대기 소모, 밤새 100% 충전 */
    private fun wasteful(days: Int): List<Sample> {
        val out = mutableListOf<Sample>()
        for (d in 0 until days) {
            val t = d * 24 * H
            out += s(t, 7 * H, SCREEN_OFF_PKG, 0f, charging = true, level = 100f)                    // 0~7시 충전(100%)
            out += s(t + 7 * H, 1 * H, "com.android.chrome", 450f, b = 0.9f)                           // 브라우저
            out += s(t + 8 * H, 1 * H, "com.google.android.youtube", 600f, cpu = 0.2f, net = 0.35f,
                display = 0.35f, b = 0.85f, netType = NetType.CELLULAR)                               // 모바일 데이터 동영상
            out += s(t + 9 * H, 10 * H, SCREEN_OFF_PKG, 70f, cpu = 0.3f, gpu = 0f, display = 0f, net = 0.2f,
                netType = NetType.CELLULAR)                                                           // 대기 70mA ≈ 1.6%/h
            out += s(t + 19 * H, 1 * H, "com.example.game", 1300f, cpu = 0.35f, gpu = 0.35f, display = 0.25f,
                net = 0.02f, b = 0.95f, temp = 42f)                                                   // 게임, 고온
            out += s(t + 20 * H, 1 * H, "com.kakao.talk", 380f, b = 0.8f)
            out += s(t + 21 * H, 3 * H, SCREEN_OFF_PKG, 70f, cpu = 0.3f, gpu = 0f, display = 0f, net = 0.2f,
                netType = NetType.CELLULAR)
        }
        return out
    }

    @Test
    fun wastefulUsageGetsSpecificAdvice() {
        val r = Advisor.analyze(wasteful(3), cap, DeviceContext(darkMode = false, refreshRateHz = 120f))
        val ids = r.items.map { it.id }
        assertNull(r.notEnoughData)
        assertEquals(3f, r.days, 0.01f)
        assertTrue(ids.toString(), "brightness_auto" in ids)
        assertTrue(ids.toString(), "dark_mode" in ids)
        assertTrue(ids.toString(), "refresh_rate" in ids)
        assertTrue(ids.toString(), "use_wifi" in ids)
        assertTrue(ids.toString(), "standby" in ids)
        assertTrue(ids.toString(), "app_com.example.game" in ids)
        assertTrue(ids.toString(), "heat" in ids)
        assertTrue(ids.toString(), "charge_limit" in ids)

        // 게임은 GPU 비중이 커서 그래픽 설정 추천, 앱 정보 화면으로 연결
        val game = r.items.first { it.id == "app_com.example.game" }
        assertTrue(game.title, game.title.contains("그래픽"))
        assertTrue(game.evidence.startsWith("%APP% 사용 시"))
        assertTrue(game.action is AdviceAction.AppDetails)

        // 절약 추천이 먼저, 큰 순서대로. 수명 관련은 뒤에
        val save = r.items.takeWhile { it.kind == AdviceKind.SAVE }
        assertTrue(save.size >= 6)
        assertEquals(save.sortedByDescending { it.savingMahPerDay ?: 0f }.map { it.id }, save.map { it.id })
        assertTrue(r.items.drop(save.size).all { it.kind != AdviceKind.SAVE })

        // 대기 소모: 70mA / 4500mAh = 시간당 1.6%
        val standby = r.items.first { it.id == "standby" }
        assertTrue(standby.evidence, standby.evidence.contains("1.6%"))
        // (1.556 - 0.7)%/h × 4500mAh = 38.5 mAh/h, 하루 13시간 대기 → 약 500 mAh
        assertEquals(500f, standby.savingMahPerDay!!, 10f)

        // 합계는 하루 소모의 절반을 넘지 않음
        assertTrue(r.totalSavingMahPerDay > 0f)
        assertTrue(r.totalSavingMahPerDay <= r.dailyMah * 0.5f + 0.01f)
    }

    @Test
    fun standbyDiagnosesDeepSleepFailureAodAndSuspects() {
        val suspects = listOf(
            com.batterycheck.app.analysis.BgSuspect("com.cloud.sync", 40_000_000, 0, 30_000_000, 0),
            com.batterycheck.app.analysis.BgSuspect("com.music", 0, 0, 0, 3 * H),
        )
        val r = Advisor.analyze(wasteful(3), cap, DeviceContext(aodOn = true, backgroundSuspects = suspects))
        val sb = r.items.first { it.id == "standby" }
        // 10시간·3시간 연속 대기에서도 시간당 1.6% → 깊은 절전 실패
        assertTrue(sb.evidence, sb.evidence.contains("깊은 절전에 들어가지 못하고"))
        assertTrue(sb.evidence, sb.evidence.contains("AOD"))
        assertTrue(sb.evidence, sb.evidence.contains("아래 앱들이"))
        assertEquals(listOf("com.cloud.sync", "com.music"), sb.suspects.map { it.key })
        assertTrue(sb.howTo, sb.howTo.startsWith("1. 아래 앱 중"))
        assertTrue(sb.howTo, sb.howTo.contains("비행기 모드"))
    }

    @Test
    fun standbyHighOnlyRightAfterScreenOff() {
        // 낮에는 30분씩 자주 끄는데 그때 소모가 큼(앱 동기화), 밤 8시간 연속 대기는 정상(0.4%/h)
        val out = mutableListOf<Sample>()
        for (d in 0 until 3) {
            val t = d * 24 * H
            out += s(t, 8 * H, SCREEN_OFF_PKG, 18f, display = 0f)                       // 18mA = 0.4%/h
            var x = t + 8 * H
            repeat(16) {
                out += s(x, 15 * 60_000L, "com.android.chrome", 400f, b = 0.4f, auto = true)
                out += s(x + 15 * 60_000L, 45 * 60_000L, SCREEN_OFF_PKG, 160f, display = 0f, netType = NetType.WIFI) // 3.6%/h
                x += H
            }
        }
        val r = Advisor.analyze(out, cap, DeviceContext(darkMode = true, refreshRateHz = 60f))
        val sb = r.items.first { it.id == "standby" }
        assertTrue(sb.evidence, sb.evidence.contains("화면을 끈 직후"))
        assertTrue(sb.evidence, sb.evidence.contains("Wi-Fi 대기 중에도"))
        assertTrue(sb.suspects.isEmpty())
        assertTrue(sb.howTo, sb.howTo.startsWith("1. 배터리 사용량 화면에서"))
    }

    @Test
    fun efficientUsageGetsNoSavingAdvice() {
        val out = mutableListOf<Sample>()
        for (d in 0 until 3) {
            val t = d * 24 * H
            out += s(t, 7 * H, SCREEN_OFF_PKG, 0f, charging = true, level = 80f)
            out += s(t + 7 * H, 1 * H, "com.android.chrome", 300f, b = 0.3f, auto = true)
            out += s(t + 8 * H, 1 * H, "com.kakao.talk", 280f, b = 0.3f, auto = true)
            out += s(t + 9 * H, 15 * H, SCREEN_OFF_PKG, 25f, display = 0f) // 25mA ≈ 0.56%/h — 정상
        }
        val r = Advisor.analyze(out, cap, DeviceContext(darkMode = true, refreshRateHz = 60f))
        assertTrue(r.items.map { it.id }.toString(), r.items.none { it.kind == AdviceKind.SAVE })
        assertEquals(0f, r.totalSavingMahPerDay, 0f)
    }

    @Test
    fun tooLittleDataIsReported() {
        val r = Advisor.analyze(listOf(s(0, H, "com.android.chrome", 400f)), cap)
        assertNotNull(r.notEnoughData)
        assertTrue(r.items.isEmpty())
    }

    @Test
    fun frequentShortScreenOnsAreDetected() {
        // 하루 동안 20분마다 화면을 30초 켰다 끔 (72회)
        val raw = mutableListOf<Sample>()
        var t = 0L
        while (t < 24 * H) {
            raw += s(t, 30_000L, "com.android.systemui", 300f)
            raw += s(t + 30_000L, 20 * 60_000L - 30_000L, SCREEN_OFF_PKG, 30f, display = 0f)
            t += 20 * 60_000L
        }
        val r = Advisor.analyze(wasteful(1) + raw.map { it.copy(start = it.start + 24 * H, end = it.end + 24 * H) },
            cap, DeviceContext(), recentRaw = raw)
        val w = r.items.firstOrNull { it.id == "wakeups" }
        assertNotNull(r.items.map { it.id }.toString(), w)
        assertTrue(w!!.evidence, w.evidence.contains("72번"))
    }

    @Test
    fun unknownDeviceStateSkipsDeviceSpecificAdvice() {
        val r = Advisor.analyze(wasteful(2), cap, DeviceContext(darkMode = null, refreshRateHz = null))
        val ids = r.items.map { it.id }
        assertFalse("dark_mode" in ids)
        assertFalse("refresh_rate" in ids)
    }
}
