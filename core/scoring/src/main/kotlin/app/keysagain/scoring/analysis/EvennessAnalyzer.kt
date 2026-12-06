package app.keysagain.scoring.analysis

import app.keysagain.model.Hand
import app.keysagain.model.Score
import app.keysagain.model.ScoredNote
import app.keysagain.model.Verdict
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One played note of a scale/arpeggio run. [finger] 1..5 or null. */
data class EvennessSample(val timeNanos: Long, val pitch: Int, val velocity: Int, val finger: Int? = null, val hand: Hand? = null)

@Serializable
data class NoteEvenness(
    val index: Int,
    val pitch: Int,
    val finger: Int?,
    /** Played time minus the steady pulse fitted through the run (negative = rushed). */
    val timingDeviationMs: Double,
    val velocity: Int,
    /** Velocity minus the run's mean velocity. */
    val velocityDeviation: Double,
)

@Serializable
data class FingerEvenness(
    val finger: Int,
    val count: Int,
    /** Signed: negative = this finger tends to come early. */
    val meanTimingDeviationMs: Double,
    val meanAbsTimingDeviationMs: Double,
    val meanVelocity: Double,
    /** Signed: negative = this finger plays softer than the rest. */
    val meanVelocityDeviation: Double,
    val velocityStdDev: Double,
)

@Serializable
data class EvennessReport(
    val hand: Hand?,
    val notes: List<NoteEvenness>,
    val fingers: List<FingerEvenness>,
    /** Mean inter-onset interval of the fitted pulse. */
    val meanIntervalMs: Double,
    /** RMS of the timing deviations. */
    val timingRmsMs: Double,
    /** Timing RMS relative to the interval (0 = metronomic). */
    val timingVariation: Double,
    val velocityMean: Double,
    val velocityStdDev: Double,
    /** 0..1 each. */
    val timingEvenness: Double,
    val velocityEvenness: Double,
    /** 0..100. */
    val score: Int,
    /** The finger that stands out most (late/early or loud/soft), if one clearly does. */
    val unevenFinger: Int?,
) {
    companion object {
        val EMPTY = EvennessReport(null, emptyList(), emptyList(), 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 100, null)
    }
}

/**
 * Evenness analysis for the technique gym: how steady the pulse and how even the touch are across a run of
 * scale or arpeggio notes, overall and per finger.
 *
 * Timing is measured against a straight line fitted (least squares) through onset time vs. step number, so a
 * run that is steady but slightly faster or slower than the metronome still counts as even, while individual
 * notes that rush or drag stand out. Notes starting within [chordSpreadMs] of each other (thirds, sixths,
 * hands together in one hand's stream) count as one step.
 */
object EvennessAnalyzer {
    /** Timing RMS at which timing evenness reaches zero, as a fraction of the interval. */
    private const val TIMING_ZERO_AT = 0.25
    /** Velocity standard deviation at which velocity evenness reaches zero. */
    private const val VELOCITY_ZERO_AT = 25.0

