package app.keysagain.coach.digest

import app.keysagain.coach.analysis.Finding
import app.keysagain.model.DailyPlan
import app.keysagain.model.Lesson
import app.keysagain.model.ReviewItem
import app.keysagain.model.Session
import app.keysagain.model.SkillAxis
import app.keysagain.model.SkillSnapshot
import app.keysagain.model.UserProfile

/**
 * Everything the coach knows about the player at one moment, loaded once from the repositories.
 * Pure data: the local planner, the prompt digest and the weekly report all derive from it, which keeps
 * them testable without Android or a database.
 */
data class CoachContext(
    val today: Long,
    val profile: UserProfile,
    /** Recent sessions (about four weeks), newest first. */
    val sessions: List<Session>,
    /** Titles of pieces referenced by sessions, reviews, lessons. */
    val pieceTitles: Map<String, String>,
    /** Due review items, most overdue first. */
    val due: List<ReviewItem>,
    /** First lesson of the current stage not yet passed (null when the curriculum isn't available). */
    val currentLesson: Lesson?,
    val upcomingLessons: List<Lesson>,
    /** Findings from the most recent analysed sessions, strongest first. */
    val tendencies: List<PieceFinding>,
    val skillHistory: List<SkillSnapshot>,
    /** Exercise generator ids available; null when the generator isn't bound (assume the standard set). */
    val generators: Set<String>?,
    /** Yesterday's plan, to carry unfinished blocks forward. */
    val yesterdayPlan: DailyPlan?,
) {
    /** Current skill radar (profile first, latest snapshot as fallback), 0..100. */
    val skills: Map<SkillAxis, Double>
        get() = profile.skills.ifEmpty { skillHistory.maxByOrNull { it.epochDay }?.scores.orEmpty() }

    fun skill(axis: SkillAxis): Double = skills[axis] ?: 50.0

    /** Consecutive days with practice ending today (or yesterday, so the streak isn't "lost" before practising). */
    fun streakDays(dayOf: (Long) -> Long): Int {
        val days = sessions.mapTo(HashSet()) { dayOf(it.startEpochMs) }
        var d = if (today in days) today else today - 1
        var n = 0
        while (d in days) { n++; d-- }
        return n
    }

    /** Ids the planner or Claude may legitimately reference in a plan block. */
    val knownRefs: Set<String>
        get() = buildSet {
            addAll(pieceTitles.keys)
            due.forEach { add(it.id) }
            currentLesson?.let { add(it.id) }
            upcomingLessons.forEach { add(it.id) }
        }
}

data class PieceFinding(val finding: Finding, val pieceId: String?, val sessionId: String, val daysAgo: Int)
