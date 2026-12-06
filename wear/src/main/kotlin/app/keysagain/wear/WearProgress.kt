package app.keysagain.wear

import android.content.Context
import com.google.android.gms.wearable.DataMap

/**
 * Mirror of the phone's `app.keysagain.data.wear.WearContract` (the watch doesn't depend on :core:data).
 * Change both together.
 */
object WearKeys {
    const val PATH_PROGRESS = "/keysagain/progress"
    const val KEY_STREAK = "streak"
    const val KEY_LONGEST = "longest"
    const val KEY_LAST_DAY = "lastPracticeEpochDay"
    const val KEY_TODAY_DAY = "todayEpochDay"
    const val KEY_TODAY_MIN = "todayMinutes"
    const val KEY_GOAL_MIN = "goalMinutes"
    const val KEY_WEEK_MIN = "weekMinutes"
    const val KEY_LEVEL = "level"
    const val KEY_UPDATED = "updatedEpochMs"
}

/** Progress as last published by the phone. */
data class PhoneProgress(
    val streak: Int,
    val longest: Int,
    val lastPracticeEpochDay: Long?,
    val publishedForEpochDay: Long,
    val todayMinutes: Int,
    val goalMinutes: Int,
    val weekMinutes: Int,
    val level: Int,
    val updatedEpochMs: Long,
) {
    companion object {
        fun from(map: DataMap) = PhoneProgress(
            streak = map.getInt(WearKeys.KEY_STREAK),
            longest = map.getInt(WearKeys.KEY_LONGEST),
            lastPracticeEpochDay = map.getLong(WearKeys.KEY_LAST_DAY, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE },
            publishedForEpochDay = map.getLong(WearKeys.KEY_TODAY_DAY),
            todayMinutes = map.getInt(WearKeys.KEY_TODAY_MIN),
            goalMinutes = map.getInt(WearKeys.KEY_GOAL_MIN, 15),
            weekMinutes = map.getInt(WearKeys.KEY_WEEK_MIN),
            level = map.getInt(WearKeys.KEY_LEVEL, 1),
            updatedEpochMs = map.getLong(WearKeys.KEY_UPDATED),
        )
    }
}

/** What the tile shows, re-derived for the watch's own "today" so it stays right if the phone was last seen yesterday. */
data class TileState(val streak: Int, val todayMinutes: Int, val goalMinutes: Int, val practicedToday: Boolean, val atRisk: Boolean) {
    val goalFraction: Float get() = (todayMinutes.toFloat() / goalMinutes.coerceAtLeast(1)).coerceIn(0f, 1f)

    companion object {
        val EMPTY = TileState(0, 0, 15, practicedToday = false, atRisk = false)

        fun of(p: PhoneProgress?, todayEpochDay: Long): TileState {
            if (p == null) return EMPTY
            val last = p.lastPracticeEpochDay
            val alive = last != null && last >= todayEpochDay - 1
            val streak = if (alive) p.streak else 0
            val minutes = if (p.publishedForEpochDay == todayEpochDay) p.todayMinutes else 0
            val practiced = last == todayEpochDay
            return TileState(streak, minutes, p.goalMinutes, practiced, atRisk = streak > 0 && !practiced)
        }
    }
}

/** Last received progress, kept in SharedPreferences so the tile renders instantly. */
class ProgressCache(context: Context) {
    private val prefs = context.getSharedPreferences("keysagain_progress", Context.MODE_PRIVATE)

    fun read(): PhoneProgress? {
        if (!prefs.contains(WearKeys.KEY_UPDATED)) return null
        return PhoneProgress(
            streak = prefs.getInt(WearKeys.KEY_STREAK, 0),
            longest = prefs.getInt(WearKeys.KEY_LONGEST, 0),
            lastPracticeEpochDay = prefs.getLong(WearKeys.KEY_LAST_DAY, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE },
            publishedForEpochDay = prefs.getLong(WearKeys.KEY_TODAY_DAY, 0),
            todayMinutes = prefs.getInt(WearKeys.KEY_TODAY_MIN, 0),
            goalMinutes = prefs.getInt(WearKeys.KEY_GOAL_MIN, 15),
            weekMinutes = prefs.getInt(WearKeys.KEY_WEEK_MIN, 0),
            level = prefs.getInt(WearKeys.KEY_LEVEL, 1),
            updatedEpochMs = prefs.getLong(WearKeys.KEY_UPDATED, 0),
        )
    }

    fun write(p: PhoneProgress) {
        prefs.edit()
            .putInt(WearKeys.KEY_STREAK, p.streak)
            .putInt(WearKeys.KEY_LONGEST, p.longest)
            .putLong(WearKeys.KEY_LAST_DAY, p.lastPracticeEpochDay ?: Long.MIN_VALUE)
            .putLong(WearKeys.KEY_TODAY_DAY, p.publishedForEpochDay)
            .putInt(WearKeys.KEY_TODAY_MIN, p.todayMinutes)
            .putInt(WearKeys.KEY_GOAL_MIN, p.goalMinutes)
            .putInt(WearKeys.KEY_WEEK_MIN, p.weekMinutes)
            .putInt(WearKeys.KEY_LEVEL, p.level)
            .putLong(WearKeys.KEY_UPDATED, p.updatedEpochMs)
            .apply()
    }
}
