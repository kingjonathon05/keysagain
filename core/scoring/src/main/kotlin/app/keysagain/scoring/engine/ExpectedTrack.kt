package app.keysagain.scoring.engine

import app.keysagain.model.Hand
import app.keysagain.model.HandsSetting
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.ScoringOptions

/**
 * The expected notes of one run, flattened into primitive arrays so matching never allocates.
 *
 * - Tied continuations are folded into the note they continue (they are not played again).
 * - Only notes starting inside the practice range are kept; notes of a hand that is not being practised
 *   go to the "excluded" arrays so playing along with them is ignored rather than flagged.
 * - Times are milliseconds at 100 % tempo, relative to the range start.
 */
internal class ExpectedTrack(score: Score, options: ScoringOptions) {
    val tempo = FastTempo(score.ticksPerQuarter, score.tempos)

    val rangeStartTick: Long
    /** Exclusive. */
    val rangeEndTick: Long
    val isLoop: Boolean
    val rangeStartMs: Double
    /** Length of the range in ms at 100 %; for a loop this is the pass length. */
    val rangeLengthMs: Double

    val size: Int
    val ids: IntArray
    val pitch: IntArray
    val startTick: LongArray
    val relMs: DoubleArray
    val durMs: DoubleArray
    /** -1 when no expected loudness is known. */
    val expVelocity: IntArray
    val measure: IntArray
    val hand: Array<Hand>
    /** -1 when unknown. */
    val finger: IntArray

    /** Chord groups (notes sharing a start tick): notes groupStart[g] until groupStart[g + 1]. */
    val groupCount: Int
    val groupStart: IntArray
    val groupOf: IntArray
    val groupIdSets: Array<Set<Int>>

    val excludedSize: Int
    val excludedPitch: IntArray
    val excludedRelMs: DoubleArray

    /** Measure lookup for extra notes: sorted start ticks -> measure index. */
    private val measureStarts: LongArray
    private val measureIndexes: IntArray
    val measureSlots: Int

    init {
        val scoreEnd = score.endTick
        val loopEnd = options.loopEndTick?.takeIf { it > 0 }
        rangeStartTick = (options.loopStartTick ?: 0L).coerceIn(0L, maxOf(0L, scoreEnd))
        isLoop = loopEnd != null && loopEnd > rangeStartTick
        rangeEndTick = if (isLoop) loopEnd!! else Long.MAX_VALUE
        rangeStartMs = tempo.tickToMs(rangeStartTick)

        val merged = mergeTies(score.notes)
        val keepHand: (Hand) -> Boolean = when (options.hands) {
            HandsSetting.BOTH -> { _ -> true }
            HandsSetting.LEFT -> { h -> h == Hand.LEFT }
            HandsSetting.RIGHT -> { h -> h == Hand.RIGHT }
        }
        val inRange = merged.filter { it.first.startTick >= rangeStartTick && it.first.startTick < rangeEndTick }
        val kept = inRange.filter { keepHand(it.first.hand) }.sortedWith(compareBy({ it.first.startTick }, { it.first.pitch }))
        val excluded = inRange.filterNot { keepHand(it.first.hand) }.sortedWith(compareBy({ it.first.startTick }, { it.first.pitch }))

        val lastEnd = merged.maxOfOrNull { it.first.startTick + it.second } ?: 0L
        val endTick = if (isLoop) rangeEndTick else maxOf(scoreEnd, lastEnd, rangeStartTick)
        rangeLengthMs = (tempo.tickToMs(endTick) - rangeStartMs).coerceAtLeast(if (isLoop) 1.0 else 0.0)

        val dyn = DynamicsLookup(score)
        size = kept.size
        ids = IntArray(size) { kept[it].first.id }
        pitch = IntArray(size) { kept[it].first.pitch }
        startTick = LongArray(size) { kept[it].first.startTick }
        relMs = DoubleArray(size) { tempo.tickToMs(kept[it].first.startTick) - rangeStartMs }
        durMs = DoubleArray(size) {
            val n = kept[it].first
            tempo.tickToMs(n.startTick + kept[it].second) - tempo.tickToMs(n.startTick)
        }
        expVelocity = IntArray(size) { kept[it].first.velocity?.coerceIn(1, 127) ?: dyn.velocityAt(kept[it].first.startTick) }
        measure = IntArray(size) { kept[it].first.measureIndex }
        hand = Array(size) { kept[it].first.hand }
        finger = IntArray(size) { kept[it].first.finger ?: -1 }

        val starts = ArrayList<Int>()
        groupOf = IntArray(size)
        for (i in 0 until size) {
            if (i == 0 || startTick[i] != startTick[i - 1]) starts += i
            groupOf[i] = starts.size - 1
        }
        groupCount = starts.size
        groupStart = IntArray(groupCount + 1) { if (it < groupCount) starts[it] else size }
        groupIdSets = Array(groupCount) { g -> (groupStart[g] until groupStart[g + 1]).map { ids[it] }.toSet() }

        excludedSize = excluded.size
        excludedPitch = IntArray(excludedSize) { excluded[it].first.pitch }
        excludedRelMs = DoubleArray(excludedSize) { tempo.tickToMs(excluded[it].first.startTick) - rangeStartMs }

        val ms = score.measures.sortedBy { it.startTick }
        measureStarts = LongArray(ms.size) { ms[it].startTick }
        measureIndexes = IntArray(ms.size) { ms[it].index }
        measureSlots = maxOf(
            (ms.maxOfOrNull { it.index } ?: -1) + 1,
            (score.notes.maxOfOrNull { it.measureIndex } ?: -1) + 1,
            1,
        )
    }

