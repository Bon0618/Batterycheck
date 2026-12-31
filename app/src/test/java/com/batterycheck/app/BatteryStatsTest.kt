package com.batterycheck.app

import com.batterycheck.app.analysis.AdviceAction
import com.batterycheck.app.analysis.BatteryStatsParser
import com.batterycheck.app.analysis.StandbySettings
import com.batterycheck.app.analysis.WakeAnalysis
import com.batterycheck.app.analysis.WakeSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `dumpsys batterystats -c` 해석과 원인 분석. 줄 형식은 AOSP BatteryStats 의 checkin 출력과 같다 */
class BatteryStatsTest {

    private val dumpText = """
        9,hsp,0,10123,"com.example.sync"
        9,h,0,Bl=80
        9,0,i,vers,36,214,BP2A,BP2A
        9,0,i,uid,1000,android
        9,0,i,uid,10123,com.example.sync
        9,0,i,uid,10200,com.google.android.gsf
        9,0,i,uid,10200,com.google.android.gms
        9,0,i,uid,10300,com.example.map
        9,0,i,uid,10400,com.batterycheck.app
        9,0,l,bt,0,36000000,20000000,36000000,20000000,1798500000000,28800000,3600000,4000,3900,4100,0
        9,0,l,dc,20,20,5,15,900,400,0,0,100,200
        9,0,l,m,7200000,0,0,3000000,100000,90000,7200000,0,3,14400000,5,0,0,10,0,0,0,0,0,0,0
        9,0,l,sgt,3600000,7200000,10000000,10000000,5200000
        9,0,l,kwl,"PowerManagerService.WakeLocks",9000000,100,0,500
        9,0,l,kwl,"qcom_rx_wakelock, wlan",1200000,300,0,500
        9,0,l,kwl,"IPA_WS",30000,30,0,500
        9,0,l,wr,"57 qcom,glink-smem-native-mpss",5000,400
        9,0,l,wr,"Abort: Pending Wakeup Sources: sec_nfc",100,2
        9,10123,l,wl,*sync*/com.android.contacts/com.google/someone@gmail.com,0,f,0,0,0,0,900000,p,40,0,60000,950000,900000,bp,40,0,60000,950000,0,w,0,0,0,0
        9,10123,l,wl,upload,0,f,0,0,0,0,300000,p,3,0,60000,300000,0,bp,0,0,0,0,0,w,0,0,0,0
        9,10123,l,wua,*walarm*:com.example.sync.TICK,120
        9,10123,l,ctf,A,3,10,20,30,100000,200000,300000
        9,10123,l,nt,1,1,1,1,1,1,1,1,0,0,0,0,7,5,0,0,0,0,0,0,0,0
        9,10123,l,sy,"com.android.contacts/someone@gmail.com/com.google",1000,8,500,8
        9,10200,l,wl,NlpWakeLock,0,f,0,0,0,0,600000,p,900,0,3000,600000,0,bp,0,0,0,0,0,w,0,0,0,0
        9,10300,l,sr,-10000,1800000,4,1,1800000,100
        9,10400,l,wl,self,0,f,0,0,0,0,900000,p,1,0,900000,900000,0,bp,0,0,0,0,0,w,0,0,0,0
        9,1000,l,wl,*alarm*,0,f,0,0,0,0,120000,p,500,0,900,120000,0,bp,0,0,0,0,0,w,0,0,0,0
        9,10999,l,wl,tiny,0,f,0,0,0,0,1000,p,1,0,1000,1000,0,bp,0,0,0,0,0,w,0,0,0,0
    """.trimIndent()

    private fun parse() = BatteryStatsParser().apply { dumpText.lines().forEach { feed(it) } }.finish()!!

    @Test
    fun splitKeepsCommasInsideQuotes() {
        assertEquals(listOf("9", "0", "l", "wr", "a,b", "5", "1"), BatteryStatsParser.split("9,0,l,wr,\"a,b\",5,1"))
        assertEquals(listOf("9", "0", "l", "kwl", "x"), BatteryStatsParser.split("9,0,l,kwl,\"x\""))
    }

