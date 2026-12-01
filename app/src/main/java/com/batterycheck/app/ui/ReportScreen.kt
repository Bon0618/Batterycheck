package com.batterycheck.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.batterycheck.app.analysis.Analyzer
import com.batterycheck.app.analysis.AppUsage
import com.batterycheck.app.analysis.Breakdown
import com.batterycheck.app.analysis.ChargeWindow
import com.batterycheck.app.analysis.Period
import com.batterycheck.app.analysis.PeriodType
import com.batterycheck.app.analysis.Periods
import com.batterycheck.app.analysis.RangeReport
import com.batterycheck.app.data.Prefs
import com.batterycheck.app.data.SampleDb
import com.batterycheck.app.model.Component
import com.batterycheck.app.model.NetType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** 리포트 화면이 보여 줄 데이터 묶음 */
private data class ReportData(
    val period: Period,
    val bars: List<Breakdown>,
    val report: RangeReport,
    val window: ChargeWindow?,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportScreen(
    modifier: Modifier,
    type: PeriodType,
    anchor: Long,
    selected: Int?,
    onType: (PeriodType) -> Unit,
    onAnchor: (Long) -> Unit,
    onSelect: (Int?) -> Unit,
    onOpenApp: (pkg: String, from: Long, to: Long) -> Unit,
) {
    val ctx = LocalContext.current
    val capacity = remember { Prefs(ctx).capacityMah }
    var data by remember { mutableStateOf<ReportData?>(null) }
    var empty by remember { mutableStateOf(false) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(type, anchor, selected) {
        // 지금이 포함된 기간이면 화면이 보이는 동안만 30초마다 새로고침
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val loaded = withContext(Dispatchers.IO) { load(ctx, type, anchor, selected) }
                data = loaded
                empty = loaded == null
                if (loaded == null || !loaded.period.isCurrent) break
                delay(30_000)
            }
        }
    }

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                PeriodType.entries.forEachIndexed { i, t ->
                    SegmentedButton(
                        selected = type == t,
                        onClick = { onType(t) },
                        shape = SegmentedButtonDefaults.itemShape(i, PeriodType.entries.size),
                        label = { Text(t.label, maxLines = 1) },
                    )
                }
            }
        }

        val d = data
        if (d == null) {
            item {
                Text(
                    if (empty) "아직 기록이 없습니다. 실시간 탭에서 측정을 시작해 주세요." else "불러오는 중…",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@LazyColumn
        }
        val p = d.period
        val r = d.report
        val sel = selected?.let { p.buckets.getOrNull(it) }

        item {
            if (type == PeriodType.SINCE_CHARGE) {
                Column(Modifier.padding(horizontal = 4.dp)) {
                    Text(p.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "${Periods.dayLabel(p.start)} ${Periods.hm(p.start)} ~ " +
                            if (p.isCurrent) "지금" else "${Periods.dayLabel(p.end)} ${Periods.hm(p.end)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onAnchor(Periods.shift(type, p.start, -1)) }) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "이전")
                    }
                    Text(
                        p.title,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    IconButton(onClick = { onAnchor(Periods.shift(type, p.start, 1)) }, enabled = p.canNext) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "다음")
                    }
                }
            }
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        when (type) {
                            PeriodType.DAY -> "시간대별 소모"
                            PeriodType.WEEK, PeriodType.MONTH -> "날짜별 소모"
                            PeriodType.SINCE_CHARGE -> "충전 이후 시간대별 소모"
                        },
                        fontWeight = FontWeight.Bold,
                    )
                    Legend()
                    UsageBarChart(
                        values = d.bars,
                        ticks = p.buckets.map { it.tick },
                        labels = p.buckets.map { it.label },
                        selected = selected,
                        onSelect = onSelect,
                    )
                    Text(
                        "막대를 누르면 그 " + (if (type == PeriodType.WEEK || type == PeriodType.MONTH) "날" else "시간") +
                            "에 어떤 앱이 배터리를 썼는지 볼 수 있습니다.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = sel == null, onClick = { onSelect(null) }, label = { Text("전체 기간") })
                        if (sel != null) {
                            FilterChip(selected = true, onClick = { onSelect(null) }, label = { Text(sel.label, maxLines = 1) })
                        }
                    }
                }
            }
        }

        item { SummaryCard(d, sel?.label, capacity) }

        if (r.apps.isEmpty()) {
            item {
                Text("이 기간에는 기록이 없습니다. 측정이 켜져 있는지 확인해 주세요.",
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

private fun load(ctx: android.content.Context, type: PeriodType, anchor: Long, selected: Int?): ReportData? {
    val db = SampleDb.get(ctx)
    val now = System.currentTimeMillis()
    var window: ChargeWindow? = null
    val period = when (type) {
        PeriodType.SINCE_CHARGE -> {
            window = db.chargeWindow(now) ?: return null
            Periods.sinceCharge(window, now)
        }
        PeriodType.DAY -> Periods.day(anchor, now)
        PeriodType.WEEK -> Periods.week(anchor, now)
        PeriodType.MONTH -> Periods.month(anchor, now)
    }
    val samples = db.queryForRange(period.start, period.end)
    val bars = Analyzer.buckets(samples, period.buckets)
    val sel = selected?.let { period.buckets.getOrNull(it) }
    val from = sel?.start ?: period.start
    val to = minOf(sel?.end ?: period.end, maxOf(now, from + 1))
    return ReportData(period, bars, Analyzer.report(samples, from, to), window)
}

@Composable
private fun SummaryCard(d: ReportData, selectedLabel: String?, capacity: Float?) {
    val r = d.report
    val type = d.period.type
    val dischargeMs = r.apps.sumOf { it.durationMs }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                selectedLabel?.let { "$it 소모" } ?: when (type) {
                    PeriodType.SINCE_CHARGE -> "충전 이후 총 소모"
                    PeriodType.DAY -> "하루 총 소모"
                    PeriodType.WEEK -> "주간 총 소모"
                    PeriodType.MONTH -> "월간 총 소모"
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.Bottom) {
                Text(Fmt.mah(r.total.total), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Fmt.batteryText(r.total.total, capacity)?.let {
                    Spacer(Modifier.width(8.dp))
                    Text(it, Modifier.padding(bottom = 4.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            summaryLines(d, selectedLabel != null, dischargeMs, capacity).forEach {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

/** 기간 종류에 맞는 요약 문장들 */
private fun summaryLines(d: ReportData, hasSelection: Boolean, dischargeMs: Long, capacity: Float?): List<String> {
    val r = d.report
    val out = mutableListOf<String>()
    val type = d.period.type
    val showLevel = hasSelection || type == PeriodType.DAY || type == PeriodType.SINCE_CHARGE
    if (showLevel && r.levelStart != null && r.levelEnd != null) {
        out += "잔량 ${r.levelStart.roundToInt()}% → ${r.levelEnd.roundToInt()}%" +
            if (r.chargingMs > 0) " (충전 ${Fmt.duration(r.chargingMs)} 제외)" else ""
    }
    // 교차 검증: 배터리 전하량 카운터(연료 게이지)가 실제로 줄어든 양
    val total = r.total.total
    val counter = r.counterMah
    if (counter != null && counter > 0f && total > 0f) {
        out += "전하량 카운터 기준 ${Fmt.mah(counter)}" + (Fmt.batteryText(counter, capacity)?.let { " ($it)" } ?: "")
        val diff = (total - counter) / counter
        if (kotlin.math.abs(diff) >= 0.1f) {
            out += "센서 합계와 %+.0f%% 차이 — 설정 > 진단 로그에서 원인을 확인할 수 있습니다.".format(diff * 100)
        }
    }
    if (!hasSelection && (type == PeriodType.SINCE_CHARGE || type == PeriodType.DAY) && capacity != null) {
        out += "배터리 % 환산 기준 용량 ${capacity.roundToInt()} mAh"
    }
    if (hasSelection) return out

    when (type) {
        PeriodType.SINCE_CHARGE -> {
            val w = d.window
            out += "사용 시간 ${Fmt.duration(dischargeMs)}"
            val start = r.levelStart
            val end = r.levelEnd
            if (start != null && end != null && start > end && dischargeMs > 10 * 60_000L) {
                val perHour = (start - end) / (dischargeMs / 3_600_000f)
                out += "평균 소모 속도 시간당 %.1f%%".format(perHour)
                if (w != null && !w.chargingNow && perHour > 0f) {
                    val leftMs = (end / perHour * 3_600_000f).toLong()
                    out += "이 속도라면 약 ${Fmt.duration(leftMs)} 더 사용할 수 있습니다."
                }
            }
            if (w?.chargingNow == true) out += "지금은 충전 중이라, 직전에 배터리를 쓴 구간을 보여 줍니다."
        }
        PeriodType.WEEK, PeriodType.MONTH -> {
            val days = d.bars.count { it.total > 0f }
            if (days > 0) {
                val avg = r.total.total / days
                out += "기록된 ${days}일 기준 하루 평균 ${Fmt.mah(avg)}" +
                    (Fmt.batteryText(avg, capacity)?.let { " ($it)" } ?: "")
            }
            if (r.chargingMs > 0) out += "충전 중 시간 ${Fmt.duration(r.chargingMs)}은 제외했습니다."
        }
        PeriodType.DAY -> Unit
    }
    return out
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
                        Fmt.batteryText(a.totalMah, capacity)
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
    return Component.entries
        .sortedByDescending { a.breakdown[it] }
        .take(3)
        .joinToString(" · ") { "${it.label} ${(a.breakdown[it] / t * 100).roundToInt()}%" }
}
