package com.batterycheck.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.batterycheck.app.analysis.Analyzer
import com.batterycheck.app.analysis.StandbyDiagnosis
import com.batterycheck.app.analysis.StandbyResult
import com.batterycheck.app.analysis.WakeReport
import com.batterycheck.app.collect.BackgroundCollector
import com.batterycheck.app.collect.BatteryStatsReader
import com.batterycheck.app.collect.DeviceSettings
import com.batterycheck.app.collect.ShizukuShell
import com.batterycheck.app.data.SampleDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import kotlin.math.roundToInt

private const val SHIZUKU_REQUEST = 71

/** 화면 꺼짐 분석 화면의 상태. 목록을 스크롤해도 유지되도록 화면 수준에서 만든다 */
class StandbyState {
    var estimate by mutableStateOf<StandbyResult?>(null)

    /** DUMP 권한이 있거나 사용자가 분석을 요청함 */
    var wanted by mutableStateOf(false)
    var shizuku by mutableStateOf(ShizukuShell.State.UNAVAILABLE)
    var busy by mutableStateOf(false)
    var report by mutableStateOf<WakeReport?>(null)
    var message by mutableStateOf<String?>(null)
    var reload by mutableIntStateOf(0)

    var grant: () -> Unit = {}
    var requestShizuku: () -> Unit = {}
    var recheck: () -> Unit = {}
}

@Composable
fun rememberStandbyState(from: Long, to: Long, capacity: Float?): StandbyState {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember(from, to) { StandbyState() }

    // 1) 추가 권한 없이 하는 추정
    LaunchedEffect(state) {
        state.estimate = withContext(Dispatchers.IO) { estimate(ctx, from, to, capacity) }
    }

    fun refresh() {
        state.shizuku = ShizukuShell.state()
        if (BatteryStatsReader.hasDumpPermission(ctx)) state.wanted = true
    }
    state.recheck = { refresh(); state.reload++ }
    state.grant = {
        if (!state.busy) scope.launch {
            state.busy = true
            val granted = withContext(Dispatchers.IO) { BatteryStatsReader.grantDump(ctx) }
            state.message = if (granted) null else "권한을 저장하지 못해 이번에만 Shizuku 로 읽습니다."
            state.busy = false
            state.wanted = true
            state.reload++
        }
    }
    state.requestShizuku = {
        try {
            Shizuku.requestPermission(SHIZUKU_REQUEST)
        } catch (e: Exception) {
            state.message = "Shizuku 에 연결하지 못했습니다. Shizuku 앱을 확인해 주세요."
        }
    }

    // Shizuku 앱에 다녀오면 상태를 다시 확인
    LifecycleResumeEffect(state) {
        refresh()
        onPauseOrDispose { }
    }
    DisposableEffect(state) {
        val onPermission = Shizuku.OnRequestPermissionResultListener { code, result ->
            if (code == SHIZUKU_REQUEST) {
                state.shizuku = ShizukuShell.state()
                if (result == PackageManager.PERMISSION_GRANTED) state.grant()
                else state.message = "Shizuku 사용이 허용되지 않았습니다. Shizuku 앱에서 '배터리 체크'를 허용해 주세요."
            }
        }
        val onBinder = Shizuku.OnBinderReceivedListener { state.shizuku = ShizukuShell.state() }
        Shizuku.addRequestPermissionResultListener(onPermission)
        Shizuku.addBinderReceivedListenerSticky(onBinder)
        onDispose {
            Shizuku.removeRequestPermissionResultListener(onPermission)
            Shizuku.removeBinderReceivedListener(onBinder)
        }
    }

    // 2) 시스템 기록을 읽는 상세 분석
    LaunchedEffect(state, state.wanted, state.reload) {
        if (!state.wanted) return@LaunchedEffect
        state.busy = true
        when (val r = withContext(Dispatchers.IO) { BatteryStatsReader.analyze(ctx) }) {
            is BatteryStatsReader.Outcome.Ok -> state.report = r.report
            is BatteryStatsReader.Outcome.Failed -> {
                state.report = null
                state.message = "시스템 기록을 읽지 못했습니다 (${r.reason})."
            }
            BatteryStatsReader.Outcome.NoAccess -> {
                state.report = null
                state.wanted = false
            }
        }
        state.busy = false
    }
    return state
}

private fun estimate(ctx: Context, from: Long, to: Long, capacity: Float?): StandbyResult? {
    val samples = SampleDb.get(ctx).queryForRange(from, to).mapNotNull { Analyzer.clip(it, from, to)?.first }
    val suspects = try {
        BackgroundCollector.collect(ctx, from, to).suspects
    } catch (e: Exception) {
        emptyList()
    }
    val settings = DeviceSettings.standby(ctx, suspects.map { it.key }.filter { !it.startsWith("#") })
    return StandbyDiagnosis.diagnose(samples, capacity, settings, suspects)
}