    fun msToTick(relMsValue: Double): Long = tempo.msToTick(rangeStartMs + relMsValue)

    /** Measure index containing [tick], or -1. Allocation-free. */
    fun measureAt(tick: Long): Int {
        if (measureStarts.isEmpty() || tick < measureStarts[0]) return if (measureStarts.isEmpty()) -1 else measureIndexes[0]
        var lo = 0
        var hi = measureStarts.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (measureStarts[mid] <= tick) lo = mid else hi = mid - 1
        }
        return measureIndexes[lo]
    }

    /** First index whose relMs >= [ms]. */
    fun lowerBound(ms: Double): Int {
        var lo = 0
        var hi = size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (relMs[mid] < ms) lo = mid + 1 else hi = mid
        }
        return lo
    }

    fun excludedLowerBound(ms: Double): Int {
        var lo = 0
        var hi = excludedSize
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (excludedRelMs[mid] < ms) lo = mid + 1 else hi = mid
        }
        return lo
    }

    companion object {
        /** Returns (note, totalDurationTicks) with tied continuations folded into their first note. */
        fun mergeTies(notes: List<ScoreNote>): List<Pair<ScoreNote, Long>> {
            val sorted = notes.sortedWith(compareBy({ it.startTick }, { it.pitch }))
            val out = ArrayList<Pair<ScoreNote, Long>>(sorted.size)
            val durations = ArrayList<Long>(sorted.size)
            // Last kept note index per (hand, pitch), to attach continuations.
            val last = HashMap<Int, Int>()
            for (n in sorted) {
                val key = n.hand.ordinal * 128 + n.pitch
                val prev = last[key]
                if (n.tiedFromPrevious && prev != null) {
                    val p = out[prev].first
                    val end = p.startTick + durations[prev]
                    // Accept small gaps/overlaps from imprecise sources.
                    if (kotlin.math.abs(end - n.startTick) <= maxOf(1L, n.durationTicks / 8)) {
                        durations[prev] = (n.startTick + n.durationTicks) - p.startTick
                        continue
                    }
                }
                last[key] = out.size
                out += n to n.durationTicks
                durations += n.durationTicks
            }
            return out.mapIndexed { i, pair -> pair.first to durations[i] }
        }
    }
}

/** Expected velocity from the most recent dynamic mark (pp..ff), or -1 when the score has none. */
internal class DynamicsLookup(score: Score) {
    private val ticks: LongArray
    private val velocities: IntArray

    init {
        val marks = score.dynamics.mapNotNull { m -> velocityFor(m.mark)?.let { m.tick to it } }.sortedBy { it.first }
        ticks = LongArray(marks.size) { marks[it].first }
        velocities = IntArray(marks.size) { marks[it].second }
    }

    fun velocityAt(tick: Long): Int {
        var result = -1
        for (i in ticks.indices) if (ticks[i] <= tick) result = velocities[i] else break
        return result
    }

    companion object {
        /** Standard MIDI dynamic levels (as used by notation software when exporting). */
        fun velocityFor(mark: String): Int? = when (mark.trim().lowercase().removeSuffix(".")) {
            "pppp" -> 10
            "ppp" -> 16
            "pp" -> 33
            "p" -> 49
            "mp" -> 64
            "mf" -> 80
            "f" -> 96
            "ff" -> 112
            "fff" -> 127
            "ffff" -> 127
            // Accents (sf, sfz, fp, …) only affect one note, so they don't set a lasting level.
            else -> null
        }
    }
}
