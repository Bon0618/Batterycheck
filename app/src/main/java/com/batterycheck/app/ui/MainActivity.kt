package com.batterycheck.app.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.batterycheck.app.analysis.PeriodType
import com.batterycheck.app.analysis.Periods
import com.batterycheck.app.data.Prefs
import com.batterycheck.app.service.MonitorService

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 사용자가 측정을 켜 두었는데 서비스가 죽어 있으면 다시 시작
        if (Prefs(this).monitoringEnabled && !MonitorService.live.value.running) {
            try { MonitorService.start(this) } catch (_: Exception) { }
        }
        setContent { BatteryTheme { Root() } }
    }
}

private enum class Tab(val label: String) { LIVE("실시간"), REPORT("리포트"), ADVICE("절약"), SETTINGS("설정") }

@Composable
private fun Root() {
    var tab by rememberSaveable { mutableStateOf(Tab.LIVE) }
    // 리포트에서 앱을 누르면 상세 화면 (pkg, from, to)
    var detailPkg by rememberSaveable { mutableStateOf<String?>(null) }
    var detailFrom by rememberSaveable { mutableStateOf(0L) }
    var detailTo by rememberSaveable { mutableStateOf(0L) }
    // 리포트: 기간 종류, 기준 시각, 선택한 막대
    var reportType by rememberSaveable { mutableStateOf(PeriodType.SINCE_CHARGE) }
    var reportAnchor by rememberSaveable { mutableStateOf(System.currentTimeMillis()) }
    var reportSel by rememberSaveable { mutableStateOf<Int?>(null) }

    var showLogs by rememberSaveable { mutableStateOf(false) }
    if (showLogs) {
        BackHandler { showLogs = false }
        LogScreen(onBack = { showLogs = false })
        return
    }

    val pkg = detailPkg
    if (pkg != null) {
        BackHandler { detailPkg = null }
        AppDetailScreen(pkg, detailFrom, detailTo, onBack = { detailPkg = null })
        return
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = {
                            Icon(
                                when (t) {
                                    Tab.LIVE -> Icons.Filled.Home
                                    Tab.REPORT -> Icons.Filled.DateRange
                                    Tab.ADVICE -> Icons.Filled.Star
                                    Tab.SETTINGS -> Icons.Filled.Settings
                                },
                                contentDescription = null,
                            )
                        },
                        label = { Text(t.label) },
                    )
                }
            }
        }
    ) { pad ->
        val m = Modifier.padding(pad)
        when (tab) {
            Tab.LIVE -> LiveScreen(m, onOpenReport = { tab = Tab.REPORT })
            Tab.REPORT -> ReportScreen(
                m,
                type = reportType,
                anchor = reportAnchor,
                selected = reportSel,
                onType = {
                    reportType = it
                    reportAnchor = Periods.normalize(it, System.currentTimeMillis())
                    reportSel = null
                },
                onAnchor = { reportAnchor = it; reportSel = null },
                onSelect = { reportSel = it },
                onOpenApp = { p, from, to -> detailPkg = p; detailFrom = from; detailTo = to },
            )
            Tab.ADVICE -> AdviceScreen(m)
            Tab.SETTINGS -> SettingsScreen(m, onOpenLogs = { showLogs = true })
        }
    }
}
