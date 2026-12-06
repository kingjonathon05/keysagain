package app.keysagain.coach.report

import app.keysagain.coach.analysis.MistakePhrasing
import app.keysagain.coach.digest.CoachContext
import app.keysagain.model.SessionMode
import app.keysagain.model.SkillAxis
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

@Serializable
data class WeeklyStats(
    val weekStart: String,
    val weekEnd: String,
    val daysPractised: Int,
    val sessions: Int,
    val minutes: Int,
    val avgScore: Int? = null,
    val prevDays: Int,
    val prevMinutes: Int,
    val prevAvgScore: Int? = null,
    val best: BestSession? = null,
    val pieces: List<PieceWeek> = emptyList(),
    /** Minutes per activity. */
    val activity: Map<String, Int> = emptyMap(),
    val skillChange: Map<String, Int> = emptyMap(),
    val reviewsDue: Int = 0,
    val tendencies: List<String> = emptyList(),
)

@Serializable
data class BestSession(val what: String, val score: Int, val day: String)

@Serializable
data class PieceWeek(val title: String, val sessions: Int, val firstScore: Int? = null, val lastScore: Int? = null)

object WeeklyReport {
    private val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())

    fun compute(ctx: CoachContext, weekStartEpochDay: Long, zone: ZoneId): WeeklyStats {
        val dayOf = { ms: Long -> Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay() }
        val weekEnd = weekStartEpochDay + 6
        val week = ctx.sessions.filter { dayOf(it.startEpochMs) in weekStartEpochDay..weekEnd }.sortedBy { it.startEpochMs }
        val prev = ctx.sessions.filter { dayOf(it.startEpochMs) in (weekStartEpochDay - 7) until weekStartEpochDay }
        fun avg(l: List<app.keysagain.model.Session>) = l.mapNotNull { it.overallScore }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        fun minutes(l: List<app.keysagain.model.Session>) = ((l.sumOf { it.durationMs } + 30_000) / 60_000).toInt()

        val best = week.filter { it.overallScore != null }.maxByOrNull { it.overallScore!! }?.let { s ->
            BestSession(s.pieceId?.let { ctx.pieceTitles[it] } ?: modeLabel(s.mode), s.overallScore!!.roundToInt(), LocalDate.ofEpochDay(dayOf(s.startEpochMs)).format(dayFmt))
        }
        val pieces = week.filter { it.pieceId != null }.groupBy { it.pieceId!! }.map { (id, l) ->
            val scored = l.filter { it.overallScore != null }
            PieceWeek(ctx.pieceTitles[id] ?: id, l.size, scored.firstOrNull()?.overallScore?.roundToInt(), scored.lastOrNull()?.overallScore?.roundToInt())
        }.sortedByDescending { it.sessions }
        val activity = week.groupBy { modeLabel(it.mode) }.mapValues { (_, l) -> minutes(l) }.filterValues { it > 0 }

        val endSnap = ctx.skillHistory.filter { it.epochDay <= weekEnd }.maxByOrNull { it.epochDay }
        val startSnap = ctx.skillHistory.filter { it.epochDay < weekStartEpochDay }.maxByOrNull { it.epochDay }
        val skillChange = if (endSnap != null && startSnap != null) {
            SkillAxis.entries.mapNotNull { a ->
                val e = endSnap.scores[a]; val s = startSnap.scores[a]
                if (e != null && s != null && (e - s).roundToInt() != 0) a.name.lowercase() to (e - s).roundToInt() else null
            }.toMap()
        } else emptyMap()

        return WeeklyStats(
            weekStart = LocalDate.ofEpochDay(weekStartEpochDay).toString(),
            weekEnd = LocalDate.ofEpochDay(weekEnd).toString(),
            daysPractised = week.mapTo(HashSet()) { dayOf(it.startEpochMs) }.size,
            sessions = week.size,
            minutes = minutes(week),
            avgScore = avg(week),
            prevDays = prev.mapTo(HashSet()) { dayOf(it.startEpochMs) }.size,
            prevMinutes = minutes(prev),
            prevAvgScore = avg(prev),
            best = best,
            pieces = pieces.take(5),
            activity = activity,
            skillChange = skillChange,
            reviewsDue = ctx.due.size,
            tendencies = ctx.tendencies.take(3).map { MistakePhrasing.digestLine(it.finding, it.pieceId?.let { id -> ctx.pieceTitles[id] }) }.distinct(),
        )
    }

    /** Offline report text with the same structure the prompt asks Claude for. */
    fun localText(stats: WeeklyStats, ctx: CoachContext): String = buildString {
        val start = LocalDate.parse(stats.weekStart).format(dayFmt)
        append("Week of ").append(start).append('\n')
        if (stats.sessions == 0) {
            append("No practice logged this week. That's fine — life happens. ")
            append("The smallest restart is five minutes: today's warm-up and one pass of your piece. The streak starts again from one.")
            if (stats.reviewsDue > 0) append(" ${stats.reviewsDue} review ${if (stats.reviewsDue == 1) "item is" else "items are"} waiting when you're ready.")
            return@buildString
        }
        append("You practised on ").append(stats.daysPractised).append(if (stats.daysPractised == 1) " day" else " days")
        append(" for ").append(stats.minutes).append(" minutes across ").append(stats.sessions).append(if (stats.sessions == 1) " session" else " sessions")
        when {
            stats.prevMinutes == 0 -> append(" — a fresh start.")
            stats.minutes > stats.prevMinutes -> append(" — up from ${stats.prevMinutes} minutes the week before.")
            stats.minutes < stats.prevMinutes -> append(" — down from ${stats.prevMinutes} the week before.")
            else -> append(" — the same as the week before.")
        }
        append('\n')
        val wins = ArrayList<String>()
        if (stats.avgScore != null && stats.prevAvgScore != null && stats.avgScore > stats.prevAvgScore) wins += "your average score rose from ${stats.prevAvgScore} to ${stats.avgScore}"
        stats.pieces.filter { it.firstScore != null && it.lastScore != null && it.lastScore > it.firstScore }.take(2)
            .forEach { wins += "${it.title} went from ${it.firstScore} to ${it.lastScore}" }
        stats.skillChange.filterValues { it > 0 }.entries.sortedByDescending { it.value }.take(2)
            .forEach { wins += "${it.key.replace('_', ' ')} is up ${it.value}" }
        if (wins.isNotEmpty()) append("\nWhat improved: ").append(wins.joinToString("; ")).append(".")
        else stats.best?.let { append("\nBest moment: ${it.what}, scoring ${it.score} on ${it.day}.") }
        val top = ctx.tendencies.firstOrNull()
        if (top != null) {
            append("\n\nStill holding you back: ").append(MistakePhrasing.observation(top.finding).replaceFirstChar { it.lowercase() })
        }
        append("\n\nNext week: ")
        append(
            when {
                stats.daysPractised < 4 -> "aim for five short days rather than one long one — consistency is what brings the old skill back."
                top != null -> MistakePhrasing.fix(top.finding).removePrefix("Try this: ").replaceFirstChar { it.uppercase() }
                else -> "keep the rhythm going and nudge your piece tempo up 10%."
            }
        )
        if (stats.reviewsDue > 0) append(" ${stats.reviewsDue} review ${if (stats.reviewsDue == 1) "item is" else "items are"} due.")
    }

    private fun modeLabel(m: SessionMode) = when (m) {
        SessionMode.PLACEMENT -> "placement"
        SessionMode.LESSON -> "lessons"
        SessionMode.PRACTICE_WAIT, SessionMode.PRACTICE_FLOW -> "pieces"
        SessionMode.TECHNIQUE -> "technique"
        SessionMode.THEORY -> "theory"
        SessionMode.EAR -> "ear"
        SessionMode.SIGHT_READING -> "sight-reading"
        SessionMode.GAME -> "games"
        SessionMode.IMPROV -> "improvisation"
        SessionMode.FREE_PLAY -> "free play"
        SessionMode.REVIEW -> "review"
    }
}