/** 화면 꺼짐 상세 화면에 들어가는 '원인과 줄이는 방법' 항목들 */
fun LazyListScope.standbyItems(state: StandbyState, capacity: Float?) {
    val estimate = state.estimate
    item(key = "standby_summary") { SummaryCard(estimate, capacity) }
    if (estimate != null) items(estimate.items, key = { it.id }) { AdviceCard(it, capacity) }
    item(key = "wake_header") { DeepCard(state, capacity) }
    val report = state.report
    if (report != null) items(report.items, key = { it.id }) { AdviceCard(it, capacity) }
}

@Composable
private fun SummaryCard(r: StandbyResult?, capacity: Float?) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("왜 닳았고, 어떻게 줄이나", fontWeight = FontWeight.Bold)
            if (r == null) {
                Note("분석 중…")
                return@Column
            }
            val s = r.summary
            InfoRow("화면 꺼진 시간", Fmt.duration(s.durationMs))
            InfoRow("그동안 소모", Fmt.mah(s.mah) + (Fmt.batteryPct(s.mah, capacity)?.let { " ($it)" } ?: ""))
            s.pctPerHour?.let { InfoRow("시간당", "%.1f%% (보통 0.3~0.8%%)".format(it)) }
            InfoRow("CPU가 깨어 있던 시간", s.awakeRatio?.let { "${(it * 100).roundToInt()}%" } ?: "기록 부족")
            InfoRow("그동안 통신량", Fmt.bytes(s.bytes))
            if (s.awakeRatio == null) Note("'CPU가 깨어 있던 시간'은 1.7.0 설치 이후의 기록부터 30분 이상 쌓이면 표시됩니다.")
            Note("아래는 측정 기록과 기기 설정으로 추정한 원인입니다.")
        }
    }
}

@Composable
private fun DeepCard(state: StandbyState, capacity: Float?) {
    val ctx = LocalContext.current
    Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("상세 분석: 누가 폰을 깨웠나", fontWeight = FontWeight.Bold)
            state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            val r = state.report
            when {
                state.busy -> Note("시스템 기록을 읽는 중… (몇 초 걸립니다)")
                r != null -> {
                    if (r.startClockMs > 0) InfoRow("기록 시작", "${Fmt.day(r.startClockMs)} ${Fmt.time(r.startClockMs)}")
                    InfoRow("화면 꺼진 시간", Fmt.duration(r.screenOffMs))
                    r.screenOffMah?.let {
                        InfoRow("그동안 소모(시스템 기준)", Fmt.mah(it) + (Fmt.batteryPct(it, capacity)?.let { p -> " ($p)" } ?: ""))
                    }
                    r.awakeRatio?.let { InfoRow("CPU가 깨어 있던 시간", "${(it * 100).roundToInt()}%") }
                    r.deepDozeRatio?.let { InfoRow("깊은 절전(도즈) 시간", "${(it * 100).roundToInt()}%") }
                    Note("이 부분은 위에서 고른 기간이 아니라, 시스템이 통계를 새로 시작한 때(보통 마지막 충전) 이후 전체입니다.")
                    OutlinedButton(onClick = { state.recheck() }) { Text("새로고침") }
                }
                state.wanted -> OutlinedButton(onClick = { state.message = null; state.recheck() }) { Text("다시 시도") }
                else -> Access(state, ctx)
            }
        }
    }
}

/** 권한이 없을 때: 왜 필요한지와 받는 방법 */
@Composable
private fun Access(state: StandbyState, ctx: Context) {
    Text(
        "어떤 앱이 폰을 깨웠는지(wake lock·알람·CPU 시간)는 시스템 배터리 기록에만 있습니다. " +
            "'덤프(DUMP)' 권한을 한 번 주면 이 앱이 그 기록을 읽어 분석합니다. 재부팅해도 유지됩니다.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Note("DUMP 는 시스템 진단 정보를 읽는 권한입니다. 이 앱은 배터리 통계만 읽으며, 인터넷 권한이 없어 밖으로 보낼 수 없습니다.")
    when (state.shizuku) {
        ShizukuShell.State.READY -> Button(onClick = { state.message = null; state.grant() }) { Text("Shizuku로 권한 주고 분석하기") }
        ShizukuShell.State.NEEDS_PERMISSION ->
            Button(onClick = { state.message = null; state.requestShizuku() }) { Text("Shizuku 사용 허용하기") }
        ShizukuShell.State.UNAVAILABLE -> {
            Text("Shizuku 앱에서 서비스를 시작한 뒤 이 화면으로 돌아와 주세요.", style = MaterialTheme.typography.bodyMedium)
            val command = "adb shell pm grant ${ctx.packageName} ${BatteryStatsReader.DUMP_PERMISSION}"
            Note("PC가 있다면 아래 명령으로도 줄 수 있습니다.")
            SelectionContainer {
                Text(command, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
            OutlinedButton(onClick = {
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("adb", command))
            }) { Text("명령 복사") }
            OutlinedButton(onClick = { state.recheck() }) { Text("다시 확인") }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
