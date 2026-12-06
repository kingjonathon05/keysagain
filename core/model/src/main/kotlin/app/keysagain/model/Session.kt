package app.keysagain.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * FROZEN CONTRACT — sessions, scoring results and the services every workstream builds against.
 * Each interface has exactly one production owner (named in its KDoc) and an in-memory fake in :core:testing.
 */

@Serializable
enum class SessionMode { PLACEMENT, LESSON, PRACTICE_WAIT, PRACTICE_FLOW, TECHNIQUE, THEORY, EAR, SIGHT_READING, GAME, IMPROV, FREE_PLAY, REVIEW }

@Serializable
data class Session(
    val id: String,
    val startEpochMs: Long,
    val durationMs: Long,
    val mode: SessionMode,
    /** Lesson id, piece id or exercise id this session practised, if any. */
    val lessonId: String? = null,
    val pieceId: String? = null,
    val exerciseId: String? = null,
    val keyboardProfileId: String? = null,
    /** 0..100. */
    val overallScore: Double? = null,
    val summary: SessionSummary? = null,
)

@Serializable
data class SessionSummary(
    val notesExpected: Int,
    val notesCorrect: Int,
    val wrongNotes: Int,
    val missedNotes: Int,
    val extraNotes: Int,
    val meanTimingErrorMs: Double,
    val timingStdDevMs: Double,
    val accuracy: Double,          // 0..1
    val timingScore: Double,       // 0..1
    val dynamicsScore: Double,     // 0..1
    val weakMeasures: List<Int> = emptyList(),
    val tempoPercent: Int = 100,
    val hands: HandsSetting = HandsSetting.BOTH,
)

@Serializable
enum class HandsSetting { LEFT, RIGHT, BOTH }

@Serializable
enum class Verdict { CORRECT, WRONG_NOTE, MISSED, EXTRA, EARLY, LATE, TOO_SHORT, TOO_LONG, TOO_LOUD, TOO_SOFT }

/**
 * One judged note — stored as the NoteEvent entity in the database (plan's data model).
 * [expectedNoteId] links to [ScoreNote.id]; null for extra notes. [playedPitch] null for missed notes.
 */
@Serializable
data class ScoredNote(
    val sessionId: String,
    val expectedNoteId: Int?,
    val expectedPitch: Int?,
    val playedPitch: Int?,
    val timingErrorMs: Double?,      // negative = early
    val velocity: Int?,
    val expectedVelocity: Int?,
    val durationMs: Double?,
    val expectedDurationMs: Double?,
    val hand: Hand?,
    val finger: Int?,
    val measureIndex: Int?,
    /** All verdicts that apply (e.g. CORRECT pitch but LATE). Empty = perfect. */
    val verdicts: Set<Verdict>,
    val playedAtNanos: Long?,
)

/** Matching and judging options for one run of a score. */
@Serializable
data class ScoringOptions(
    val mode: SessionMode = SessionMode.PRACTICE_FLOW,
    val hands: HandsSetting = HandsSetting.BOTH,
    val tempoPercent: Int = 100,
    val loopStartTick: Long? = null,
    val loopEndTick: Long? = null,
    /** Timing window (ms) inside which a note counts as on time. */
    val onTimeWindowMs: Double = 60.0,
    /** Outside this window a note is not matched at all. */
    val matchWindowMs: Double = 250.0,
    val judgeDynamics: Boolean = true,
    val judgeDuration: Boolean = true,
)

/**
 * Owner: :core:scoring. Compares a live [NoteEvent] stream with a [Score].
 * Wait mode: [ScoringRun.position] stays on the next expected chord until it is played.
 */
interface ScoringEngine {
    fun start(score: Score, options: ScoringOptions, sessionId: String, startNanos: Long): ScoringRun
}

interface ScoringRun {
    /** Feed every live event. Must be cheap (called on the input thread). */
    fun onEvent(event: NoteEvent)
    /** Call regularly with the current clock so missed notes get flagged. */
    fun tick(nowNanos: Long)
    /** Judged notes as they are decided. */
    val results: Flow<ScoredNote>
    /** Current playback position in ticks (in wait mode, halts at the next expected chord). */
    val position: StateFlow<Long>
    /** Ids of notes the player should play next (for highlighting). */
    val nextExpected: StateFlow<Set<Int>>
    fun finish(nowNanos: Long): SessionSummary
}

/** Owner: :core:scoring. Assigns fingers 1..5 to notes that have none. */
interface FingeringGenerator {
    fun assign(score: Score): Score
}

// ---------- Skills, review, profiles ----------

@Serializable
enum class SkillAxis { TREBLE_READING, BASS_READING, RHYTHM, TECHNIQUE, HARMONY, EAR, HAND_INDEPENDENCE, REPERTOIRE }

