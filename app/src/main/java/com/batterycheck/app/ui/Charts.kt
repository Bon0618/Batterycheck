package com.batterycheck.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.batterycheck.app.analysis.Breakdown
import com.batterycheck.app.model.Component
import kotlin.math.roundToInt

/** 범례: 색 점 + 이름 (텍스트는 항상 기본 글자색) */
@Composable
fun Legend(modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Component.entries.forEach { c ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(ChartColors.of(c)))
                Spacer(Modifier.width(4.dp))
                Text(c.label, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * 가로 누적 막대. 막대 길이 = [fraction] (최대값 대비), 내부는 구성 요소 비율.
 * 세그먼트 사이에는 2dp 간격.
 */
@Composable
fun StackedBar(b: Breakdown, fraction: Float = 1f, height: Int = 8, modifier: Modifier = Modifier) {
    val total = b.total
    val colors = Component.entries.associateWith { ChartColors.of(it) }
    Canvas(modifier.fillMaxWidth().height(height.dp)) {
        if (total <= 0f) return@Canvas
        val gap = 2.dp.toPx()
        val r = 4.dp.toPx()
        val fullW = size.width * fraction.coerceIn(0.02f, 1f)
        val parts = Component.entries.filter { b[it] > 0f && b[it] / total * fullW >= 1f }
        val usable = fullW - gap * (parts.size - 1).coerceAtLeast(0)
        var x = 0f
        parts.forEachIndexed { i, c ->
            val w = (b[c] / total * usable).coerceAtLeast(1f)
            roundedSegment(colors.getValue(c), x, 0f, w, size.height, r, first = i == 0, last = i == parts.lastIndex)
            x += w + gap
        }
    }
}

/** 첫/마지막 세그먼트의 바깥쪽 끝만 둥글게 */
private fun DrawScope.roundedSegment(
    color: androidx.compose.ui.graphics.Color,
    x: Float, y: Float, w: Float, h: Float, r: Float, first: Boolean, last: Boolean,
) {
    val rr = minOf(r, w / 2, h / 2)
    val path = Path().apply {
        addRoundRect(
            androidx.compose.ui.geometry.RoundRect(
                left = x, top = y, right = x + w, bottom = y + h,
                topLeftCornerRadius = if (first) CornerRadius(rr) else CornerRadius.Zero,
                bottomLeftCornerRadius = if (first) CornerRadius(rr) else CornerRadius.Zero,
                topRightCornerRadius = if (last) CornerRadius(rr) else CornerRadius.Zero,
                bottomRightCornerRadius = if (last) CornerRadius(rr) else CornerRadius.Zero,
            )
        )
    }
    drawPath(path, color)
}

/**
 * 세로 누적 막대 그래프 (시간대별·일별 공용). 막대를 탭하면 그 구간을 선택하고, 다시 탭하면 해제.
 * 위쪽 끝만 둥글고 아래는 기준선에 붙는다. 세그먼트 사이 2dp 간격.
 */
@Composable
fun UsageBarChart(
    values: List<Breakdown>,
    ticks: List<String?>,
    labels: List<String>,
    selected: Int?,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val maxV = (values.maxOfOrNull { it.total } ?: 0f).coerceAtLeast(1f)
    val colors = Component.entries.associateWith { ChartColors.of(it) }
    val grid = MaterialTheme.colorScheme.outlineVariant
    val axis = MaterialTheme.colorScheme.outline
    val sel = MaterialTheme.colorScheme.primary
    val tickStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val measurer = rememberTextMeasurer()
    val desc = values.mapIndexed { i, v -> "${labels.getOrElse(i) { "" }} ${Fmt.mah(v.total)}" }
        .filterIndexed { i, _ -> values[i].total > 0f }.joinToString(", ")

    Column(modifier) {
        Text(Fmt.mah(maxV), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(180.dp)
                .semantics { contentDescription = "배터리 소모 그래프: $desc" }
                .pointerInput(values.size, selected) {
                    detectTapGestures { p ->
                        if (values.isEmpty()) return@detectTapGestures
                        val slot = size.width / values.size.toFloat()
                        val i = (p.x / slot).toInt().coerceIn(0, values.lastIndex)
                        onSelect(if (selected == i) null else i)
                    }
                }
        ) {
            if (values.isEmpty()) return@Canvas
            val tickH = 18.dp.toPx()
            val plotH = size.height - tickH
            val slot = size.width / values.size
            val barW = (slot * 0.62f).coerceAtMost(28.dp.toPx())
            val gap = 2.dp.toPx()
            val r = 4.dp.toPx()
            listOf(0f, 0.5f).forEach { f ->
                val y = plotH * f
                drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            }
            values.forEachIndexed { i, v ->
                val x = i * slot + (slot - barW) / 2
                if (selected == i) {
                    drawRoundRect(sel.copy(alpha = 0.12f), Offset(i * slot, 0f), Size(slot, plotH),
                        CornerRadius(4.dp.toPx()))
                }
                val dim = selected != null && selected != i
                val parts = Component.entries.filter { v[it] / maxV * plotH >= 1f }
                var yBottom = plotH
                parts.forEachIndexed { pi, c ->
                    val segH = v[c] / maxV * (plotH - gap * (parts.size - 1))
                    val top = yBottom - segH
                    val isTop = pi == parts.lastIndex
                    val col = colors.getValue(c).let { if (dim) it.copy(alpha = 0.35f) else it }
                    val rr = if (isTop) minOf(r, barW / 2, segH) else 0f
                    val path = Path().apply {
                        addRoundRect(
                            androidx.compose.ui.geometry.RoundRect(
                                x, top, x + barW, yBottom,
                                topLeftCornerRadius = CornerRadius(rr), topRightCornerRadius = CornerRadius(rr),
                                bottomLeftCornerRadius = CornerRadius.Zero, bottomRightCornerRadius = CornerRadius.Zero,
                            )
                        )
                    }
                    drawPath(path, col)
                    yBottom = top - gap
                }
                ticks.getOrNull(i)?.let { t ->
                    val layout = measurer.measure(t, tickStyle)
                    val tx = (i * slot + slot / 2 - layout.size.width / 2f)
                        .coerceIn(0f, (size.width - layout.size.width).coerceAtLeast(0f))
                    drawText(layout, topLeft = Offset(tx, plotH + 3.dp.toPx()))
                }
            }
            drawLine(axis, Offset(0f, plotH), Offset(size.width, plotH), strokeWidth = 1.dp.toPx())
        }
    }
}

/** 구성 요소별 표: 색 점, 이름, mAh, 비율, 막대 — 색만으로 구분하지 않도록 수치를 함께 표시 */
@Composable
fun BreakdownTable(b: Breakdown, capacity: Float?) {
    val total = b.total
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Component.entries.forEach { c ->
            val v = b[c]
            val share = if (total > 0f) v / total else 0f
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(ChartColors.of(c)))
                Spacer(Modifier.width(8.dp))
                Text(c.label, Modifier.width(80.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                Box(Modifier.weight(1f)) {
                    Box(
                        Modifier.fillMaxWidth(share.coerceIn(0.005f, 1f)).height(8.dp)
                            .clip(RoundedCornerShape(4.dp)).background(ChartColors.of(c))
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.width(124.dp)) {
                    Text(Fmt.mah(v), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                        maxLines = 1)
                    Text(
                        "비중 ${(share * 100).roundToInt()}%" + (Fmt.batteryPct(v, capacity)?.let { " · $it" } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
fun AppIcon(pkg: String, sizeDp: Int = 36) {
    val ctx = LocalContext.current
    val bmp = AppLabels.icon(ctx, pkg)
    if (bmp != null) {
        Image(bmp, contentDescription = null, modifier = Modifier.size(sizeDp.dp))
    } else {
        Box(
            Modifier.size(sizeDp.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (pkg.startsWith("#screen")) "OFF" else "?", style = MaterialTheme.typography.labelSmall)
        }
    }
}
