package app.keysagain.data.progress

/** Current and longest streak of consecutive practice days. */
data class StreakState(
    val current: Int,
    val longest: Int,
    val lastPracticeEpochDay: Long?,
    val practicedToday: Boolean,
) {
    /** True when the streak is alive but today hasn't been practised yet. */
    val atRisk get() = current > 0 && !practicedToday

    companion object { val NONE = StreakState(0, 0, null, false) }
}

object Streaks {
    /** A day counts towards the streak once this much has been practised. */
    const val MIN_PRACTICE_MS_PER_DAY = 5 * 60_000L

    /**
     * [practiceDays] must be ascending and unique (epoch days that met the minimum). The streak stays
     * alive through today if yesterday was practised, so it only breaks after a full missed day.
     */
    fun compute(practiceDays: LongArray, todayEpochDay: Long): StreakState {
        if (practiceDays.isEmpty()) return StreakState.NONE
        var longest = 1
        var run = 1
        for (i in 1 until practiceDays.size) {
            run = if (practiceDays[i] == practiceDays[i - 1] + 1) run + 1 else 1
            if (run > longest) longest = run
        }
        val last = practiceDays.last()
        val current = if (last == todayEpochDay || last == todayEpochDay - 1) run else 0
        return StreakState(current, longest, last, last == todayEpochDay)
    }

    /**
     * Re-derives the current streak from a cached [state] for a later [todayEpochDay] without the full
     * history: the cached streak survives only if its last day is today or yesterday.
     */
    fun asOf(state: StreakState, todayEpochDay: Long): StreakState {
        val last = state.lastPracticeEpochDay ?: return state.copy(current = 0, practicedToday = false)
        val alive = last >= todayEpochDay - 1
        return state.copy(current = if (alive) state.current else 0, practicedToday = last == todayEpochDay)
    }
}
