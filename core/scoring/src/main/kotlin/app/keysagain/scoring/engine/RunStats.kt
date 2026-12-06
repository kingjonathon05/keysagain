package app.keysagain.scoring.engine

import app.keysagain.model.HandsSetting
import app.keysagain.model.SessionSummary
import app.keysagain.model.Verdict
import app.keysagain.scoring.LoopPassResult
import app.keysagain.scoring.ScoringTolerances
import kotlin.math.abs
import kotlin.math.sqrt

/** Bit flags for [Verdict]s so judging builds a mask, and the matching immutable Set is cached per mask. */
internal object VerdictBits {
    const val CORRECT = 1 shl 0
    const val WRONG_NOTE = 1 shl 1
    const val MISSED = 1 shl 2
    const val EXTRA = 1 shl 3
    const val EARLY = 1 shl 4
    const val LATE = 1 shl 5
    const val TOO_SHORT = 1 shl 6
    const val TOO_LONG = 1 shl 7
    const val TOO_LOUD = 1 shl 8
    const val TOO_SOFT = 1 shl 9
    private const val ISSUES = EARLY or LATE or TOO_SHORT or TOO_LONG or TOO_LOUD or TOO_SOFT

    private val ORDER = arrayOf(
        Verdict.CORRECT, Verdict.WRONG_NOTE, Verdict.MISSED, Verdict.EXTRA, Verdict.EARLY,
        Verdict.LATE, Verdict.TOO_SHORT, Verdict.TOO_LONG, Verdict.TOO_LOUD, Verdict.TOO_SOFT,
    )
    private val cache = arrayOfNulls<Set<Verdict>>(1 shl ORDER.size)

    /**
     * For a correctly-pitched note pass only its issue bits: no issues gives the empty set (perfect),
     * otherwise CORRECT is added alongside the issues.
     */
    fun matched(issueBits: Int): Set<Verdict> = toSet(if (issueBits and ISSUES == 0) 0 else issueBits or CORRECT)

    fun toSet(mask: Int): Set<Verdict> {
        cache[mask]?.let { return it }
        val set = java.util.Collections.unmodifiableSet(
            java.util.EnumSet.noneOf(Verdict::class.java).also { s -> for (i in ORDER.indices) if (mask and (1 shl i) != 0) s += ORDER[i] },
        )
        cache[mask] = set
        return set
    }
}

/** Running totals for a whole run (or one pass). Plain fields; callers hold the run's lock. */
internal class Tally {
    var expected = 0
    var correct = 0
    var wrong = 0
    var missed = 0
    var extra = 0
    var timedCount = 0
    var timingSum = 0.0
    var timingSq = 0.0
    var timingScoreSum = 0.0
    var onTimeCount = 0
    var maxAbsTiming = 0.0
    var dynCount = 0
    var dynScoreSum = 0.0
    var startNanos = 0L
    var endNanos = 0L

    fun reset() {
        expected = 0; correct = 0; wrong = 0; missed = 0; extra = 0
        timedCount = 0; timingSum = 0.0; timingSq = 0.0; timingScoreSum = 0.0; onTimeCount = 0; maxAbsTiming = 0.0
        dynCount = 0; dynScoreSum = 0.0; startNanos = 0L; endNanos = 0L
    }

    fun addTiming(errMs: Double, onTimeWindowMs: Double, matchWindowMs: Double) {
        timedCount++
        timingSum += errMs
        timingSq += errMs * errMs
        val a = abs(errMs)
        if (a > maxAbsTiming) maxAbsTiming = a
        if (a <= onTimeWindowMs) onTimeCount++
        timingScoreSum += timingScore(a, onTimeWindowMs, matchWindowMs)
    }

    fun addDynamics(diff: Int, tolerance: Int) {
        dynCount++
        // Full marks within a third of the tolerance, zero at twice the tolerance.
        val free = tolerance / 3.0
        val span = 2.0 * tolerance - free
        dynScoreSum += (1.0 - (abs(diff) - free).coerceAtLeast(0.0) / span).coerceIn(0.0, 1.0)
    }

