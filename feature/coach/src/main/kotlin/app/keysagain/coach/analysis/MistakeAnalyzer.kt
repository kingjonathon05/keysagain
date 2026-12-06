package app.keysagain.coach.analysis

import app.keysagain.model.Hand
import app.keysagain.model.ScoredNote
import app.keysagain.model.Verdict
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Local statistics over judged notes. Everything the coach says about mistakes comes from here; Claude only
 * phrases these facts. Runs after a session (never on the live note path), linear in the number of notes.
 *
 * Passages are found with a maximum-sum segment search over bars: each bar scores how far it exceeds a
 * threshold (bars with no data cost a small penalty), so the best segment is the stretch where a problem
 * concentrates — "bars 9–12" rather than an average diluted over the whole piece.
 */
class MistakeAnalyzer(private val config: Config = Config()) {

    data class Config(
        val onTimeWindowMs: Double = 60.0,
        /** A bar counts toward a timing passage when its mean error exceeds this. */
        val cellThresholdMs: Double = 20.0,
        /** Cost of a bar with no samples inside a passage (lets one gap through, not several). */
        val gapPenaltyMs: Double = 8.0,
        /** Minimum mean lean for a beat-level finding. */
        val beatBiasMs: Double = 30.0,
        /** Minimum mean lean for a whole-hand finding. */
        val handBiasMs: Double = 25.0,
        /** How much more a beat must lean than the other beats in the same bars. */
        val beatSpecificityMs: Double = 20.0,
        val minBeatNotes: Int = 3,
        val minHandNotes: Int = 6,
        /** A passage covering this fraction of the bars played is reported as "throughout". */
        val throughoutFraction: Double = 0.75,
        val unsteadySpreadMs: Double = 45.0,
        val driftMs: Double = 35.0,
        val troubleRate: Double = 0.25,
        val dynamicsDelta: Int = 12,
        val balanceGap: Int = 10,
        val durationPercent: Int = 25,
        val extraPercent: Int = 10,
        val maxFindings: Int = 6,
    )

    fun analyze(notes: List<ScoredNote>, positions: NotePositions? = null): MistakeAnalysis {
        var expected = 0; var correct = 0; var wrong = 0; var missed = 0; var extra = 0
        val perHand = HashMap<Hand, HandAcc>(4)
        val samples = ArrayList<Sample>(notes.size)
        val overallBarErrors = HashMap<Int, BarErrors>()
        val handBarErrors = HashMap<Hand, HashMap<Int, BarErrors>>()

        for (n in notes) {
            val id = n.expectedNoteId
            if (id == null || Verdict.EXTRA in n.verdicts) { extra++; continue }
            expected++
            val hand = n.hand
            val acc = hand?.let { perHand.getOrPut(it) { HandAcc() } }
            acc?.let { it.notes++ }
            val isMissed = Verdict.MISSED in n.verdicts || n.playedPitch == null
            val isWrong = !isMissed && (Verdict.WRONG_NOTE in n.verdicts || (n.expectedPitch != null && n.playedPitch != n.expectedPitch))
            when {
                isMissed -> { missed++; acc?.let { it.missed++ } }
                isWrong -> { wrong++; acc?.let { it.wrong++ } }
                else -> { correct++; acc?.let { it.correct++ } }
            }
            val measure = positions?.measureIndex(id) ?: n.measureIndex
            if (measure != null) {
                // Per-bar error accounting: all hands together, plus per hand for attribution.
                overallBarErrors.getOrPut(measure) { BarErrors() }.add(isMissed, isWrong)
                if (hand != null) handBarErrors.getOrPut(hand) { HashMap() }.getOrPut(measure) { BarErrors() }.add(isMissed, isWrong)
            }
            if (acc != null) {
                val vel = n.velocity
                val expVel = n.expectedVelocity
                if (vel != null && expVel != null && !isMissed) { acc.velDeltaSum += vel - expVel; acc.velDeltaCount++ }
                if (vel != null && !isMissed) { acc.velSum += vel; acc.velCount++ }
                if (expVel != null) { acc.expVelSum += expVel; acc.expVelCount++ }
                if (Verdict.TOO_LOUD in n.verdicts) acc.tooLoud++
                if (Verdict.TOO_SOFT in n.verdicts) acc.tooSoft++
                if (n.durationMs != null || Verdict.TOO_SHORT in n.verdicts || Verdict.TOO_LONG in n.verdicts) {
                    acc.durationJudged++
                    if (Verdict.TOO_SHORT in n.verdicts) acc.tooShort++
                    if (Verdict.TOO_LONG in n.verdicts) acc.tooLong++
                }
            }
            val t = n.timingErrorMs
            if (!isMissed && t != null && !t.isNaN()) {
                samples += Sample(hand, measure, positions?.beat(id), t, n.playedAtNanos ?: Long.MIN_VALUE, samples.size)
                acc?.let {
                    it.timingSum += t; it.timingSqSum += t * t; it.timingCount++
                    if (t <= -config.onTimeWindowMs) it.early++ else if (t >= config.onTimeWindowMs) it.late++
                }
            }
        }

        val findings = ArrayList<Finding>()
        val barName: (Int) -> Int = { positions?.barNumber(it) ?: (it + 1) }
        for (hand in Hand.entries) {
            val handSamples = samples.filter { it.hand == hand }
            if (handSamples.size >= config.minBeatNotes) findings += timingFindings(hand, handSamples, barName)
            perHand[hand]?.let { findings += handLevelFindings(hand, it) }
        }
        findings += driftFinding(samples)
        findings += troubleFindings(overallBarErrors, handBarErrors, barName)
        balanceFinding(perHand)?.let { findings += it }
        if (expected > 0 && extra >= 3 && extra * 100 >= config.extraPercent * expected) {
            val pct = (100.0 * extra / expected).roundToInt()
            findings += Finding.ExtraNotes(extra, pct, weight = pct / 10.0)
        }

        val hands = Hand.entries.mapNotNull { h -> perHand[h]?.toStats(h) }
        return MistakeAnalysis(
            expected = expected, correct = correct, wrong = wrong, missed = missed, extra = extra,
            hands = hands,
            findings = findings.sortedByDescending { it.weight }.take(config.maxFindings),
        )
    }