    fun analyze(samples: List<EvennessSample>, chordSpreadMs: Double = 35.0): EvennessReport {
        if (samples.isEmpty()) return EvennessReport.EMPTY
        val sorted = samples.sortedBy { it.timeNanos }
        val hand = sorted.map { it.hand }.distinct().singleOrNull()

        // Group into steps.
        val stepOf = IntArray(sorted.size)
        val stepTimes = ArrayList<Double>()
        var stepStart = 0
        for (i in sorted.indices) {
            val ms = sorted[i].timeNanos / 1e6
            if (i > 0 && ms - sorted[stepStart].timeNanos / 1e6 > chordSpreadMs) {
                stepTimes += mean(stepStart, i) { sorted[it].timeNanos / 1e6 }
                stepStart = i
            }
            stepOf[i] = stepTimes.size
        }
        stepTimes += mean(stepStart, sorted.size) { sorted[it].timeNanos / 1e6 }

        // Least-squares pulse: t = a + b * step.
        val steps = stepTimes.size
        val (a, b) = if (steps >= 2) {
            val mx = (steps - 1) / 2.0
            val my = stepTimes.average()
            var sxy = 0.0
            var sxx = 0.0
            for (k in 0 until steps) {
                sxy += (k - mx) * (stepTimes[k] - my)
                sxx += (k - mx) * (k - mx)
            }
            val slope = sxy / sxx
            (my - slope * mx) to slope
        } else {
            stepTimes[0] to 0.0
        }

        val velMean = sorted.map { it.velocity }.average()
        val notes = sorted.mapIndexed { i, s ->
            val fitted = a + b * stepOf[i]
            NoteEvenness(
                index = i,
                pitch = s.pitch,
                finger = s.finger,
                timingDeviationMs = if (steps >= 3) s.timeNanos / 1e6 - fitted else 0.0,
                velocity = s.velocity,
                velocityDeviation = s.velocity - velMean,
            )
        }

        val timingRms = sqrt(notes.sumOf { it.timingDeviationMs * it.timingDeviationMs } / notes.size)
        val velStd = sqrt(notes.sumOf { it.velocityDeviation * it.velocityDeviation } / notes.size)
        val interval = abs(b)
        val variation = if (interval > 0) timingRms / interval else 0.0
        val timingEvenness = if (steps < 3 || interval <= 0) 1.0 else (1.0 - variation / TIMING_ZERO_AT).coerceIn(0.0, 1.0)
        val velocityEvenness = (1.0 - velStd / VELOCITY_ZERO_AT).coerceIn(0.0, 1.0)
        val score = (100 * (0.6 * timingEvenness + 0.4 * velocityEvenness)).roundToInt()

        val fingers = notes.filter { it.finger != null }.groupBy { it.finger!! }.toSortedMap().map { (f, list) ->
            val vm = list.map { it.velocity }.average()
            FingerEvenness(
                finger = f,
                count = list.size,
                meanTimingDeviationMs = list.map { it.timingDeviationMs }.average(),
                meanAbsTimingDeviationMs = list.map { abs(it.timingDeviationMs) }.average(),
                meanVelocity = vm,
                meanVelocityDeviation = list.map { it.velocityDeviation }.average(),
                velocityStdDev = sqrt(list.sumOf { (it.velocity - vm) * (it.velocity - vm) } / list.size),
            )
        }
        return EvennessReport(
            hand = hand,
            notes = notes,
            fingers = fingers,
            meanIntervalMs = interval,
            timingRmsMs = timingRms,
            timingVariation = variation,
            velocityMean = velMean,
            velocityStdDev = velStd,
            timingEvenness = timingEvenness,
            velocityEvenness = velocityEvenness,
            score = score,
            unevenFinger = unevenFinger(fingers, timingRms, velStd),
        )
    }

    /**
     * Evenness of a scored run, one report per hand (null key when hands are unknown). Wrong, missed and extra
     * notes are left out; fingers come from the notes, or from [score] when the notes carry none.
     */
    fun analyzeScored(notes: List<ScoredNote>, score: Score? = null, chordSpreadMs: Double = 35.0): Map<Hand?, EvennessReport> {
        val fingerById = score?.notes?.associate { it.id to it.finger }.orEmpty()
        val samples = notes.mapNotNull { n ->
            if (Verdict.WRONG_NOTE in n.verdicts || Verdict.MISSED in n.verdicts || Verdict.EXTRA in n.verdicts) return@mapNotNull null
            val t = n.playedAtNanos ?: return@mapNotNull null
            val p = n.playedPitch ?: return@mapNotNull null
            val v = n.velocity ?: return@mapNotNull null
            EvennessSample(t, p, v, n.finger ?: n.expectedNoteId?.let { fingerById[it] }, n.hand)
        }
        // A provisional and final record of the same note must count once.
        val unique = samples.distinctBy { it.timeNanos to it.pitch }
        return unique.groupBy { it.hand }.mapValues { (_, list) -> analyze(list, chordSpreadMs) }
    }

    private fun unevenFinger(fingers: List<FingerEvenness>, timingRms: Double, velStd: Double): Int? {
        if (fingers.size < 2) return null
        // How much each finger stands out, in units of the run's own spread (with floors so a near-perfect run
        // doesn't single out noise).
        val tUnit = maxOf(timingRms, 8.0)
        val vUnit = maxOf(velStd, 6.0)
        val ranked = fingers.filter { it.count >= 2 }.map { f ->
            f.finger to (abs(f.meanTimingDeviationMs) / tUnit + abs(f.meanVelocityDeviation) / vUnit)
        }.sortedByDescending { it.second }
        val top = ranked.firstOrNull() ?: return null
        return if (top.second >= 1.0) top.first else null
    }

    private inline fun mean(from: Int, to: Int, f: (Int) -> Double): Double {
        var s = 0.0
        for (i in from until to) s += f(i)
        return s / (to - from)
    }
}