    val meanTiming: Double get() = if (timedCount == 0) 0.0 else timingSum / timedCount
    val timingStdDev: Double
        get() {
            if (timedCount == 0) return 0.0
            val m = meanTiming
            return sqrt((timingSq / timedCount - m * m).coerceAtLeast(0.0))
        }

    fun toPassResult(index: Int, tempoPercent: Int, waitMode: Boolean) = LoopPassResult(
        passIndex = index,
        tempoPercent = tempoPercent,
        notesExpected = expected,
        notesCorrect = correct,
        wrongNotes = wrong,
        missedNotes = missed,
        extraNotes = extra,
        meanTimingErrorMs = meanTiming,
        timingStdDevMs = timingStdDev,
        maxAbsTimingErrorMs = maxAbsTiming,
        onTimeFraction = if (waitMode || timedCount == 0) 1.0 else onTimeCount.toDouble() / timedCount,
        startNanos = startNanos,
        endNanos = endNanos,
    )

    companion object {
        fun timingScore(absErrMs: Double, onTimeWindowMs: Double, matchWindowMs: Double): Double {
            if (absErrMs <= onTimeWindowMs) return 1.0
            val span = (matchWindowMs - onTimeWindowMs).coerceAtLeast(1.0)
            return (1.0 - (absErrMs - onTimeWindowMs) / span).coerceIn(0.0, 1.0)
        }
    }
}

/** Per-measure note and error counts for weak measures and the heatmap. */
internal class MeasureTally(slots: Int) {
    private var notes = IntArray(slots)
    private var errors = IntArray(slots)

    private fun ensure(m: Int) {
        if (m < notes.size) return
        val n = maxOf(m + 1, notes.size * 2)
        notes = notes.copyOf(n)
        errors = errors.copyOf(n)
    }

    fun note(m: Int, isError: Boolean) {
        if (m < 0) return
        ensure(m)
        notes[m]++
        if (isError) errors[m]++
    }

    fun extra(m: Int) {
        if (m < 0) return
        ensure(m)
        errors[m]++
    }

    fun errorRates(): Map<Int, Float> {
        val out = LinkedHashMap<Int, Float>()
        for (m in notes.indices) {
            if (notes[m] == 0 && errors[m] == 0) continue
            out[m] = (errors[m].toFloat() / maxOf(1, notes[m])).coerceAtMost(1f)
        }
        return out
    }

    /** Measures whose error rate reaches [threshold], worst first. */
    fun weak(threshold: Double): List<Int> {
        val list = ArrayList<Pair<Int, Double>>()
        for (m in notes.indices) {
            if (errors[m] == 0) continue
            val rate = errors[m].toDouble() / maxOf(1, notes[m])
            // A measure with no expected notes is only weak when it has repeated stray notes.
            if (notes[m] == 0 && errors[m] < 2) continue
            if (rate >= threshold) list += m to rate
        }
        return list.sortedWith(compareByDescending<Pair<Int, Double>> { it.second }.thenBy { it.first }).map { it.first }
    }
}

internal fun buildSummary(
    total: Tally,
    measures: MeasureTally,
    tolerances: ScoringTolerances,
    tempoPercent: Int,
    hands: HandsSetting,
    waitMode: Boolean,
): SessionSummary {
    val accuracy = when {
        total.expected == 0 -> if (total.extra == 0 && total.wrong == 0) 1.0 else 0.0
        else -> (total.correct / (total.expected + tolerances.extraNotePenalty * total.extra)).coerceIn(0.0, 1.0)
    }
    return SessionSummary(
        notesExpected = total.expected,
        notesCorrect = total.correct,
        wrongNotes = total.wrong,
        missedNotes = total.missed,
        extraNotes = total.extra,
        meanTimingErrorMs = if (waitMode) 0.0 else total.meanTiming,
        timingStdDevMs = if (waitMode) 0.0 else total.timingStdDev,
        accuracy = accuracy,
        timingScore = if (waitMode || total.timedCount == 0) 1.0 else total.timingScoreSum / total.timedCount,
        dynamicsScore = if (total.dynCount == 0) 1.0 else total.dynScoreSum / total.dynCount,
        weakMeasures = measures.weak(tolerances.weakMeasureErrorRate),
        tempoPercent = tempoPercent,
        hands = hands,
    )
}