    // ---------------------------------------------------------------- timing

    private fun timingFindings(hand: Hand, samples: List<Sample>, barName: (Int) -> Int): List<Finding> {
        val out = ArrayList<Finding>()
        val withBar = samples.filter { it.measure != null }
        if (withBar.isEmpty()) {
            // No bar information at all: only a whole-run lean.
            val mean = samples.sumOf { it.t } / samples.size
            if (samples.size >= config.minHandNotes && abs(mean) >= config.handBiasMs) {
                out += Finding.HandTiming(hand, dir(mean), abs(mean).roundToInt(), null, samples.size, weight(mean, samples.size))
            }
            return out
        }
        val minBar = withBar.minOf { it.measure!! }
        val maxBar = withBar.maxOf { it.measure!! }
        val span = maxBar - minBar + 1
        val barsWithData = withBar.mapTo(HashSet()) { it.measure!! }.size

        // Whole hand, per bar.
        val handCells = cells(withBar, minBar, span) { true }
        var handFinding: Finding.HandTiming? = null
        for (sign in SIGNS) {
            val seg = bestSegment(handCells, sign) ?: continue
            val inSeg = withBar.filter { it.measure!! - minBar in seg.first..seg.last }
            if (inSeg.size < config.minHandNotes) continue
            val mean = inSeg.sumOf { it.t } / inSeg.size
            if (sign * mean < config.handBiasMs) continue
            // A broad lean needs at least two beats leaning the same way, otherwise it's a beat finding.
            val beatsLeaning = inSeg.groupBy { it.beat ?: 0 }.count { (_, l) -> l.size >= 2 && sign * l.sumOf { it.t } / l.size >= 15.0 }
            if (inSeg.any { it.beat != null } && beatsLeaning < 2) continue
            val bars = rangeOrNull(seg, minBar, barsWithData, inSeg, barName)
            val f = Finding.HandTiming(hand, dir(mean), abs(mean).roundToInt(), bars, inSeg.size, weight(mean, inSeg.size))
            if (handFinding == null || f.weight > handFinding.weight) handFinding = f
        }
        handFinding?.let { out += it }

        // Per beat.
        val beats = withBar.mapNotNullTo(sortedSetOf()) { it.beat }
        val beatFindings = ArrayList<Finding.BeatTiming>()
        for (beat in beats) {
            val beatCells = cells(withBar, minBar, span) { it.beat == beat }
            for (sign in SIGNS) {
                val seg = bestSegment(beatCells, sign) ?: continue
                val range = seg.first..seg.last
                val inSeg = withBar.filter { it.beat == beat && it.measure!! - minBar in range }
                if (inSeg.size < config.minBeatNotes) continue
                val mean = inSeg.sumOf { it.t } / inSeg.size
                if (sign * mean < config.beatBiasMs) continue
                val consistent = inSeg.count { sign * it.t > 0 }.toDouble() / inSeg.size
                if (consistent < 0.6) continue
                val others = withBar.filter { it.beat != beat && it.measure!! - minBar in range }
                if (others.isNotEmpty()) {
                    val otherMean = others.sumOf { it.t } / others.size
                    if (sign * (mean - otherMean) < config.beatSpecificityMs) continue
                }
                val beatBars = withBar.filter { it.beat == beat }.mapTo(HashSet()) { it.measure!! }.size
                val bars = rangeOrNull(seg, minBar, beatBars, inSeg, barName)
                beatFindings += Finding.BeatTiming(hand, beat, dir(mean), abs(mean).roundToInt(), bars, inSeg.size, weight(mean, inSeg.size) * 1.15)
            }
        }
        out += beatFindings.sortedByDescending { it.weight }.take(2)

        // Unsteady: wide scatter around this hand's own mean.
        if (samples.size >= 8) {
            val mean = samples.sumOf { it.t } / samples.size
            val sd = sqrt(samples.sumOf { (it.t - mean) * (it.t - mean) } / samples.size)
            if (sd >= config.unsteadySpreadMs) out += Finding.Unsteady(hand, sd.roundToInt(), weight = sd / config.unsteadySpreadMs * 0.8)
        }
        return out
    }