@Serializable
data class SkillSnapshot(val epochDay: Long, val scores: Map<SkillAxis, Double>) // 0..100 per axis

@Serializable
enum class Stage { REAWAKEN, REBUILD, RECLAIM, BEYOND }

@Serializable
data class UserProfile(
    val displayName: String = "",
    val goals: List<String> = emptyList(),
    val dailyMinutes: Int = 15,
    val stage: Stage = Stage.REAWAKEN,
    val skills: Map<SkillAxis, Double> = emptyMap(),
    val placementDone: Boolean = false,
    val activeKeyboardProfileId: String? = null,
)

@Serializable
data class KeyboardProfile(
    val id: String,
    val name: String,
    val connectionType: ConnectionType,
    val lowestNote: Int = 36,   // 61-key DGX-305: C2..C7 = 36..96
    val highestNote: Int = 96,
    val latencyOffsetMs: Double = 0.0,
    /** 128 entries mapping raw velocity -> normalised velocity. Empty = identity. */
    val velocityCurve: List<Int> = emptyList(),
) {
    val keyCount get() = highestNote - lowestNote + 1
    fun mapVelocity(raw: Int): Int = if (velocityCurve.size == 128) velocityCurve[raw.coerceIn(0, 127)] else raw
}

@Serializable
enum class ReviewKind { PIECE, CHORD, INTERVAL, SCALE, LESSON_SKILL }

@Serializable
data class ReviewItem(
    val id: String,
    val kind: ReviewKind,
    val refId: String,
    val title: String,
    val intervalDays: Double = 1.0,
    val ease: Double = 2.5,
    val dueEpochDay: Long,
    val repetitions: Int = 0,
)

// ---------- Content ----------

@Serializable
enum class LessonType { READING, TECHNIQUE, THEORY, EAR, PIECE, SIGHT_READING, POSTURE, GATE_TEST }

@Serializable
data class Lesson(
    val id: String,
    val stage: Stage,
    val unit: Int,
    val order: Int,
    val title: String,
    val type: LessonType,
    val description: String,
    /** Piece id, exercise spec or theory topic this lesson uses. */
    val contentRef: String,
    val isGate: Boolean = false,
)

@Serializable
data class Piece(
    val id: String,
    val title: String,
    val composer: String? = null,
    val amebGrade: Double? = null,
    val difficulty: Int = 1,           // 1..10
    val arrangementLevel: ArrangementLevel = ArrangementLevel.FULL,
    val source: ScoreSource,
    /** Path or asset URI of the MusicXML/MIDI file. */
    val fileUri: String? = null,
    val parentPieceId: String? = null, // set for generated easy/medium arrangements
    val tags: List<String> = emptyList(),
)

@Serializable
enum class ArrangementLevel { EASY, MEDIUM, FULL }

@Serializable
data class Song(
    val spotifyTrackId: String,
    val title: String,
    val artist: String,
    val wishlistStatus: WishlistStatus = WishlistStatus.WANT,
    val linkedPieceId: String? = null,
    val albumArtUrl: String? = null,
)

@Serializable
enum class WishlistStatus { WANT, HAVE_NOTES, LEARNING, LEARNED }

/** Exercise spec; [seed] makes generated exercises replayable. */
@Serializable
data class ExerciseSpec(
    val id: String,
    val generator: String,              // e.g. "scale", "arpeggio", "sightread", "fivefinger", "chord-progression"
    val params: Map<String, String> = emptyMap(),
    val seed: Long = 0,
)

@Serializable
data class CoachMessage(
    val id: String,
    val epochMs: Long,
    val kind: CoachMessageKind,
    val text: String,
    val source: CoachSource = CoachSource.IN_APP,
    val linkedSessionIds: List<String> = emptyList(),
)

@Serializable
enum class CoachMessageKind { DAILY_PLAN, FEEDBACK, WEEKLY_REPORT, CHAT_USER, CHAT_COACH }

@Serializable
enum class CoachSource { IN_APP, CLAUDE_APP, HERMES, LOCAL_RULES }

/** A day's practice plan (plan section "Daily session"). */
@Serializable
data class DailyPlan(
    val epochDay: Long,
    val blocks: List<PlanBlock>,
    val note: String? = null,
    val source: CoachSource = CoachSource.LOCAL_RULES,
)

@Serializable
data class PlanBlock(
    val kind: PlanBlockKind,
    val minutes: Int,
    val title: String,
    /** Lesson id, piece id, exercise spec id, or review item id. */
    val ref: String? = null,
    val done: Boolean = false,
)

@Serializable
enum class PlanBlockKind { WARM_UP, TECHNIQUE, READING, PIECE, REVIEW, THEORY, EAR, FREE }

@Serializable
data class Recording(val sessionId: String, val midiPath: String, val audioPath: String? = null)

@Serializable
data class Achievement(val type: String, val earnedEpochMs: Long)
