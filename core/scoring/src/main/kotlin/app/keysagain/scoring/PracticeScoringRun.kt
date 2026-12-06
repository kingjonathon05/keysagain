package app.keysagain.scoring

import app.keysagain.model.ScoredNote
import app.keysagain.model.ScoringRun
import app.keysagain.model.SessionMode
import app.keysagain.model.ScoringOptions
import app.keysagain.model.Verdict
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * What [DefaultScoringEngine.start] actually returns: the frozen [ScoringRun] plus the extras the
 * practice studio and technique gym need. Cast a [ScoringRun] obtained through the frozen interface
 * (`run as? PracticeScoringRun`) to reach them.
 *
 * Result semantics
 * - [results] carries **final** judgements only: exactly one per expected note instance in flow mode
 *   (correct, wrong or missed; one per loop pass when looping) plus one per extra note. In flow mode a
 *   correctly-pitched note is final at its NoteOff (or pedal release) when duration is judged, otherwise at its NoteOn.
 *   In wait mode each wrong press is its own final WRONG_NOTE record (with the id of the note being waited for)
 *   and the note's own record arrives when it is finally played.
 * - In flow mode a wrong key near an expected note is held back until that note's match window passes: if
 *   the right key follows in time, the stray press was a grace note or quick correction and is EXTRA; otherwise
 *   the note is WRONG_NOTE.
 * - [feedback] carries everything in [results] plus immediate provisional judgements: at NoteOn for notes whose
 *   final judgement waits for the NoteOff, and for a wrong press as soon as it happens. Use it for instant
 *   on-screen feedback; persist [results].
 * - [position] is negative before the run's start time (count-in), so falling notes can approach the hit line.
 * - [ScoredNote.verdicts]: empty = perfect; a correctly-pitched note with any issue carries [Verdict.CORRECT]
 *   plus the issues (EARLY/LATE/TOO_SHORT/…); errors carry WRONG_NOTE, MISSED or EXTRA. See [isPerfect]/[isPitchCorrect].
 */
interface PracticeScoringRun : ScoringRun {
    /** Immediate judgements, including provisional ones (see class docs). */
    val feedback: Flow<ScoredNote>

    /** One entry each time a pass completes (each loop pass, or the whole piece / range when not looping). */
    val passResults: Flow<LoopPassResult>

    /** Index of the pass in progress (0-based). */
    val passIndex: StateFlow<Int>

    /** Current tempo (percent of written). */
    val tempoPercent: StateFlow<Int>

    /**
     * Changes tempo. When looping, a pass in which nothing has been judged yet (as when reacting to the
     * [passResults] of the pass that just ended) takes the new tempo from its start; a pass already under way
     * keeps its tempo and the change applies from the next pass, so speed never changes mid-pass.
     * Without a loop it applies from [nowNanos]. In wait mode it applies from [nowNanos].
     */
    fun setTempoPercent(percent: Int, nowNanos: Long)

    /** Snapshot of every final judgement so far, in emission order. */
    fun judgedNotes(): List<ScoredNote>

    /** Per-measure error rate 0..1 (missed/wrong/off-time/extra notes per expected note), for the heatmap. */
    fun measureErrorRates(): Map<Int, Float>

    val isWaitMode: Boolean
}

/** Summary of one pass through the piece or the A–B loop. Feed it to [AutoSpeedUp]. */
@Serializable
data class LoopPassResult(
    val passIndex: Int,
    val tempoPercent: Int,
    val notesExpected: Int,
    val notesCorrect: Int,
    val wrongNotes: Int,
    val missedNotes: Int,
    val extraNotes: Int,
    /** Signed mean (negative = early); 0 in wait mode. */
    val meanTimingErrorMs: Double,
    val timingStdDevMs: Double,
    val maxAbsTimingErrorMs: Double,
    /** Fraction of correctly-pitched notes inside the on-time window (1.0 in wait mode). */
    val onTimeFraction: Double,
    val startNanos: Long,
    val endNanos: Long,
) {
    val accuracy: Double get() = if (notesExpected == 0) 1.0 else notesCorrect.toDouble() / notesExpected
    /** No wrong, missed or extra notes and at least [minOnTimeFraction] of notes on time. */
    fun isClean(minOnTimeFraction: Double = 0.9, maxExtraNotes: Int = 0): Boolean =
        notesExpected > 0 && wrongNotes == 0 && missedNotes == 0 && extraNotes <= maxExtraNotes && onTimeFraction >= minOnTimeFraction
}

/** Extra judging thresholds that [ScoringOptions] does not carry. */
@Serializable
data class ScoringTolerances(
    /** |played − expected velocity| beyond this is TOO_LOUD / TOO_SOFT. */
    val velocityTolerance: Int = 20,
    /** Held for less than this fraction of the written duration (and [minDurationErrorMs] less) = TOO_SHORT. */
    val tooShortFraction: Double = 0.55,
    /** Held for more than this multiple of the written duration (and [minDurationErrorMs] more) = TOO_LONG. */
    val tooLongFactor: Double = 1.5,
    val minDurationErrorMs: Double = 100.0,
    /** Extra notes reduce accuracy by this weight each (ornaments cost little). */
    val extraNotePenalty: Double = 0.25,
    /** A measure whose error rate reaches this is reported as weak. */
    val weakMeasureErrorRate: Double = 0.25,
    /** Played notes this close (ms) are treated as one chord by the wait mode and evenness analysis. */
    val chordSpreadMs: Double = 35.0,
)

val ScoringOptions.isWaitMode: Boolean get() = mode == SessionMode.PRACTICE_WAIT

/** No issues at all. */
val ScoredNote.isPerfect: Boolean get() = verdicts.isEmpty()

/** The right key was pressed (possibly with timing, duration or loudness issues). */
val ScoredNote.isPitchCorrect: Boolean get() = expectedNoteId != null && (verdicts.isEmpty() || Verdict.CORRECT in verdicts)

/** A pitch error: wrong, missed or extra. */
val ScoredNote.isPitchError: Boolean get() = Verdict.WRONG_NOTE in verdicts || Verdict.MISSED in verdicts || Verdict.EXTRA in verdicts
