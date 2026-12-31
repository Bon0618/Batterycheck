package com.batterycheck.app.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
import com.batterycheck.app.analysis.AppDetail
import com.batterycheck.app.analysis.ConditionStat
import com.batterycheck.app.analysis.Session
import com.batterycheck.app.collect.BackgroundCollector
import com.batterycheck.app.model.SCREEN_OFF_PKG
import com.batterycheck.app.data.Prefs
import com.batterycheck.app.data.SampleDb
import com.batterycheck.app.model.NetType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDetailScreen(pkg: String, from: Long, to: Long, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val capacity = remember { Prefs(ctx).capacityMah }
    var detail by remember { mutableStateOf<AppDetail?>(null) }
    var loaded by remember { mutableStateOf(false) }
    val standby = if (pkg == SCREEN_OFF_PKG) rememberStandbyState(from, to, capacity) else null

    LaunchedEffect(pkg, from, to) {
        detail = withContext(Dispatchers.IO) {
            Analyzer.detail(SampleDb.get(ctx).queryForRange(from, to), pkg, from, to, capacity)
        }
        loaded = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(AppLabels.label(ctx, pkg), maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                    }
                },
            )
        }
    ) { pad ->
        val d = detail
        if (d == null) {
            Text(if (loaded) "기록이 없습니다." else "불러오는 중…", Modifier.padding(pad).padding(16.dp))
            return@Scaffold
        }
        val u = d.usage
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AppIcon(pkg, 44)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(rangeLabel(from, to),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(Fmt.mah(u.totalMah), style = MaterialTheme.typography.headlineMedium,
                                    fontWeight = FontWeight.Bold)
                            }
                        }
                        Fmt.batteryPct(u.totalMah, capacity)?.let { InfoRow("배터리 사용", it) }
                        InfoRow("사용 시간", Fmt.duration(u.durationMs))
                        InfoRow("평균 소비 전력", "${u.avgPowerMw.roundToInt()} mW")
                        InfoRow("시간당 소모", "%.0f mAh/h".format(u.totalMah / (u.durationMs / 3_600_000f).coerceAtLeast(1e-6f)))
                        InfoRow("평균 CPU", Fmt.pct(u.avgCpu))
                        InfoRow("평균 GPU", Fmt.pct(u.avgGpu))
                        InfoRow("평균 화면 밝기",
                            Fmt.pct(u.avgBrightness) + if (u.autoBrightnessRatio > 0.5f) " (자동 밝기)" else "")
                        InfoRow("데이터 사용", "↓ ${Fmt.bytes(u.rxBytes)} · ↑ ${Fmt.bytes(u.txBytes)}")
                    }
                }
            }

            // 화면 꺼짐: 원인과 줄이는 방법을 맨 위에
            if (standby != null) standbyItems(standby, capacity)

            if (standby == null && d.insights.isNotEmpty()) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("배터리 소모 원인 분석", fontWeight = FontWeight.Bold)
                            d.insights.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
            }

            if (pkg == SCREEN_OFF_PKG) {
                item { BackgroundCard(from, to, "이 기간 백그라운드에서 활동한 앱") }
            }

            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("어디에 썼나 (구성 요소별)", fontWeight = FontWeight.Bold)
                        if (pkg == SCREEN_OFF_PKG) {
                            Text(
                                "화면이 꺼진 동안에는 CPU 사용률을 직접 잴 수 없어(재는 순간 기기가 깨어나므로), " +
                                    "측정한 총량에서 대기 기본 전력·통신 추정치를 뺀 나머지를 '시스템/기타'로 표시합니다. " +
                                    "이 부분이 크면 백그라운드 작업이 많았다는 뜻입니다.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        StackedBar(u.breakdown, height = 12)
                        BreakdownTable(u.breakdown, capacity)
                    }
                }
            }

            val nets = u.byNetwork.entries.sortedByDescending { it.value.durationMs }
            if (nets.isNotEmpty()) {
                item {
                    ConditionCard(
                        title = "네트워크 종류별",
                        rows = nets.map { it.key.label to it.value },
                    )
                }
            }
            if (d.byBrightness.isNotEmpty()) {
                item {
                    ConditionCard(
                        title = "화면 밝기별",
                        rows = d.byBrightness.map { "밝기 ${it.first.label}" to it.second },
                    )
                }
            }

            item { Text("사용 기록 (${d.sessions.size}회)", fontWeight = FontWeight.Bold) }
            items(d.sessions, key = { it.start }) { s -> SessionCard(s, capacity, expandable = pkg == SCREEN_OFF_PKG) }
        }
    }
}

