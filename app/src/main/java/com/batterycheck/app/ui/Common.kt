package com.batterycheck.app.ui

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.LruCache
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import com.batterycheck.app.model.Component
import com.batterycheck.app.model.NetType
import com.batterycheck.app.model.SCREEN_OFF_PKG
import com.batterycheck.app.model.UNKNOWN_PKG
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

@Composable
fun BatteryTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/**
 * 구성 요소 색상. 검증된 범주형 팔레트의 1~4번 슬롯(파랑·주황·청록·노랑) + 회색(기타).
 * 라이트/다크 모드는 각각의 표면에 맞춰 따로 고른 단계.
 * 일부 색은 밝은 배경 대비가 3:1 미만이라, 모든 차트 옆에 이름과 수치를 함께 표시한다.
 */
object ChartColors {
    private val light = mapOf(
        Component.CPU to Color(0xFF257DE0),
        Component.GPU to Color(0xFFF47230),
        Component.DISPLAY to Color(0xFF00B894),
        Component.NETWORK to Color(0xFFF2A600),
        Component.OTHER to Color(0xFF9E9E9E),
    )
    private val dark = mapOf(
        Component.CPU to Color(0xFF338CED),
        Component.GPU to Color(0xFFE76624),
        Component.DISPLAY to Color(0xFF00A888),
        Component.NETWORK to Color(0xFFD28E05),
        Component.OTHER to Color(0xFF6B6B6B),
    )

    @Composable
    fun of(c: Component): Color = (if (isSystemInDarkTheme()) dark else light).getValue(c)
}

object Fmt {
    fun mah(v: Float): String = when {
        v >= 100f -> "${v.roundToInt()} mAh"
        v >= 10f -> "%.1f mAh".format(v)
        else -> "%.2f mAh".format(v)
    }

    /** 배터리 용량 대비 % (짧은 형태). 100%를 넘으면 "완충 3.4회" */
    fun batteryPct(mah: Float, capacity: Float?): String? =
        capacity?.takeIf { it > 0f }?.let {
            val pct = mah / it * 100f
            if (pct < 100f) "%.1f%%".format(pct) else "완충 %.1f회".format(pct / 100f)
        }

    /** 문장용: "배터리 12.3%" 또는 (주간·월간처럼 100%를 넘으면) "완충 3.4회 분량" */
    fun batteryText(mah: Float, capacity: Float?): String? =
        capacity?.takeIf { it > 0f }?.let {
            val pct = mah / it * 100f
            if (pct < 100f) "배터리 %.1f%%".format(pct) else "완충 %.1f회 분량".format(pct / 100f)
        }

    fun pct(v: Float?): String = v?.let { "${(it * 100).roundToInt()}%" } ?: "-"

    fun duration(ms: Long): String {
        val totalMin = ms / 60_000
        val h = totalMin / 60
        val m = totalMin % 60
        return when {
            h > 0 -> "${h}시간 ${m}분"
            totalMin > 0 -> "${m}분"
            else -> "${ms / 1000}초"
        }
    }

    fun bytes(b: Long): String = when {
        b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toFloat())
        b >= 1L shl 20 -> "%.1f MB".format(b / (1L shl 20).toFloat())
        b >= 1L shl 10 -> "%.0f KB".format(b / (1L shl 10).toFloat())
        else -> "$b B"
    }

    fun time(ts: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ts }
        return "%02d:%02d".format(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }

    fun day(ts: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ts }
        val dow = arrayOf("일", "월", "화", "수", "목", "금", "토")[c.get(Calendar.DAY_OF_WEEK) - 1]
        return "${c.get(Calendar.MONTH) + 1}월 ${c.get(Calendar.DAY_OF_MONTH)}일 ($dow)"
    }

    fun net(t: NetType): String = t.label
}

object TimeUtil {
    fun startOfDay(ts: Long): Long = Calendar.getInstance().apply {
        timeInMillis = ts
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun addDays(dayStart: Long, n: Int): Long = Calendar.getInstance().apply {
        timeInMillis = dayStart
        add(Calendar.DAY_OF_MONTH, n)
    }.timeInMillis
}

/** 패키지 이름 → 앱 이름/아이콘 (캐시) */
object AppLabels {
    private val labels = ConcurrentHashMap<String, String>()

    /** 아이콘은 96×96 비트맵(약 36KB)이라 최근 48개만 메모리에 둔다 */
    private val icons = object : LruCache<String, Any>(48) {}
    private val NONE = Any()

    fun label(ctx: Context, pkg: String): String = labels.getOrPut(pkg) {
        when (pkg) {
            SCREEN_OFF_PKG -> "화면 꺼짐 (대기·백그라운드)"
            UNKNOWN_PKG -> "알 수 없는 앱"
            else -> try {
                val pm = ctx.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (e: PackageManager.NameNotFoundException) {
                pkg
            }
        }
    }

    fun icon(ctx: Context, pkg: String): ImageBitmap? {
        val v = icons.get(pkg) ?: run {
            val loaded: Any = if (pkg.startsWith("#")) NONE else try {
                ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap()
            } catch (e: Exception) {
                NONE
            }
            icons.put(pkg, loaded)
            loaded
        }
        return v as? ImageBitmap
    }
}
