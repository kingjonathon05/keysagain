package app.keysagain.learn.practice

import app.keysagain.learn.music.Notes
import app.keysagain.model.HandsSetting
import app.keysagain.model.NoteEvent
import app.keysagain.model.Score
import app.keysagain.model.ScoredNote
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionSummary
import app.keysagain.model.Verdict
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class PracticeMode { WAIT, FLOW }

data class MetronomeConfig(
    val enabled: Boolean = true,
    val subdivision: Int = 1,
    val swing: Double = 0.0,
    /** Per-beat accents; a single `true` accents the downbeat only. */
    val accents: List<Boolean> = listOf(true),
    val countInBars: Int = 1,
    val volume: Float = 0.8f,
)

data class PracticeConfig(
    val score: Score,
    val mode: PracticeMode = PracticeMode.FLOW,
    val hands: HandsSetting = HandsSetting.BOTH,
    val tempoPercent: Int = 100,
    val loopStartTick: Long? = null,
    val loopEndTick: Long? = null,
    val metronome: MetronomeConfig = MetronomeConfig(),
    /** Duet: the app plays the hand(s) the player is not playing. */
    val accompany: Boolean = false,
    val judgeDynamics: Boolean = true,
    val judgeDuration: Boolean = true,
    /** Repeat the loop region until stopped (A–B looping). */
    val repeat: Boolean = false,
) {
    val sessionMode: SessionMode get() = if (mode == PracticeMode.WAIT) SessionMode.PRACTICE_WAIT else SessionMode.PRACTICE_FLOW
}

enum class Phase { IDLE, COUNT_IN, PLAYING, DONE }

enum class FeedbackKind { GOOD, EARLY, LATE, WRONG, MISSED, EXTRA, SHORT, LONG, LOUD, SOFT }

data class FeedbackItem(val seq: Long, val kind: FeedbackKind, val title: String, val detail: String?)

data class PassResult(val index: Int, val summary: SessionSummary, val tempoPercent: Int)

data class LiveState(
    val phase: Phase = Phase.IDLE,
    val pass: Int = 0,
    val tempoPercent: Int = 100,
    val results: Map<Int, Set<Verdict>> = emptyMap(),
    val nextExpected: Set<Int> = emptySet(),
    val feedback: List<FeedbackItem> = emptyList(),
    val correct: Int = 0,
    val wrong: Int = 0,
    val missed: Int = 0,
    val early: Int = 0,
    val late: Int = 0,
    val streak: Int = 0,
    val bestStreak: Int = 0,
    /** Recent signed timing errors (ms), newest last, for the live timing strip. */
    val recentTimingMs: List<Double> = emptyList(),
    val lastPass: PassResult? = null,
    val message: String? = null,
)

data class TakeResult(
    val sessionId: String,
    val startEpochMs: Long,
    val durationMs: Long,
    val summary: SessionSummary,
    val passes: List<PassResult>,
    val notes: List<ScoredNote>,
    val events: List<NoteEvent>,
    val config: PracticeConfig,
) {
    val overallScore: Double get() = SummaryMath.overallScore(summary, config.mode)
}

object SummaryMath {
    /** 0..100 score for a take. Wait mode is judged on notes only. */
    fun overallScore(s: SessionSummary, mode: PracticeMode): Double {
        val penalty = if (s.notesExpected == 0) 0.0 else (s.extraNotes.toDouble() / s.notesExpected * 0.25).coerceAtMost(0.2)
        val raw = when (mode) {
            PracticeMode.WAIT -> s.accuracy * 0.85 + s.dynamicsScore * 0.15
            PracticeMode.FLOW -> s.accuracy * 0.6 + s.timingScore * 0.25 + s.dynamicsScore * 0.15
        }
        return ((raw - penalty).coerceIn(0.0, 1.0) * 100).let { (it * 10).roundToInt() / 10.0 }
    }

    /** A pass is clean enough to speed up after: nearly every note right and on time. */
    fun isClean(s: SessionSummary, mode: PracticeMode): Boolean =
        s.notesExpected > 0 && s.accuracy >= 0.95 && s.wrongNotes + s.missedNotes <= maxOf(1, s.notesExpected / 20) &&
            (mode == PracticeMode.WAIT || s.timingScore >= 0.8)

    fun combine(passes: List<SessionSummary>): SessionSummary {
        if (passes.size == 1) return passes[0]
        if (passes.isEmpty()) return SessionSummary(0, 0, 0, 0, 0, 0.0, 0.0, 0.0, 0.0, 0.0)
        val expected = passes.sumOf { it.notesExpected }
        val correct = passes.sumOf { it.notesCorrect }
        fun weighted(f: (SessionSummary) -> Double) = if (expected == 0) 0.0 else passes.sumOf { f(it) * it.notesExpected } / expected
        return SessionSummary(
            notesExpected = expected, notesCorrect = correct,
            wrongNotes = passes.sumOf { it.wrongNotes }, missedNotes = passes.sumOf { it.missedNotes }, extraNotes = passes.sumOf { it.extraNotes },
            meanTimingErrorMs = weighted { it.meanTimingErrorMs }, timingStdDevMs = weighted { it.timingStdDevMs },
            accuracy = if (expected == 0) 1.0 else correct.toDouble() / expected,
            timingScore = weighted { it.timingScore }, dynamicsScore = weighted { it.dynamicsScore },
            weakMeasures = passes.flatMap { it.weakMeasures }.groupingBy { it }.eachCount().filter { it.value * 2 >= passes.size }.keys.sorted(),
            tempoPercent = passes.last().tempoPercent, hands = passes.last().hands,
        )
    }

