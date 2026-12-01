package com.batterycheck.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.batterycheck.app.data.AppLog
import com.batterycheck.app.data.DataTransfer
import com.batterycheck.app.data.Maintenance
import com.batterycheck.app.data.Prefs
import com.batterycheck.app.data.SampleDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(modifier: Modifier, onOpenLogs: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val scope = rememberCoroutineScope()
    var interval by remember { mutableIntStateOf(prefs.intervalSec) }
    var retention by remember { mutableIntStateOf(prefs.retentionDays) }
    var capText by remember { mutableStateOf(prefs.manualCapacityMah.takeIf { it > 0 }?.toString() ?: "") }
    var confirmClear by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var transferMsg by remember { mutableStateOf<String?>(null) }
    var storage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(transferMsg, message) {
        storage = withContext(Dispatchers.IO) {
            val db = SampleDb.get(ctx)
            val (raw, rolled) = db.rowCounts()
            "현재 사용 중: ${Maintenance.kb(db.fileBytes())} (10초 단위 원본 ${raw}행 + 15분 요약 ${rolled}행). " +
                "원본은 ${Maintenance.RAW_DAYS}일 뒤 15분 단위로 합쳐져 공간을 적게 씁니다."
        }
    }
    var busy by remember { mutableStateOf(false) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            transferMsg = "내보내는 중…"
            transferMsg = withContext(Dispatchers.IO) {
                try {
                    val n = DataTransfer.export(ctx, uri) { p -> transferMsg = "내보내는 중… ${p}개" }
                    "${n}개 구간을 내보냈습니다."
                } catch (e: Exception) {
                    AppLog.e(ctx, "data", "내보내기 실패", e)
                    "내보내기 실패: ${e.message}"
                }
            }
            busy = false
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            transferMsg = "가져오는 중…"
            transferMsg = withContext(Dispatchers.IO) {
                try {
                    val r = DataTransfer.import(ctx, uri) { p -> transferMsg = "가져오는 중… ${p}행" }
                    "가져오기 완료: ${r.inserted}개 추가, 이미 있던 ${r.skipped}개 건너뜀" +
                        if (r.invalid > 0) ", 형식 오류 ${r.invalid}행" else ""
                } catch (e: Exception) {
                    AppLog.e(ctx, "data", "가져오기 실패", e)
                    "가져오기 실패: ${e.message}"
                }
            }
            busy = false
        }
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("설정", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("측정 간격", fontWeight = FontWeight.Bold)
                Text("짧을수록 정확하지만 측정 자체도 배터리를 조금 사용합니다. 화면이 꺼지면 기기가 잠들어 자동으로 길어지고, 그 구간은 전하량 변화로 계산합니다.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(5, 10, 30, 60).forEach { s ->
                        FilterChip(selected = interval == s, onClick = { interval = s; prefs.intervalSec = s },
                            label = { Text("${s}초") })
                    }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("배터리 용량", fontWeight = FontWeight.Bold)
                Text(
                    "소모량을 배터리 %로 환산할 때 사용합니다. 자동 추정값: " +
                        (prefs.estimatedCapacityMah.takeIf { it > 0f }?.let { "${it.roundToInt()} mAh" } ?: "아직 없음") +
                        " (노후화 반영된 실제 용량)",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = capText,
                    onValueChange = { v ->
                        capText = v.filter { it.isDigit() }.take(5)
                        prefs.manualCapacityMah = capText.toIntOrNull() ?: 0
                    },
                    label = { Text("직접 입력 (mAh, 비우면 자동)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("데이터 보관", fontWeight = FontWeight.Bold)
                Text("월간 리포트를 보려면 35일 이상을 권장합니다. (10초 간격 기준 하루 약 1.3MB)",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(14, 35, 62).forEach { d ->
                        FilterChip(selected = retention == d, onClick = { retention = d; prefs.retentionDays = d },
                            label = { Text("${d}일") })
                    }
                }
                OutlinedButton(onClick = { confirmClear = true }) { Text("기록 모두 삭제") }
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("데이터 내보내기 / 가져오기", fontWeight = FontWeight.Bold)
                Text("측정 기록 전체를 CSV 파일로 저장하거나, 저장해 둔 파일을 다시 불러옵니다. " +
                    "앱을 다시 설치하거나 폰을 바꿀 때 쓰세요. 이미 있는 기록은 중복으로 들어가지 않습니다.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !busy, onClick = {
                        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.ROOT).format(java.util.Date())
                        exportLauncher.launch("batterycheck-$stamp.csv")
                    }) { Text("내보내기") }
                    OutlinedButton(enabled = !busy, onClick = {
                        importLauncher.launch(arrayOf("text/*", "application/octet-stream", "*/*"))
                    }) { Text("가져오기") }
                }
                transferMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                storage?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("진단 로그", fontWeight = FontWeight.Bold)
                Text("측정값이 이상해 보일 때 원인을 확인하기 위한 기록입니다. 화면에서 보고 클립보드로 복사할 수 있습니다.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = onOpenLogs) { Text("진단 로그 보기") }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("측정 원리", fontWeight = FontWeight.Bold)
                listOf(
                    "실제 소모량: 배터리 전류 센서(mA)를 측정 간격마다 읽어 시간과 곱합니다. 화면이 꺼져 잠든 구간은 배터리 전하량 변화로 계산합니다.",
                    "보정: 배터리 전하량 카운터가 30mAh 줄 때마다 전류 적분값과 비교해 보정계수를 갱신합니다. 리포트에는 전하량 기준 값도 함께 표시합니다.",
                    "배터리 %: 소모량(mAh)을 배터리 용량으로 나눈 값입니다. 화면 잔량 %는 제조사 표시 방식(완충 직후 100% 유지 등) 때문에 실제 전하량과 조금 다를 수 있습니다.",
                    "원인 배분: CPU 클럭/사용률, GPU 사용률, 화면 밝기, 네트워크 종류·통신량으로 전력 모델을 계산해, 실측 소모량을 CPU·GPU·화면·네트워크·기타로 나눕니다.",
                    "앱 구분: 사용 정보 접근 권한으로 화면에 떠 있는 앱을 알아내 그 시간의 소모를 해당 앱에 기록합니다. 화면이 꺼진 동안은 '화면 꺼짐(대기·백그라운드)'로 모읍니다.",
                    "충전 중인 구간은 소모량에서 제외합니다.",
                    "한계: 안드로이드는 일반 앱에 앱별 CPU/GPU 사용량을 공개하지 않습니다. 따라서 기기 전체 값을 화면에 떠 있는 앱에 귀속시키며, 백그라운드 앱의 소모는 그 시간의 포그라운드 앱 또는 '화면 꺼짐'에 포함됩니다. 구성 요소 비율은 추정치입니다.",
                ).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("기록 삭제") },
            text = { Text("지금까지 측정한 모든 기록을 삭제할까요? 되돌릴 수 없습니다.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        withContext(Dispatchers.IO) { SampleDb.get(ctx).clear() }
                        message = "삭제했습니다."
                    }
                }) { Text("삭제") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("취소") } },
        )
    }
}
