package app.keysagain.progress.ui

import app.keysagain.data.progress.DayTotal
import app.keysagain.data.progress.ProgressMath
import app.keysagain.model.SkillAxis
import app.keysagain.model.SkillSnapshot
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** One heatmap cell. [level] 0..4; [inFuture] cells after today are drawn empty. */
data class HeatCell(val epochDay: Long, val totalMs: Long, val level: Int, val inFuture: Boolean)

/** Weeks as columns (oldest first), Monday..Sunday rows. Always [weeks] x 7 cells. */
data class HeatmapGrid(val weeks: Int, val cells: List<HeatCell>, val monthLabels: List<Pair<Int, String>>) {
    fun cell(week: Int, dayOfWeek: Int): HeatCell = cells[week * 7 + dayOfWeek]
}

/** Points for a trend chart: x = days since [startDay] (or weeks), y values, plus labels. */
data class TrendSeries(val x: List<Int>, val y: List<Double>, val startDay: Long, val stepDays: Int) {
    val isEmpty get() = x.isEmpty()
}

object ProgressUiModel {
    fun heatmap(totals: List<DayTotal>, today: Long, weeks: Int, goalMinutes: Int, locale: Locale = Locale.getDefault()): HeatmapGrid {
        val lastWeekStart = ProgressMath.weekStart(today)
        val first = lastWeekStart - (weeks - 1) * 7L
        val byDay = HashMap<Long, Long>(totals.size * 2)
        for (t in totals) byDay[t.epochDay] = t.totalMs
        val cells = ArrayList<HeatCell>(weeks * 7)
        val months = ArrayList<Pair<Int, String>>()
        var lastMonth = -1
        for (w in 0 until weeks) {
            for (d in 0 until 7) {
                val day = first + w * 7L + d
                val ms = byDay[day] ?: 0L
                cells += HeatCell(day, ms, ProgressMath.intensity(ms, goalMinutes), day > today)
            }
            val month = LocalDate.ofEpochDay(first + w * 7L).monthValue
            if (month != lastMonth) {
                months += w to LocalDate.ofEpochDay(first + w * 7L).month.getDisplayName(TextStyle.SHORT, locale)
                lastMonth = month
            }
        }
        return HeatmapGrid(weeks, cells, months)
    }

    /** Daily minutes over [days] days ending today (zero-filled). */
    fun dailyMinutes(totals: List<DayTotal>, today: Long, days: Int): TrendSeries {
        val from = today - days + 1
        val dense = ProgressMath.dense(totals, from, today)
        return TrendSeries(dense.indices.toList(), dense.map { it.minutes }, from, 1)
    }

    /** Weekly minutes over the last [weeks] weeks. */
    fun weeklyMinutes(totals: List<DayTotal>, today: Long, weeks: Int): TrendSeries {
        val start = ProgressMath.weekStart(today) - (weeks - 1) * 7L
        val weekly = ProgressMath.weekly(ProgressMath.dense(totals, start, today))
        return TrendSeries(weekly.indices.toList(), weekly.map { it.minutes }, start, 7)
    }

    /** Daily accuracy (percent) for days with scored sessions, plus a 7-day moving average. */
    fun accuracy(totals: List<DayTotal>, today: Long, days: Int): Pair<TrendSeries, TrendSeries> {
        val from = today - days + 1
        val dense = ProgressMath.dense(totals, from, today)
        val raw = dense.map { it.avgAccuracy?.times(100) }
        val avg = ProgressMath.movingAverage(raw, 7)
        val xs = ArrayList<Int>(); val ys = ArrayList<Double>()
        val ax = ArrayList<Int>(); val ay = ArrayList<Double>()
        for (i in dense.indices) {
            raw[i]?.let { xs += i; ys += it }
            avg[i]?.let { ax += i; ay += it }
        }
        return TrendSeries(xs, ys, from, 1) to TrendSeries(ax, ay, from, 1)
    }

    fun dayLabel(startDay: Long, x: Int, stepDays: Int, locale: Locale = Locale.getDefault()): String {
        val d = LocalDate.ofEpochDay(startDay + x.toLong() * stepDays)
        return "${d.dayOfMonth} ${d.month.getDisplayName(TextStyle.SHORT, locale)}"
    }

    /** Skill values in axis order for drawing (missing axes = 0). */
    fun radarValues(snapshot: SkillSnapshot?): FloatArray {
        val out = FloatArray(SkillAxis.entries.size)
        if (snapshot != null) for (a in SkillAxis.entries) out[a.ordinal] = ((snapshot.scores[a] ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
        return out
    }

    fun axisLabel(axis: SkillAxis): String = when (axis) {
        SkillAxis.TREBLE_READING -> "Treble"
        SkillAxis.BASS_READING -> "Bass"
        SkillAxis.RHYTHM -> "Rhythm"
        SkillAxis.TECHNIQUE -> "Technique"
        SkillAxis.HARMONY -> "Harmony"
        SkillAxis.EAR -> "Ear"
        SkillAxis.HAND_INDEPENDENCE -> "Hands"
        SkillAxis.REPERTOIRE -> "Repertoire"
    }

    fun formatMinutes(ms: Long): String {
        val m = ms / 60_000
        return if (m < 60) "$m min" else "${m / 60} h ${m % 60} min"
    }

    fun relativeDue(dueEpochDay: Long, today: Long): String {
        val d = dueEpochDay - today
        return when {
            d < -1 -> "Overdue by ${-d} days"
            d == -1L -> "Overdue since yesterday"
            d == 0L -> "Due today"
            d == 1L -> "Due tomorrow"
            d < 14 -> "Due in $d days"
            d < 60 -> "Due in ${d / 7} weeks"
            else -> "Due in ${d / 30} months"
        }
    }
}