    /** Per-measure error rate 0..1 from judged notes (for the playback heatmap). */
    fun heatmap(notes: List<ScoredNote>): Map<Int, Float> {
        val total = HashMap<Int, Int>()
        val bad = HashMap<Int, Int>()
        for (n in notes) {
            val m = n.measureIndex ?: continue
            if (n.expectedNoteId == null) { bad[m] = (bad[m] ?: 0) + 1; continue }
            total[m] = (total[m] ?: 0) + 1
            if (n.verdicts.isNotEmpty() && n.verdicts != setOf(Verdict.CORRECT)) bad[m] = (bad[m] ?: 0) + 1
        }
        val keys = total.keys + bad.keys
        return keys.associateWith { m -> ((bad[m] ?: 0).toFloat() / maxOf(1, total[m] ?: 0)).coerceIn(0f, 1f) }
    }

    /** Builds a summary from stored notes (used when replaying a saved session). */
    fun fromNotes(notes: List<ScoredNote>, onTimeMs: Double = 60.0): SessionSummary {
        val expected = notes.filter { it.expectedNoteId != null }.distinctBy { it.expectedNoteId }
        val correct = notes.count { it.expectedNoteId != null && it.playedPitch == it.expectedPitch && it.playedPitch != null }
        val timings = notes.mapNotNull { n -> n.timingErrorMs?.takeIf { n.playedPitch == n.expectedPitch } }
        val mean = if (timings.isEmpty()) 0.0 else timings.average()
        val sd = if (timings.size < 2) 0.0 else sqrt(timings.sumOf { (it - mean) * (it - mean) } / (timings.size - 1))
        val judgedDyn = notes.filter { it.expectedVelocity != null && it.velocity != null }
        return SessionSummary(
            notesExpected = expected.size, notesCorrect = correct,
            wrongNotes = notes.count { Verdict.WRONG_NOTE in it.verdicts }, missedNotes = notes.count { Verdict.MISSED in it.verdicts },
            extraNotes = notes.count { Verdict.EXTRA in it.verdicts }, meanTimingErrorMs = mean, timingStdDevMs = sd,
            accuracy = if (expected.isEmpty()) 1.0 else correct.toDouble() / expected.size,
            timingScore = if (timings.isEmpty()) 1.0 else timings.count { abs(it) <= onTimeMs }.toDouble() / timings.size,
            dynamicsScore = if (judgedDyn.isEmpty()) 1.0 else judgedDyn.count { Verdict.TOO_LOUD !in it.verdicts && Verdict.TOO_SOFT !in it.verdicts }.toDouble() / judgedDyn.size,
            weakMeasures = heatmap(notes).filter { it.value >= 0.34f }.keys.sorted(),
        )
    }
}

object Feedback {
    /** Human-readable feedback for one judged note, or a GOOD item when it was clean. */
    fun describe(n: ScoredNote, seq: Long, preferFlats: Boolean = false): FeedbackItem {
        val v = n.verdicts
        fun name(p: Int?) = p?.let { Notes.name(it, preferFlats) } ?: "?"
        val ms = n.timingErrorMs?.let { (if (it >= 0) "+" else "−") + abs(it).roundToInt() + " ms" }
        return when {
            Verdict.WRONG_NOTE in v -> FeedbackItem(seq, FeedbackKind.WRONG, "Wrong note", "${name(n.playedPitch)} for ${name(n.expectedPitch)}")
            Verdict.MISSED in v -> FeedbackItem(seq, FeedbackKind.MISSED, "Missed", name(n.expectedPitch))
            Verdict.EXTRA in v -> FeedbackItem(seq, FeedbackKind.EXTRA, "Extra note", name(n.playedPitch))
            Verdict.EARLY in v -> FeedbackItem(seq, FeedbackKind.EARLY, "Early", ms)
            Verdict.LATE in v -> FeedbackItem(seq, FeedbackKind.LATE, "Late", ms)
            Verdict.TOO_SHORT in v -> FeedbackItem(seq, FeedbackKind.SHORT, "Held too short", n.durationMs?.let { "${it.roundToInt()} of ${n.expectedDurationMs?.roundToInt()} ms" })
            Verdict.TOO_LONG in v -> FeedbackItem(seq, FeedbackKind.LONG, "Held too long", null)
            Verdict.TOO_LOUD in v -> FeedbackItem(seq, FeedbackKind.LOUD, "Too loud", "velocity ${n.velocity} (aim ${n.expectedVelocity})")
            Verdict.TOO_SOFT in v -> FeedbackItem(seq, FeedbackKind.SOFT, "Too soft", "velocity ${n.velocity} (aim ${n.expectedVelocity})")
            else -> FeedbackItem(seq, FeedbackKind.GOOD, "Good", ms)
        }
    }
}