    @Test
    fun parsesSummaryAndPerAppNumbers() {
        val d = parse()
        assertEquals(1798500000000L, d.startClockMs)
        assertEquals(28_800_000L, d.screenOffMs)
        assertEquals(3_600_000L, d.screenOffAwakeMs)
        assertEquals(400f, d.screenOffMah!!, 0f)
        assertEquals(14_400_000L, d.deepDozeMs)
        assertEquals(5, d.signalMs.size)
        val a = d.uids.getValue(10123)
        assertEquals(1_200_000L, a.wakelockMs)
        assertEquals(120, a.alarms)
        assertEquals(600_000L, a.screenOffCpuMs) // 뒤쪽 3개(화면 꺼짐)만
        assertEquals(12, a.netWakeups)
        assertEquals(8, a.syncCount)
        assertEquals(1_800_000L, d.uids.getValue(10300).gpsMs)
        assertEquals(listOf("com.example.sync"), d.packages[10123])
    }

    @Test
    fun deniedOutputIsNotADump() {
        val p = BatteryStatsParser()
        p.feed("Permission Denial: can't dump BatteryStats from pid=1, uid=10400")
        assertNull(p.finish())
    }

    @Test
    fun ranksAppsAndExplainsWhatToDo() {
        val r = WakeAnalysis.analyze(parse(), StandbySettings(), "com.batterycheck.app")
        assertEquals(0.125f, r.awakeRatio!!, 0.001f)
        assertEquals(0.5f, r.deepDozeRatio!!, 0.001f)
        // 자기 자신과 사소한 앱은 빠진다
        assertEquals(listOf("com.example.sync", "com.google.android.gms", "com.example.map", "#uid:1000"), r.apps.map { it.key })

        val byKey = r.items.filter { it.id.startsWith("wake_app_") }.associateBy { it.id.removePrefix("wake_app_").toInt() }
        val sync = byKey.getValue(10123)
        assertEquals("com.example.sync", sync.pkg)
        assertTrue(sync.action is AdviceAction.AppDetails)
        assertTrue(sync.evidence, sync.evidence.contains("알람으로 깨움 120번"))
        assertTrue(sync.evidence, "someone" !in sync.evidence && "gmail" !in sync.evidence)
        assertTrue(byKey.getValue(10200).howTo.startsWith("Google Play 서비스"))
        assertTrue(byKey.getValue(10300).title.contains("위치"))
        assertTrue(byKey.getValue(1000).title.startsWith("Android 시스템"))
        assertNull(byKey.getValue(1000).action)

        val ids = r.items.map { it.id }
        assertTrue(ids.toString(), "wake_src_WIFI" in ids && "wake_src_MODEM" in ids && "weak_signal" in ids)
        assertTrue(ids.toString(), "wake_src_NFC" !in ids) // 2번뿐이라 제외
    }

    @Test
    fun classifiesKernelNames() {
        assertEquals(WakeSource.USB, WakeSource.classify("xhci-hcd.0"))
        assertEquals(WakeSource.BLUETOOTH, WakeSource.classify("BT_bt_wake"))
        assertEquals(WakeSource.DISPLAY, WakeSource.classify("mmss_mdp"))
        assertEquals(WakeSource.ALARM, WakeSource.classify("alarmtimer"))
        assertEquals(WakeSource.TOUCH, WakeSource.classify("sec_ts"))
        assertEquals(WakeSource.OTHER, WakeSource.classify("eventpoll"))
    }

    @Test
    fun sanitizeRemovesAccountsAndNumbers() {
        assertEquals("*sync*/com.android.contacts", WakeAnalysis.sanitize("*sync*/com.android.contacts/com.google/a.b@x.co"))
        assertEquals("job (계정) (번호)", WakeAnalysis.sanitize("job a.b@x.co 01012345678"))
    }
}
