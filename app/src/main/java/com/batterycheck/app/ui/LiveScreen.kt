package com.batterycheck.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.batterycheck.app.analysis.Analyzer
import com.batterycheck.app.analysis.RangeReport
import com.batterycheck.app.collect.ForegroundAppTracker
import com.batterycheck.app.data.Prefs
import com.batterycheck.app.data.SampleDb
import com.batterycheck.app.service.MonitorService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun LiveScreen(modifier: Modifier, onOpenReport: () -> Unit) {
    val ctx = LocalContext.current
    val live by MonitorService.live.collectAsStateWithLifecycle()
    var usageOk by remember { mutableStateOf(ForegroundAppTracker.hasUsageAccess(ctx)) }
    var notifOk by remember { mutableStateOf(true) }
    var resumeTick by remember { mutableIntStateOf(0) }

    LifecycleResumeEffect(Unit) {
        usageOk = ForegroundAppTracker.hasUsageAccess(ctx)
        notifOk = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        resumeTick++
        onPauseOrDispose { }
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifOk = it }

    var today by remember { mutableStateOf<RangeReport?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        // 화면이 보일 때만 30초마다 새로고침 (앱이 백그라운드면 멈춤)
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                today = withContext(Dispatchers.IO) {
                    val from = TimeUtil.startOfDay(System.currentTimeMillis())
                    val to = System.currentTimeMillis()
                    Analyzer.report(SampleDb.get(ctx).queryForRange(from, to), from, to)
                }
                delay(30_000)
            }
        }
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("배터리 체크", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "어떤 앱이, 어떤 상황(CPU·GPU·화면 밝기·네트워크)에서 배터리를 얼마나 썼는지 기록합니다.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (!usageOk || !notifOk) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("권한이 필요합니다", fontWeight = FontWeight.Bold)
                    if (!usageOk) {
                        Text("• 사용 정보 접근: 지금 화면에 떠 있는 앱을 알아내기 위해 필요합니다. 목록에서 '배터리 체크'를 찾아 허용해 주세요.",
                            style = MaterialTheme.typography.bodySmall)
                        Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }) {
                            Text("사용 정보 접근 허용하기")
                        }
                    }
                    if (!notifOk && Build.VERSION.SDK_INT >= 33) {
                        Text("• 알림: 측정 중 상태 표시를 위해 필요합니다.", style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                            Text("알림 허용하기")
                        }
                    }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (live.running) "측정 중" else "측정 꺼짐", fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (live.running) "측정 간격 ${Prefs(ctx).intervalSec}초 · 이번 실행 ${live.samplesToday}개 구간 기록"
                            else "측정을 시작하면 백그라운드에서 계속 기록합니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (live.running) {
                        OutlinedButton(onClick = { MonitorService.stop(ctx) }) { Text("중지") }
                    } else {
                        Button(onClick = { MonitorService.start(ctx) }) { Text("측정 시작") }
                    }
                }
                TextButton(onClick = {
                    ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }) { Text("정확한 측정을 위해: 배터리 최적화에서 제외하기") }
            }
        }

        val s = live.snapshot
        if (live.running && s != null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("지금 상태", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    val power = live.lastSample?.avgPowerMw
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            if (s.charging) "충전 중" else power?.let { "${it.roundToInt()} mW" } ?: "측정 중…",
                            style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "배터리 ${s.levelPct.roundToInt()}%",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    }
                    InfoRow("현재 앱", s.pkg?.let { AppLabels.label(ctx, it) } ?: if (usageOk) "-" else "권한 필요")
                    InfoRow("방전 전류", s.currentMa?.let { "${it.roundToInt()} mA" } ?: if (s.charging) "충전 중" else "센서 미지원")
                    InfoRow("CPU", Fmt.pct(s.cpuLoad))
                    InfoRow("GPU", Fmt.pct(s.gpuLoad))
                    InfoRow("화면 밝기", Fmt.pct(s.brightness) + if (s.autoBrightness) " (자동)" else "")
                    InfoRow("네트워크", s.netType.label)
                    InfoRow("배터리 온도", s.temperatureC?.let { "%.1f°C".format(it) } ?: "-")
                    Spacer(Modifier.height(4.dp))
                    Text("측정 방식", style = MaterialTheme.typography.labelLarge)
                    InfoRow("CPU", live.cpuSource)
                    InfoRow("GPU", live.gpuSource)
                    InfoRow("전류 센서", if (live.currentSensor) "실측 사용" else "미확인 (추정치 사용)")
                }
            }
        }

        today?.let { r ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("오늘 많이 쓴 앱", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    if (r.apps.isEmpty()) {
                        Text("아직 기록이 없습니다.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val cap = Prefs(ctx).capacityMah
                    r.apps.take(3).forEach { a ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AppIcon(a.pkg, 28)
                            Spacer(Modifier.width(8.dp))
                            Text(AppLabels.label(ctx, a.pkg), Modifier.weight(1f), maxLines = 1)
                            Text(Fmt.mah(a.totalMah) + (Fmt.batteryPct(a.totalMah, cap)?.let { " ($it)" } ?: ""),
                                fontWeight = FontWeight.Medium)
                        }
                    }
                    if (r.apps.isNotEmpty()) TextButton(onClick = onOpenReport) { Text("자세히 보기") }
                }
            }
        }
    }
}

@Composable
fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}
