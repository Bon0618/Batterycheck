package com.batterycheck.app.analysis

import java.util.Calendar
import kotlin.math.max
import kotlin.math.min

/** 리포트 기간 종류 */
enum class PeriodType(val label: String) {
    SINCE_CHARGE("충전 이후"),
    DAY("일간"),
    WEEK("주간"),
    MONTH("월간"),
}

/** 그래프 막대 하나가 나타내는 구간 */
data class ChartBucket(
    val start: Long,
    val end: Long,
    /** 막대를 선택했을 때 보여 줄 이름 (예: "19:00 ~ 20:00", "11월 28일 (토)") */
    val label: String,
    /** x축 눈금 글자. null 이면 표시하지 않음 */
    val tick: String?,
)

data class Period(
    val type: PeriodType,
    val start: Long,
    val end: Long,
    val title: String,
    val buckets: List<ChartBucket>,
    /** 지금 시각이 포함된 기간인지 (자동 새로고침 여부) */
    val isCurrent: Boolean,
    val canNext: Boolean,
)

/** 마지막 충전 이후 구간 정보 (DB 에서 계산) */
data class ChargeWindow(
    /** 충전기를 뺀 시각. 충전 기록이 없으면 첫 기록 시각 */
    val start: Long,
    val end: Long,
    /** 실제 충전 기록이 있는지 */
    val hasCharge: Boolean,
    /** 지금 충전 중인지 — 이 경우 직전 방전 구간을 보여 준다 */
    val chargingNow: Boolean,
)

object Periods {

    private const val HOUR = 3_600_000L
    private val DOW = arrayOf("일", "월", "화", "수", "목", "금", "토")

    private fun cal(ts: Long) = Calendar.getInstance().apply { timeInMillis = ts }

    fun startOfDay(ts: Long): Long = cal(ts).apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun addDays(ts: Long, n: Int): Long = cal(ts).apply { add(Calendar.DAY_OF_MONTH, n) }.timeInMillis

    /** 월요일 0시 */
    fun startOfWeek(ts: Long): Long {
        val d = startOfDay(ts)
        val mondayIndex = (cal(d).get(Calendar.DAY_OF_WEEK) + 5) % 7 // 월=0 … 일=6
        return addDays(d, -mondayIndex)
    }

    fun startOfMonth(ts: Long): Long = cal(startOfDay(ts)).apply { set(Calendar.DAY_OF_MONTH, 1) }.timeInMillis

    /** [ts] 가 속한 기간의 시작 시각 */
    fun normalize(type: PeriodType, ts: Long): Long = when (type) {
        PeriodType.DAY -> startOfDay(ts)
        PeriodType.WEEK -> startOfWeek(ts)
        PeriodType.MONTH -> startOfMonth(ts)
        PeriodType.SINCE_CHARGE -> ts
    }

    /** 이전/다음 기간으로 이동 */
    fun shift(type: PeriodType, anchor: Long, delta: Int): Long = when (type) {
        PeriodType.DAY -> addDays(anchor, delta)
        PeriodType.WEEK -> addDays(anchor, 7 * delta)
        PeriodType.MONTH -> cal(anchor).apply { add(Calendar.MONTH, delta) }.timeInMillis
        PeriodType.SINCE_CHARGE -> anchor
    }

    fun day(anchor: Long, now: Long): Period {
        val s = startOfDay(anchor)
        val e = addDays(s, 1)
        val buckets = (0 until 24).map { h ->
            ChartBucket(
                start = s + h * HOUR, end = s + (h + 1) * HOUR,
                label = "%02d:00 ~ %02d:00".format(h, h + 1),
                tick = if (h % 6 == 0) "${h}시" else null,
            )
        }
        val today = s == startOfDay(now)
        return Period(PeriodType.DAY, s, e, dayLabel(s) + if (today) " · 오늘" else "", buckets, today, !today)
    }

