package app.keysagain.data.progress

import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import kotlin.math.min
import kotlin.math.roundToInt

/** Level and progress inside it. */
data class LevelInfo(val level: Int, val totalXp: Long, val xpIntoLevel: Long, val xpForNextLevel: Long) {
    val fraction: Float get() = if (xpForNextLevel <= 0) 0f else (xpIntoLevel.toFloat() / xpForNextLevel).coerceIn(0f, 1f)
    val title: String get() = XpRules.titleFor(level)
}

/**
 * XP rule set.
 *
 * Per session:
 * - 10 XP per full minute practised (capped at [MAX_MINUTES_PER_SESSION] minutes per session).
 * - Accuracy bonus: up to +50 XP (accuracy x 50) when at least 10 notes were judged.
 * - Clean-take bonus: +50 XP for accuracy >= 98 % over at least 20 notes.
 * - Review bonus: +25 XP for a REVIEW session (keeping old pieces alive matters).
 * - Placement and gate tests: +100 XP.
 * - Daily goal: +100 XP for the session that first reaches the day's goal minutes.
 * - Streak bonus: +5 XP x streak length (max 30 days) for the session that makes the day count.
 *
 * Levels: going from level L to L+1 costs 250 + 150 x (L - 1) XP, so level 2 needs 250 XP, level 3 needs
 * 650 XP in total, level 10 needs 7,650 XP.
 */
object XpRules {
    const val XP_PER_MINUTE = 10
    const val MAX_MINUTES_PER_SESSION = 90
    const val ACCURACY_BONUS_MAX = 50
    const val CLEAN_TAKE_BONUS = 50
    const val REVIEW_BONUS = 25
    const val PLACEMENT_BONUS = 100
    const val DAILY_GOAL_BONUS = 100
    const val STREAK_BONUS_PER_DAY = 5
    const val STREAK_BONUS_MAX_DAYS = 30

    fun sessionXp(session: Session, reachedDailyGoal: Boolean, streakDaysIfCounted: Int): Int {
        val minutes = min(session.durationMs / 60_000L, MAX_MINUTES_PER_SESSION.toLong()).toInt()
        var xp = minutes * XP_PER_MINUTE
        val s = session.summary
        if (s != null && s.notesExpected >= 10) {
            xp += (s.accuracy.coerceIn(0.0, 1.0) * ACCURACY_BONUS_MAX).roundToInt()
            if (s.accuracy >= 0.98 && s.notesExpected >= 20) xp += CLEAN_TAKE_BONUS
        }
        if (session.mode == SessionMode.REVIEW) xp += REVIEW_BONUS
        if (session.mode == SessionMode.PLACEMENT) xp += PLACEMENT_BONUS
        if (reachedDailyGoal) xp += DAILY_GOAL_BONUS
        if (streakDaysIfCounted > 0) xp += STREAK_BONUS_PER_DAY * min(streakDaysIfCounted, STREAK_BONUS_MAX_DAYS)
        return xp
    }

    fun costOfLevel(level: Int): Long = 250L + 150L * (level - 1)

    /** Total XP needed to reach [level] (level 1 = 0). */
    fun xpToReach(level: Int): Long {
        val n = (level - 1).toLong().coerceAtLeast(0)
        return 250L * n + 150L * n * (n - 1) / 2
    }

    fun levelFor(totalXp: Long): LevelInfo {
        val xp = totalXp.coerceAtLeast(0)
        var level = 1
        var floor = 0L
        while (true) {
            val cost = costOfLevel(level)
            if (floor + cost > xp) return LevelInfo(level, xp, xp - floor, cost)
            floor += cost
            level++
        }
    }

    fun titleFor(level: Int): String = when {
        level < 5 -> "Reawakening"
        level < 10 -> "Rebuilding"
        level < 20 -> "Reclaiming"
        else -> "Beyond"
    }
}
