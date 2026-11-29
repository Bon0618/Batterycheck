package com.batterycheck.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.batterycheck.app.analysis.Analyzer
import com.batterycheck.app.analysis.AppUsage
import com.batterycheck.app.analysis.HourBucket
import com.batterycheck.app.analysis.RangeReport
import com.batterycheck.app.data.Prefs
import com.batterycheck.app.data.SampleDb
import com.batterycheck.app.model.NetType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun ReportScreen(
    modifier: Modifier,
    day: Long,
    hour: Int?,
    onDay: (Long) -> Unit,
    onHour: (Int?) -> Unit,
    onOpenApp: (pkg: String, from: Long, to: Long) -> Unit,
) {
    val ctx = LocalContext.current
    val capacity = remember { Prefs(ctx).capacityMah }
    val isToday = day == TimeUtil.startOfDay(System.currentTimeMillis())
    val dayEnd = TimeUtil.addDays(day, 1)
    val from = if (hour == null) day else day + hour * 3_600_000L
    val to = if (hour == null) dayEnd else from + 3_600_000L

    var hours by remember { mutableStateOf<List<HourBucket>>(emptyList()) }
    var report by remember { mutableStateOf<RangeReport?>(null) }

    LaunchedEffect(day, hour) {
        while (true) {
            withContext(Dispatchers.IO) {
                val samples = SampleDb.get(ctx).query(day, dayEnd)
                hours = Analyzer.hourly(samples, day)
                report = Analyzer.report(samples, from, minOf(to, System.currentTimeMillis()))
            }
            if (!isToday) break
            delay(30_000)
        }
    }

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onDay(TimeUtil.addDays(day, -1)) }) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "이전 날")
                }
                Text(
                    Fmt.day(day) + if (isToday) " · 오늘" else "",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                IconButton(onClick = { onDay(TimeUtil.addDays(day, 1)) }, enabled = !isToday) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "다음 날")
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("시간대별 소모", fontWeight = FontWeight.Bold)
                    Legend()
                    HourlyChart(hours, hour, onSelect = onHour)
                    Text(
                        "막대를 누르면 그 시간에 어떤 앱이 배터리를 썼는지 볼 수 있습니다.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = hour == null, onClick = { onHour(null) }, label = { Text("하루 전체") })
                        if (hour != null) {
                            FilterChip(selected = true, onClick = { onHour(null) },
                                label = { Text("%02d:00 ~ %02d:00".format(hour, hour + 1)) })
                        }
                    }
                }
            }
        }
        report?.let { r ->
            item { SummaryCard(r, capacity, hour) }
            if (r.apps.isEmpty()) {
                item {
                    Text("이 시간대에는 기록이 없습니다. 측정이 켜져 있는지 확인해 주세요.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                item { Text("앱별 소모 (누르면 상세 보기)", fontWeight = FontWeight.Bold) }
                val maxMah = r.apps.first().totalMah
                items(r.apps, key = { it.pkg }) { a ->
                    AppRow(a, maxMah, r.total.total, capacity) { onOpenApp(a.pkg, r.from, r.to) }
                }
            }
        }
    }
}

@Composable
private fun SummaryCard(r: RangeReport, capacity: Float?, hour: Int?) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (hour == null) "하루 총 소모" else "%02d시 총 소모".format(hour),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.Bottom) {
                Text(Fmt.mah(r.total.total), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Fmt.batteryPct(r.total.total, capacity)?.let {
                    Spacer(Modifier.width(8.dp))
                    Text("배터리의 $it", Modifier.padding(bottom = 4.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (r.levelStart != null && r.levelEnd != null) {
                Text(
                    "잔량 ${r.levelStart.roundToInt()}% → ${r.levelEnd.roundToInt()}%" +
                        if (r.chargingMs > 0) " (충전 ${Fmt.duration(r.chargingMs)} 제외)" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider()
            BreakdownTable(r.total, capacity)
            if (r.measuredRatio < 0.99f && r.total.total > 0f) {
                Text(
                    "실측 비율 ${(r.measuredRatio * 100).roundToInt()}% — 나머지는 전력 모델 추정치입니다.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AppRow(a: AppUsage, maxMah: Float, totalMah: Float, capacity: Float?, onClick: () -> Unit) {
    val ctx = LocalContext.current
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(a.pkg)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(AppLabels.label(ctx, a.pkg), fontWeight = FontWeight.Medium, maxLines = 1)
                    Text(
                        conditionsLine(a),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(Fmt.mah(a.totalMah), fontWeight = FontWeight.Bold)
                    Text(
                        Fmt.batteryPct(a.totalMah, capacity)?.let { "배터리 $it" }
                            ?: "${(a.totalMah / totalMah.coerceAtLeast(0.001f) * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            StackedBar(a.breakdown, fraction = if (maxMah > 0f) a.totalMah / maxMah else 0f)
            Text(
                topComponentsLine(a),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    Spacer(Modifier.height(0.dp))
}

/** "1시간 5분 · CPU 23% · GPU 12% · 밝기 70% · Wi-Fi" */
fun conditionsLine(a: AppUsage): String {
    val parts = mutableListOf(Fmt.duration(a.durationMs))
    a.avgCpu?.let { parts += "CPU ${Fmt.pct(it)}" }
    a.avgGpu?.let { parts += "GPU ${Fmt.pct(it)}" }
    a.avgBrightness?.let { parts += "밝기 ${Fmt.pct(it)}" }
    val nets = a.byNetwork.filterKeys { it != NetType.NONE }.entries.sortedByDescending { it.value.durationMs }
    if (nets.isNotEmpty()) {
        parts += nets.joinToString("/") { it.key.label }
    }
    return parts.joinToString(" · ")
}

/** 비중이 큰 요소 3개를 수치와 함께: "화면 45% · CPU 30% · 기타 15%" */
fun topComponentsLine(a: AppUsage): String {
    val t = a.totalMah
    if (t <= 0f) return ""
    return com.batterycheck.app.model.Component.entries
        .sortedByDescending { a.breakdown[it] }
        .take(3)
        .joinToString(" · ") { "${it.label} ${(a.breakdown[it] / t * 100).roundToInt()}%" }
}