@Composable
private fun ConditionCard(title: String, rows: List<Pair<String, ConditionStat>>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            Row {
                Text("조건", Modifier.weight(1.3f), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("시간", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("소모", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("시간당", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider()
            rows.forEach { (label, st) ->
                Column {
                    Row {
                        Text(label, Modifier.weight(1.3f), style = MaterialTheme.typography.bodyMedium)
                        Text(Fmt.duration(st.durationMs), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Text(Fmt.mah(st.mah), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium)
                        Text("%.0f mAh/h".format(st.mahPerHour), Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    StackedBar(st.breakdown, height = 6, modifier = Modifier.padding(top = 4.dp))
                }
            }
            Text(
                "시간당 소모가 클수록 그 조건에서 배터리가 빨리 닳았다는 뜻입니다.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SessionCard(s: Session, capacity: Float?, expandable: Boolean = false) {
    var expanded by remember { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth().then(if (expandable) Modifier.clickable { expanded = !expanded } else Modifier)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${Fmt.time(s.start)} ~ ${Fmt.time(s.end)}", fontWeight = FontWeight.Medium)
                    Text(Fmt.duration(s.durationMs), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(Fmt.mah(s.totalMah), fontWeight = FontWeight.Bold)
                    Fmt.batteryText(s.totalMah, capacity)?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            StackedBar(s.breakdown)
            val c = listOfNotNull(
                s.avgCpu?.let { "CPU ${Fmt.pct(it)}" },
                s.avgGpu?.let { "GPU ${Fmt.pct(it)}" },
                s.avgBrightness?.let { "밝기 ${Fmt.pct(it)}" },
                s.byNetwork.keys.filter { it != NetType.NONE }.takeIf { it.isNotEmpty() }
                    ?.joinToString("/") { it.label } ?: NetType.NONE.label,
                "잔량 ${s.levelStart.roundToInt()}→${s.levelEnd.roundToInt()}%",
            )
            Text(c.joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            val t = s.totalMah
            if (t > 0f) {
                Text(
                    com.batterycheck.app.model.Component.entries.joinToString("  ") {
                        "${it.label} ${Fmt.mah(s.breakdown[it])}"
                    },
                                        style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expandable) {
                if (expanded) {
                    BackgroundList(s.start, s.end)
                } else {
                    Text("눌러서 이 시간에 백그라운드로 활동한 앱 보기", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

/** "11월 28일 (토) 하루 전체", "11월 28일 (토) 19:00 ~ 20:00", "11/23 ~ 11/29" */
private fun rangeLabel(from: Long, to: Long): String {
    val day = 86_400_000L
    return when {
        to - from <= day && Fmt.day(from) == Fmt.day(to - 1) ->
            if (to - from >= 23 * 3_600_000L) "${Fmt.day(from)} 하루 전체" else "${Fmt.day(from)} ${Fmt.time(from)} ~ ${Fmt.time(to)}"
        else -> "${Fmt.day(from)} ${Fmt.time(from)} ~ ${Fmt.day(to)} ${Fmt.time(to)}"
    }
}

/** 화면 꺼진 기간에 백그라운드로 활동한 앱 카드 */
@Composable
private fun BackgroundCard(from: Long, to: Long, title: String) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            BackgroundList(from, to)
        }
    }
}

@Composable
private fun BackgroundList(from: Long, to: Long) {
    val ctx = LocalContext.current
    var result by remember(from, to) { mutableStateOf<BackgroundCollector.Result?>(null) }
    LaunchedEffect(from, to) {
        result = withContext(Dispatchers.IO) { BackgroundCollector.collect(ctx, from, to) }
    }
    val r = result
    if (r == null) {
        Text("시스템 기록 확인 중…", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    if (!r.networkOk && !r.fgsOk) {
        Text("시스템 기록을 읽을 수 없습니다. 사용 정보 접근 권한을 확인해 주세요.", style = MaterialTheme.typography.bodySmall)
        return
    }
    if (r.suspects.isEmpty()) {
        Text("눈에 띄는 백그라운드 통신이나 실행 중인 서비스가 없었습니다. " +
            "소모가 컸다면 모뎀 대기(약한 신호), 항상 켜진 화면(AOD), 블루투스·위치 등 시스템 쪽일 가능성이 큽니다.",
            style = MaterialTheme.typography.bodySmall)
    }
    r.suspects.forEach { b ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!b.key.startsWith("#")) { AppIcon(b.key, 28); Spacer(Modifier.width(8.dp)) }
            Column(Modifier.weight(1f)) {
                Text(BackgroundCollector.label(ctx, b.key), fontWeight = FontWeight.Medium, maxLines = 1)
                val parts = mutableListOf<String>()
                if (b.bgBytes > 0) parts += "백그라운드 데이터 ${Fmt.bytes(b.bgBytes)}" +
                    if (b.mobileBytes > 0) " (모바일 ${Fmt.bytes(b.mobileBytes)})" else ""
                if (b.fgsMs > 0) parts += "백그라운드 서비스 ${Fmt.duration(b.fgsMs)} 실행"
                Text(parts.joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Text(
        "이 목록은 백그라운드 통신량과 서비스 실행 기록으로 원인 앱을 추정합니다(앱별 CPU 사용은 '상세 분석'에서 확인). " +
            "통신 통계는 시스템이 약 2시간 단위로 모으므로 앞뒤 시간이 일부 섞일 수 있습니다.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
