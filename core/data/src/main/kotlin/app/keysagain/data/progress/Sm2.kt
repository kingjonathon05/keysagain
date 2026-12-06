package app.keysagain.data.progress

import app.keysagain.model.ReviewItem
import app.keysagain.model.ReviewKind
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * SM-2 spaced repetition (Wozniak, 1987) with grades 0..5.
 *
 * - grade < 3: the item lapsed. Repetitions restart, the next review is tomorrow, ease is unchanged.
 * - grade >= 3: interval goes 1 day, 6 days, then previous interval x ease. Ease is then adjusted by
 *   `EF' = EF + (0.1 - (5 - q) * (0.08 + (5 - q) * 0.02))`, floored at [MIN_EASE].
 */
object Sm2 {
    const val MIN_EASE = 1.3
    const val DEFAULT_EASE = 2.5
    const val PASS_GRADE = 3

    fun review(item: ReviewItem, grade: Int, todayEpochDay: Long): ReviewItem {
        val q = grade.coerceIn(0, 5)
        if (q < PASS_GRADE) {
            return item.copy(repetitions = 0, intervalDays = 1.0, dueEpochDay = todayEpochDay + 1)
        }
        val interval = when (item.repetitions) {
            0 -> 1.0
            1 -> 6.0
            else -> (item.intervalDays * item.ease).coerceAtLeast(1.0)
        }
        val ease = nextEase(item.ease, q)
        return item.copy(
            repetitions = item.repetitions + 1,
            intervalDays = interval,
            ease = ease,
            dueEpochDay = todayEpochDay + ceil(interval - 1e-9).toLong().coerceAtLeast(1),
        )
    }

    fun nextEase(ease: Double, grade: Int): Double {
        val d = 5 - grade.coerceIn(0, 5)
        return max(MIN_EASE, ease + (0.1 - d * (0.08 + d * 0.02)))
    }

    /** Maps a 0..100 performance score to an SM-2 grade. */
    fun gradeFromScore(score: Double): Int = when {
        score >= 95 -> 5
        score >= 85 -> 4
        score >= 70 -> 3
        score >= 50 -> 2
        score >= 25 -> 1
        else -> 0
    }

    /** Stable review-item id for a reference. */
    fun itemId(kind: ReviewKind, refId: String) = "${kind.name.lowercase()}:$refId"

    /** A fresh item that has never been reviewed; due [todayEpochDay]. */
    fun newItem(kind: ReviewKind, refId: String, title: String, todayEpochDay: Long) = ReviewItem(
        id = itemId(kind, refId), kind = kind, refId = refId, title = title,
        intervalDays = 0.0, ease = DEFAULT_EASE, dueEpochDay = todayEpochDay, repetitions = 0,
    )

    /** Days until due (negative = overdue). */
    fun daysUntilDue(item: ReviewItem, todayEpochDay: Long): Long = item.dueEpochDay - todayEpochDay

    /** Rough memory-strength estimate 0..1 for UI (1 = just reviewed, falls as the due date passes). */
    fun retention(item: ReviewItem, todayEpochDay: Long): Double {
        if (item.repetitions == 0) return 0.0
        val interval = item.intervalDays.coerceAtLeast(1.0)
        val elapsed = (todayEpochDay - (item.dueEpochDay - interval.roundToInt())).coerceAtLeast(0)
        // Ebbinghaus-style decay normalised so retention is 0.9 on the due day.
        return Math.pow(0.9, elapsed / interval).coerceIn(0.0, 1.0)
    }
}