    /** Mean signed error per bar offset (NaN = no data) for samples matching [include]. */
    private inline fun cells(samples: List<Sample>, minBar: Int, span: Int, include: (Sample) -> Boolean): DoubleArray {
        val sum = DoubleArray(span)
        val count = IntArray(span)
        for (s in samples) if (include(s)) { val i = s.measure!! - minBar; sum[i] += s.t; count[i]++ }
        return DoubleArray(span) { if (count[it] == 0) Double.NaN else sum[it] / count[it] }
    }

    /** Maximum-sum contiguous segment of bars leaning in direction [sign]; null if nothing leans. */
    private fun bestSegment(cells: DoubleArray, sign: Int): IntRange? {
        var best = 0.0; var bestStart = -1; var bestEnd = -1
        var cur = 0.0; var curStart = 0
        for (i in cells.indices) {
            val c = cells[i]
            val v = if (c.isNaN()) -config.gapPenaltyMs else sign * c - config.cellThresholdMs
            if (cur <= 0.0) { cur = v; curStart = i } else cur += v
            if (cur > best) { best = cur; bestStart = curStart; bestEnd = i }
        }
        if (bestStart < 0) return null
        // Trim gap bars at the ends (they never add to the sum, but Kadane may include none; be safe).
        var s = bestStart; var e = bestEnd
        while (s < e && cells[s].isNaN()) s++
        while (e > s && cells[e].isNaN()) e--
        return s..e
    }

    private fun rangeOrNull(seg: IntRange, minBar: Int, barsWithData: Int, inSeg: List<Sample>, barName: (Int) -> Int): BarRange? {
        val coveredBars = inSeg.mapTo(HashSet()) { it.measure!! }.size
        if (barsWithData >= 4 && coveredBars >= config.throughoutFraction * barsWithData) return null
        return BarRange(barName(seg.first + minBar), barName(seg.last + minBar))
    }

    private fun driftFinding(samples: List<Sample>): List<Finding> {
        if (samples.size < 12) return emptyList()
        val ordered = if (samples.all { it.playedAt != Long.MIN_VALUE }) samples.sortedBy { it.playedAt } else samples.sortedBy { it.order }
        val third = ordered.size / 3
        val first = ordered.subList(0, third).sumOf { it.t } / third
        val last = ordered.subList(ordered.size - third, ordered.size).sumOf { it.t } / third
        val drift = last - first
        if (abs(drift) < config.driftMs) return emptyList()
        return listOf(Finding.TempoDrift(speedingUp = drift < 0, driftMs = abs(drift).roundToInt(), weight = abs(drift) / config.driftMs))
    }

    // ---------------------------------------------------------------- notes

    private fun troubleFindings(
        overallBarErrors: Map<Int, BarErrors>,
        handBarErrors: Map<Hand, Map<Int, BarErrors>>,
        barName: (Int) -> Int,
    ): List<Finding> {
        if (overallBarErrors.isEmpty()) return emptyList()
        val minBar = overallBarErrors.keys.min()
        val span = overallBarErrors.keys.max() - minBar + 1
        val values = DoubleArray(span) { i ->
            val b = overallBarErrors[i + minBar]
            if (b == null || b.expected == 0) -0.1 else (b.wrong + b.missed).toDouble() / b.expected - config.troubleRate
        }
        val out = ArrayList<Finding>()
        repeat(2) {
            var best = 0.0; var bs = -1; var be = -1; var cur = 0.0; var cs = 0
            for (i in values.indices) {
                if (cur <= 0.0) { cur = values[i]; cs = i } else cur += values[i]
                if (cur > best) { best = cur; bs = cs; be = i }
            }
            if (bs < 0) return out
            var wrong = 0; var missed = 0; var exp = 0
            val handErrors = HashMap<Hand, Int>()
            for (i in bs..be) {
                val m = i + minBar
                overallBarErrors[m]?.let { wrong += it.wrong; missed += it.missed; exp += it.expected }
                for ((h, bars) in handBarErrors) bars[m]?.let { handErrors[h] = (handErrors[h] ?: 0) + it.wrong + it.missed }
                values[i] = -1.0 // exclude from the next search
            }
            val errors = wrong + missed
            if (errors >= 3 && exp > 0) {
                val dominant = handErrors.maxByOrNull { it.value }?.takeIf { it.value >= 0.75 * errors }?.key
                val rate = errors.toDouble() / exp
                out += Finding.TroubleBars(BarRange(barName(bs + minBar), barName(be + minBar)), dominant, wrong, missed, (rate * 100).roundToInt() / 100.0, weight = errors * rate)
            }
        }
        return out
    }

