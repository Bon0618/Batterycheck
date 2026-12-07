package com.batterycheck.app.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.batterycheck.app.analysis.Advice
import com.batterycheck.app.analysis.AdviceAction
import com.batterycheck.app.analysis.AdviceKind
import com.batterycheck.app.analysis.AdviceReport
import com.batterycheck.app.analysis.Advisor
import com.batterycheck.app.analysis.BgSuspect
import com.batterycheck.app.collect.BackgroundCollector
import com.batterycheck.app.analysis.DeviceContext
import com.batterycheck.app.data.Maintenance
import com.batterycheck.app.data.Prefs
import com.batterycheck.app.data.SampleDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 측정 기록을 분석해 배터리 절약 방법을 추천하는 화면 */
@Composable
fun AdviceScreen(modifier: Modifier) {
    val ctx = LocalContext.current
    val capacity = remember { Prefs(ctx).capacityMah }
    var days by rememberSaveable { mutableIntStateOf(7) }
    var report by remember { mutableStateOf<AdviceReport?>(null) }

    LaunchedEffect(days) {
        report = null
        report = withContext(Dispatchers.IO) { load(ctx, days, capacity) }
    }

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("배터리 절약 추천", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "측정 기록을 분석해 효과가 큰 순서로 보여 줍니다. 절약량은 측정값을 바탕으로 한 추정치입니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(7, 30).forEach { d ->
                    FilterChip(selected = days == d, onClick = { days = d }, label = { Text("최근 ${d}일") })
                }
            }
        }
        val r = report
        if (r == null) {
            item { Text("분석 중…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            return@LazyColumn
        }
        r.notEnoughData?.let { msg ->
            item { Text(msg, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            return@LazyColumn
        }
        item { SummaryCard(r, capacity) }
        if (r.items.isEmpty()) {
            item {
                Text("특별히 고칠 점을 찾지 못했습니다. 지금처럼 쓰시면 됩니다.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(r.items, key = { it.id }) { a -> AdviceCard(a, capacity) }
    }
}

private fun load(ctx: Context, days: Int, capacity: Float?): AdviceReport {
    val db = SampleDb.get(ctx)
    val now = System.currentTimeMillis()
    val samples = db.queryForRange(now - days * 86_400_000L, now)
    // 화면 켜짐 횟수는 원본(10초 단위)이 남아 있는 최근 기간으로만 센다
    val raw = db.query(now - Maintenance.RAW_DAYS * 86_400_000L, now)
    // 분석 기간의 백그라운드 통신·서비스 기록 (원인 후보 앱)
    val suspects = try {
        BackgroundCollector.collect(ctx, now - days * 86_400_000L, now).suspects
    } catch (e: Exception) {
        emptyList()
    }
    return Advisor.analyze(samples, capacity, deviceContext(ctx).copy(backgroundSuspects = suspects), raw)
}

private fun deviceContext(ctx: Context): DeviceContext {
    val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val hz = try {
        if (Build.VERSION.SDK_INT >= 30) ctx.display?.refreshRate
        else @Suppress("DEPRECATION") (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.refreshRate
    } catch (e: Exception) {
        null
    }
    return DeviceContext(darkMode = night, refreshRateHz = hz, aodOn = aodOn(ctx))
}

/** 항상 켜진 화면(AOD) 설정. 제조사마다 키가 다르고 읽기가 막혀 있을 수 있어 모르면 null */
private fun aodOn(ctx: Context): Boolean? {
    val cr = ctx.contentResolver
    val samsung = try { Settings.System.getInt(cr, "aod_mode") } catch (e: Exception) { null }
    if (samsung != null) return samsung == 1
    val aosp = try { Settings.Secure.getInt(cr, "doze_always_on") } catch (e: Exception) { null }
    return aosp?.let { it == 1 }
}

@Composable
private fun SummaryCard(r: AdviceReport, capacity: Float?) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("분석 결과 (기록 %.1f일)".format(r.days), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            InfoRow("하루 평균 소모", Fmt.mah(r.dailyMah) + (Fmt.batteryText(r.dailyMah, capacity)?.let { " ($it)" } ?: ""))
            InfoRow("하루 화면 켜짐", Fmt.duration(r.dailyScreenOnMs))
            if (r.totalSavingMahPerDay > 0f) {
                Text(
                    "추천을 따르면 하루 약 ${Fmt.mah(r.totalSavingMahPerDay)}" +
                        (Fmt.batteryPct(r.totalSavingMahPerDay, capacity)?.let { " (배터리 $it)" } ?: "") + " 절약",
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 4.dp),
                )
                if (r.dailyMah > 0f) {
                    // 하루 평균 소모 속도로 나눈 "더 쓸 수 있는 시간"
                    val extraMs = (r.totalSavingMahPerDay / (r.dailyMah / 24f) * 3_600_000f).toLong()
                    Text("같은 사용 패턴이라면 하루 약 ${Fmt.duration(extraMs)} 더 버팁니다.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("효과가 겹치는 항목이 있어 합계는 하루 소모의 절반 이하로 잡았습니다.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun AdviceCard(a: Advice, capacity: Float?) {
    val ctx = LocalContext.current
    val appName = a.pkg?.let { AppLabels.label(ctx, it) } ?: ""
    fun fill(s: String) = s.replace("%APP%", appName)
    val container = when (a.kind) {
        AdviceKind.SAVE -> MaterialTheme.colorScheme.surfaceVariant
        AdviceKind.HEALTH -> MaterialTheme.colorScheme.secondaryContainer
        AdviceKind.INFO -> MaterialTheme.colorScheme.surfaceVariant
    }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = container)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                a.pkg?.let { AppIcon(it, 28); Spacer(Modifier.width(8.dp)) }
                Text(fill(a.title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = {}, label = {
                    Text(when (a.kind) {
                        AdviceKind.SAVE -> "소모 줄이기"
                        AdviceKind.HEALTH -> "배터리 수명"
                        AdviceKind.INFO -> "참고"
                    })
                })
                a.savingMahPerDay?.let { s ->
                    AssistChip(onClick = {}, label = {
                        Text("하루 약 ${Fmt.mah(s)}" + (Fmt.batteryPct(s, capacity)?.let { " · $it" } ?: "") + " 절약",
                            fontWeight = FontWeight.Medium)
                    })
                }
            }
            Text(fill(a.evidence), style = MaterialTheme.typography.bodyMedium)
            if (a.suspects.isNotEmpty()) SuspectList(a.suspects)
            Text("방법: " + fill(a.howTo), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            a.action?.let { action ->
                OutlinedButton(onClick = { open(ctx, action) }) { Text(action.label) }
            }
        }
    }
}

/** 추천에 맞는 시스템 설정 화면 열기. 기기에 없는 화면이면 설정 첫 화면으로 */
private fun open(ctx: Context, action: AdviceAction) {
    val intent = when (action) {
        AdviceAction.DisplaySettings -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
        AdviceAction.WifiSettings -> Intent(Settings.ACTION_WIFI_SETTINGS)
        AdviceAction.BatteryUsage -> Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
        AdviceAction.BatterySettings -> Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
        is AdviceAction.AppDetails ->
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", action.pkg, null))
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        ctx.startActivity(intent)
    } catch (e: Exception) {
        try {
            ctx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }
}

/** 원인 후보 앱 목록: 이름, 근거(백그라운드 데이터·서비스 시간), 앱 정보 버튼 */
@Composable
private fun SuspectList(list: List<BgSuspect>) {
    val ctx = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("원인 후보 (백그라운드 활동이 많은 순)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        list.forEach { b ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!b.key.startsWith("#")) { AppIcon(b.key, 28); Spacer(Modifier.width(8.dp)) }
                Column(Modifier.weight(1f)) {
                    Text(BackgroundCollector.label(ctx, b.key), fontWeight = FontWeight.Medium, maxLines = 1)
                    val parts = mutableListOf<String>()
                    if (b.bgBytes > 0) parts += "백그라운드 데이터 ${Fmt.bytes(b.bgBytes)}" +
                        if (b.mobileBytes > 0) " (모바일 ${Fmt.bytes(b.mobileBytes)})" else ""
                    if (b.fgsMs > 0) parts += "서비스 ${Fmt.duration(b.fgsMs)} 실행"
                    Text(parts.joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!b.key.startsWith("#")) {
                    TextButton(onClick = { open(ctx, AdviceAction.AppDetails(b.key)) }) { Text("앱 정보") }
                }
            }
        }
    }
}
