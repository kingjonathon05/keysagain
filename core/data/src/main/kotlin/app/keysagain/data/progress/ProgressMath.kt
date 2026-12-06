package app.keysagain.data.progress

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Practice totals for one local day. [avgAccuracy] is 0..1 over sessions that were scored. */
data class DayTotal(val epochDay: Long, val totalMs: Long, val sessions: Int, val avgAccuracy: Double?, val xp: Int) {
    val minutes: Double get() = totalMs / 60_000.0
}

data class WeekTotal(val weekStartEpochDay: Long, val totalMs: Long, val sessions: Int, val activeDays: Int, val avgAccuracy: Double?) {
    val minutes: Double get() = totalMs / 60_000.0
}

object ProgressMath {
    fun epochDay(epochMs: Long, zone: ZoneId): Long = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate().toEpochDay()
    fun localHour(epochMs: Long, zone: ZoneId): Int = Instant.ofEpochMilli(epochMs).atZone(zone).hour

    /** Monday of the ISO week containing [epochDay] (epoch day 0 was a Thursday). */
    fun weekStart(epochDay: Long): Long = epochDay - Math.floorMod(epochDay + 3, 7L)

    /** Dense series from [fromDay] to [toDay] inclusive, zero-filled. */
    fun dense(totals: List<DayTotal>, fromDay: Long, toDay: Long): List<DayTotal> {
        if (toDay < fromDay) return emptyList()
        val byDay = totals.associateBy { it.epochDay }
        return (fromDay..toDay).map { byDay[it] ?: DayTotal(it, 0, 0, null, 0) }
    }

    fun weekly(totals: List<DayTotal>): List<WeekTotal> =
        totals.groupBy { weekStart(it.epochDay) }.toSortedMap().map { (week, days) ->
            val scored = days.filter { it.avgAccuracy != null }
            WeekTotal(
                weekStartEpochDay = week,
                totalMs = days.sumOf { it.totalMs },
                sessions = days.sumOf { it.sessions },
                activeDays = days.count { it.totalMs > 0 },
                avgAccuracy = if (scored.isEmpty()) null else scored.sumOf { it.avgAccuracy!! * it.sessions } / scored.sumOf { it.sessions },
            )
        }

    /** Trailing moving average over [window] points, skipping nulls. */
    fun movingAverage(values: List<Double?>, window: Int): List<Double?> {
        val out = ArrayList<Double?>(values.size)
        var sum = 0.0; var count = 0
        for (i in values.indices) {
            values[i]?.let { sum += it; count++ }
            if (i >= window) values[i - window]?.let { sum -= it; count-- }
            out += if (count > 0) sum / count else null
        }
        return out
    }

    /**
     * Heatmap intensity 0..4 for a day: 0 = no practice, 1 = some, 2 = half the goal, 3 = goal met, 4 = 1.5x goal.
     */
    fun intensity(totalMs: Long, goalMinutes: Int): Int {
        if (totalMs <= 0) return 0
        val goal = goalMinutes.coerceAtLeast(1) * 60_000.0
        val r = totalMs / goal
        return when {
            r >= 1.5 -> 4
            r >= 1.0 -> 3
            r >= 0.5 -> 2
            else -> 1
        }
    }

    fun date(epochDay: Long): LocalDate = LocalDate.ofEpochDay(epochDay)
}