    private fun handLevelFindings(hand: Hand, a: HandAcc): List<Finding> {
        val out = ArrayList<Finding>()
        if (a.velDeltaCount >= config.minHandNotes) {
            val d = (a.velDeltaSum.toDouble() / a.velDeltaCount).roundToInt()
            if (abs(d) >= config.dynamicsDelta) out += Finding.Dynamics(hand, if (d > 0) LoudnessDirection.LOUD else LoudnessDirection.SOFT, d, weight = abs(d) / 12.0 * 0.7)
        } else if (a.notes >= config.minHandNotes) {
            val loud = a.tooLoud * 100 / a.notes
            val soft = a.tooSoft * 100 / a.notes
            if (max(loud, soft) >= 30) out += Finding.Dynamics(hand, if (loud >= soft) LoudnessDirection.LOUD else LoudnessDirection.SOFT, 0, weight = max(loud, soft) / 40.0 * 0.7)
        }
        if (a.durationJudged >= config.minHandNotes) {
            val short = a.tooShort * 100 / a.durationJudged
            val long = a.tooLong * 100 / a.durationJudged
            if (short >= config.durationPercent) out += Finding.Duration(hand, tooShort = true, percent = short, weight = short / 30.0 * 0.7)
            else if (long >= config.durationPercent + 5) out += Finding.Duration(hand, tooShort = false, percent = long, weight = long / 35.0 * 0.5)
        }
        return out
    }

    private fun balanceFinding(perHand: Map<Hand, HandAcc>): Finding? {
        val l = perHand[Hand.LEFT] ?: return null
        val r = perHand[Hand.RIGHT] ?: return null
        if (l.velCount < config.minHandNotes || r.velCount < config.minHandNotes) return null
        val actualGap = l.velSum.toDouble() / l.velCount - r.velSum.toDouble() / r.velCount
        val expectedGap = if (l.expVelCount > 0 && r.expVelCount > 0) l.expVelSum.toDouble() / l.expVelCount - r.expVelSum.toDouble() / r.expVelCount else 0.0
        val gap = (actualGap - expectedGap).roundToInt()
        return if (gap >= config.balanceGap) Finding.Balance(Hand.LEFT, gap, weight = gap / 10.0 * 0.8) else null
    }

    private fun weight(mean: Double, n: Int) = abs(mean) / config.onTimeWindowMs * (0.5 + min(n, 24) / 12.0)
    private fun dir(mean: Double) = if (mean < 0) TimingDirection.EARLY else TimingDirection.LATE

    private class Sample(val hand: Hand?, val measure: Int?, val beat: Int?, val t: Double, val playedAt: Long, val order: Int)

    private class BarErrors {
        var expected = 0; var wrong = 0; var missed = 0
        fun add(isMissed: Boolean, isWrong: Boolean) { expected++; if (isMissed) missed++ else if (isWrong) wrong++ }
    }

    private class HandAcc {
        var notes = 0; var correct = 0; var wrong = 0; var missed = 0
        var timingSum = 0.0; var timingSqSum = 0.0; var timingCount = 0; var early = 0; var late = 0
        var velDeltaSum = 0L; var velDeltaCount = 0
        var velSum = 0L; var velCount = 0; var expVelSum = 0L; var expVelCount = 0
        var tooLoud = 0; var tooSoft = 0; var durationJudged = 0; var tooShort = 0; var tooLong = 0

        fun toStats(hand: Hand): HandStats {
            val mean = if (timingCount == 0) 0.0 else timingSum / timingCount
            val variance = if (timingCount == 0) 0.0 else (timingSqSum / timingCount - mean * mean).coerceAtLeast(0.0)
            return HandStats(
                hand = hand, notes = notes, correct = correct, wrong = wrong, missed = missed,
                meanTimingMs = mean.roundToInt(), spreadMs = sqrt(variance).roundToInt(),
                earlyPercent = if (timingCount == 0) 0 else early * 100 / timingCount,
                latePercent = if (timingCount == 0) 0 else late * 100 / timingCount,
                meanVelocityDelta = if (velDeltaCount == 0) 0 else (velDeltaSum.toDouble() / velDeltaCount).roundToInt(),
            )
        }
    }

    private companion object { val SIGNS = intArrayOf(-1, 1) }
}
