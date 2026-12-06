package app.keysagain.learn.practice

import app.keysagain.model.Score
import app.keysagain.model.TempoChange

/**
 * Allocation-free tick <-> millisecond conversion for a score's tempo map. Used on per-frame paths
 * (falling-notes position) and per-note paths (expected times), where [app.keysagain.model.TempoMap]'s
 * list scans would allocate.
 */
class TickClock(private val tpq: Int, tempos: List<TempoChange>) {
    constructor(score: Score) : this(score.ticksPerQuarter, score.tempos)

    private val ticks: LongArray
    private val startMs: DoubleArray
    private val msPerTick: DoubleArray

    init {
        val sorted = tempos.sortedBy { it.tick }.let { if (it.isEmpty() || it.first().tick != 0L) listOf(TempoChange(0, 100.0)) + it else it } // same default as TempoMap
        ticks = LongArray(sorted.size) { sorted[it].tick }
        msPerTick = DoubleArray(sorted.size) { 60_000.0 / sorted[it].bpm.coerceAtLeast(1.0) / tpq }
        startMs = DoubleArray(sorted.size)
        for (i in 1 until sorted.size) startMs[i] = startMs[i - 1] + (ticks[i] - ticks[i - 1]) * msPerTick[i - 1]
    }

    val initialBpm: Double get() = 60_000.0 / msPerTick[0] / tpq

    /** Quarter-note bpm in force at [tick]. */
    fun bpmAt(tick: Long): Double = 60_000.0 / msPerTick[segmentForTick(tick)] / tpq

    fun tickToMs(tick: Long): Double {
        val i = segmentForTick(tick)
        return startMs[i] + (tick - ticks[i]) * msPerTick[i]
    }

    /** Negative [ms] extrapolates backwards at the opening tempo (used for count-ins). */
    fun msToTick(ms: Double): Long {
        var lo = 0
        var hi = startMs.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (startMs[mid] <= ms) lo = mid else hi = mid - 1
        }
        return ticks[lo] + Math.round((ms - startMs[lo]) / msPerTick[lo])
    }

    private fun segmentForTick(tick: Long): Int {
        var lo = 0
        var hi = ticks.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (ticks[mid] <= tick) lo = mid else hi = mid - 1
        }
        return lo
    }
}
