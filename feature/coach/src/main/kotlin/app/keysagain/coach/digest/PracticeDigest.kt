package app.keysagain.coach.digest

import app.keysagain.coach.analysis.MistakePhrasing
import app.keysagain.model.HandsSetting
import app.keysagain.model.Lesson
import app.keysagain.model.SessionMode
import app.keysagain.model.SkillAxis
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Compact JSON summary of the player's recent practice, sent with every coach prompt. Field names are
 * short but readable; numbers are rounded; nulls and defaults are omitted. A typical digest is 400–900 tokens.
 */
@Serializable
data class PracticeDigest(
    val today: String,
    val stage: String,
    val dailyMin: Int,
    val goals: List<String>? = null,
    val lesson: LessonDigest? = null,
    val nextLessons: List<LessonDigest>? = null,
    /** Skill radar 0..100 per axis. */
    val skills: Map<String, Int>? = null,
    /** Change over the last ~14 days per axis (only non-zero). */
    val skillChange14d: Map<String, Int>? = null,
    val streakDays: Int = 0,
    val min7d: Int = 0,
    val sessions7d: Int = 0,
    val sessions: List<SessionDigest> = emptyList(),
    /** Locally measured habits, strongest first, e.g. "LH rushes beat 3, bars 9–12, ~60ms (Ode to Joy)". */
    val tendencies: List<String>? = null,
    val due: List<DueDigest>? = null,
    val pieces: List<PieceDigest>? = null,
    val yesterdayUnfinished: List<String>? = null,
    val generators: List<String>? = null,
)

@Serializable
data class LessonDigest(val id: String, val title: String, val type: String, val unit: Int)

@Serializable
data class SessionDigest(
    /** Days ago (0 = today). */
    val d: Int,
    val mode: String,
    val min: Int,
    val what: String? = null,
    val score: Int? = null,
    val acc: Int? = null,
    val timing: Int? = null,
    val dyn: Int? = null,
    val tempo: Int? = null,
    val hands: String? = null,
    val weakBars: List<Int>? = null,
    val meanMs: Int? = null,
)

@Serializable
data class DueDigest(val id: String, val kind: String, val title: String, val overdueDays: Int)

@Serializable
data class PieceDigest(val id: String, val title: String, val lastScore: Int? = null, val daysSince: Int? = null)

object DigestBuilder {
    private const val MAX_SESSIONS = 10
    private const val MAX_TENDENCIES = 6
    private const val MAX_DUE = 5
    private const val MAX_PIECES = 5

    val json = Json { encodeDefaults = false; explicitNulls = false }

    fun build(ctx: CoachContext, zone: ZoneId): PracticeDigest {
        val dayOf = { ms: Long -> Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay() }
        val todayDate = LocalDate.ofEpochDay(ctx.today)
        val week = ctx.sessions.filter { ctx.today - dayOf(it.startEpochMs) in 0..6 }

        val skills = ctx.skills
        val oldSnapshot = ctx.skillHistory.filter { it.epochDay <= ctx.today - 14 }.maxByOrNull { it.epochDay }
        val change = oldSnapshot?.let { old ->
            skills.mapNotNull { (axis, v) -> old.scores[axis]?.let { axis.key() to (v - it).roundToInt() } }.filter { it.second != 0 }.toMap()
        }?.takeIf { it.isNotEmpty() }

        val sessions = ctx.sessions.take(MAX_SESSIONS).map { s ->
            val sum = s.summary
            SessionDigest(
                d = (ctx.today - dayOf(s.startEpochMs)).toInt().coerceAtLeast(0),
                mode = s.mode.key(),
                min = ((s.durationMs + 30_000) / 60_000).toInt(),
                what = s.pieceId?.let { ctx.pieceTitles[it] ?: it } ?: s.lessonId ?: s.exerciseId,
                score = s.overallScore?.roundToInt(),
                acc = sum?.accuracy?.let { (it * 100).roundToInt() },
                timing = sum?.timingScore?.let { (it * 100).roundToInt() },
                dyn = sum?.dynamicsScore?.let { (it * 100).roundToInt() },
                tempo = sum?.tempoPercent?.takeIf { it != 100 },
                hands = sum?.hands?.takeIf { it != HandsSetting.BOTH }?.name?.lowercase(),
                weakBars = sum?.weakMeasures?.takeIf { it.isNotEmpty() }?.take(6)?.map { it + 1 },
                meanMs = sum?.meanTimingErrorMs?.roundToInt()?.takeIf { it != 0 },
            )
        }

        val pieces = ctx.sessions.filter { it.pieceId != null }.groupBy { it.pieceId!! }.map { (id, l) ->
            val latest = l.maxBy { it.startEpochMs }
            PieceDigest(id, ctx.pieceTitles[id] ?: id, latest.overallScore?.roundToInt(), (ctx.today - dayOf(latest.startEpochMs)).toInt())
        }.sortedBy { it.daysSince }.take(MAX_PIECES)

        return PracticeDigest(
            today = "$todayDate ${todayDate.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)}",
            stage = ctx.profile.stage.name.lowercase(),
            dailyMin = ctx.profile.dailyMinutes,
            goals = ctx.profile.goals.takeIf { it.isNotEmpty() },
            lesson = ctx.currentLesson?.digest(),
            nextLessons = ctx.upcomingLessons.take(3).map { it.digest() }.takeIf { it.isNotEmpty() },
            skills = skills.takeIf { it.isNotEmpty() }?.entries?.associate { it.key.key() to it.value.roundToInt() },
            skillChange14d = change,
            streakDays = ctx.streakDays(dayOf),
            min7d = ((week.sumOf { it.durationMs } + 30_000) / 60_000).toInt(),
            sessions7d = week.size,
            sessions = sessions,
            tendencies = ctx.tendencies.take(MAX_TENDENCIES)
                .map { MistakePhrasing.digestLine(it.finding, it.pieceId?.let { id -> ctx.pieceTitles[id] }) }
                .distinct().takeIf { it.isNotEmpty() },
            due = ctx.due.take(MAX_DUE).map { DueDigest(it.id, it.kind.name.lowercase(), it.title, (ctx.today - it.dueEpochDay).toInt().coerceAtLeast(0)) }
                .takeIf { it.isNotEmpty() },
            pieces = pieces.takeIf { it.isNotEmpty() },
            yesterdayUnfinished = ctx.yesterdayPlan?.blocks?.filter { !it.done }?.map { it.title }?.takeIf { it.isNotEmpty() },
            generators = ctx.generators?.sorted(),
        )
    }

    fun encode(digest: PracticeDigest): String = json.encodeToString(PracticeDigest.serializer(), digest)

    private fun Lesson.digest() = LessonDigest(id, title, type.name.lowercase(), unit)
    private fun SkillAxis.key() = name.lowercase()
    private fun SessionMode.key() = name.lowercase()
}