    fun week(anchor: Long, now: Long): Period {
        val s = startOfWeek(anchor)
        val e = addDays(s, 7)
        val buckets = (0 until 7).map { i ->
            val d = addDays(s, i)
            val c = cal(d)
            ChartBucket(d, addDays(d, 1), dayLabel(d), "${c.get(Calendar.DAY_OF_MONTH)}(${DOW[c.get(Calendar.DAY_OF_WEEK) - 1]})")
        }
        val current = now in s until e
        val last = addDays(e, -1)
        val title = "${md(s)} ~ ${md(last)}" + if (current) " · 이번 주" else ""
        return Period(PeriodType.WEEK, s, e, title, buckets, current, now >= e)
    }

    fun month(anchor: Long, now: Long): Period {
        val s = startOfMonth(anchor)
        val c = cal(s)
        val days = c.getActualMaximum(Calendar.DAY_OF_MONTH)
        val e = addDays(s, days)
        val buckets = (0 until days).map { i ->
            val d = addDays(s, i)
            val dom = i + 1
            ChartBucket(d, addDays(d, 1), dayLabel(d), if (dom == 1 || dom % 7 == 1) "${dom}일" else null)
        }
        val current = now in s until e
        val title = "${c.get(Calendar.YEAR)}년 ${c.get(Calendar.MONTH) + 1}월" + if (current) " · 이번 달" else ""
        return Period(PeriodType.MONTH, s, e, title, buckets, current, now >= e)
    }

    /**
     * 마지막 충전 이후. 길이에 따라 막대 하나의 크기를 1·2·3·6·12·24시간 중에서 골라
     * 막대가 36개를 넘지 않게 한다.
     */
    fun sinceCharge(w: ChargeWindow, now: Long): Period {
        val start = w.start
        val end = max(w.end, start + 1)
        val span = end - start
        val step = listOf(1, 2, 3, 6, 12, 24).map { it * HOUR }.firstOrNull { span / it < 36 } ?: (24 * HOUR)
        var b = if (step >= 24 * HOUR) startOfDay(start) else startOfHourAligned(start, step)
        val buckets = mutableListOf<ChartBucket>()
        var prevDay = -1
        while (b < end) {
            val bs = max(b, start)
            val be = min(b + step, end)
            val c = cal(b)
            val dayOfMonth = c.get(Calendar.DAY_OF_MONTH)
            val hour = c.get(Calendar.HOUR_OF_DAY)
            val tick = if (dayOfMonth != prevDay) "${dayOfMonth}일 ${hour}시" else "${hour}시"
            prevDay = dayOfMonth
            val label = "${md(bs)} ${hm(bs)} ~ ${hm(be)}"
            buckets += ChartBucket(bs, be, label, tick)
            b += step
        }
        // 눈금은 5개 정도만
        val stride = max(1, (buckets.size + 4) / 5)
        val thinned = buckets.mapIndexed { i, x -> if (i % stride == 0) x else x.copy(tick = null) }
        val title = when {
            !w.hasCharge -> "기록 시작 이후 (충전 기록 없음)"
            w.chargingNow -> "직전 방전 구간 (지금 충전 중)"
            else -> "마지막 충전 이후"
        }
        return Period(PeriodType.SINCE_CHARGE, start, end, title, thinned, isCurrent = !w.chargingNow, canNext = false)
    }

    private fun startOfHourAligned(ts: Long, step: Long): Long {
        val c = cal(ts).apply { set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val stepH = (step / HOUR).toInt()
        c.set(Calendar.HOUR_OF_DAY, c.get(Calendar.HOUR_OF_DAY) / stepH * stepH)
        return c.timeInMillis
    }

    fun dayLabel(ts: Long): String {
        val c = cal(ts)
        return "${c.get(Calendar.MONTH) + 1}월 ${c.get(Calendar.DAY_OF_MONTH)}일 (${DOW[c.get(Calendar.DAY_OF_WEEK) - 1]})"
    }

    private fun md(ts: Long): String {
        val c = cal(ts)
        return "${c.get(Calendar.MONTH) + 1}/${c.get(Calendar.DAY_OF_MONTH)}"
    }

    fun hm(ts: Long): String {
        val c = cal(ts)
        return "%02d:%02d".format(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }
}
