package app.keysagain.scoring.engine

import app.keysagain.model.TempoChange

/**
 * Allocation-free tick <-> millisecond conversion (binary search over primitive arrays).
 * Mirrors [app.keysagain.model.TempoMap] but is safe to call from the per-event hot path.
 */
internal class FastTempo(ticksPerQuarter: Int, tempos: List<TempoChange>) {
    private val ticks: LongArray
    private val startMs: DoubleArray
    private val msPerTick: DoubleArray

    init {
        val tpq = ticksPerQuarter.coerceAtLeast(1)
        val sorted = tempos.filter { it.bpm > 0.0 && it.bpm.isFinite() }.sortedBy { it.tick }
        val list = if (sorted.isEmpty() || sorted.first().tick > 0L) listOf(TempoChange(0, sorted.firstOrNull()?.bpm ?: 100.0)) + sorted else sorted
        // Collapse duplicates at the same tick (last one wins).
        val dedup = ArrayList<TempoChange>(list.size)
        for (c in list) if (dedup.isNotEmpty() && dedup.last().tick == c.tick) dedup[dedup.size - 1] = c else dedup += c
        ticks = LongArray(dedup.size) { dedup[it].tick.coerceAtLeast(0) }
        msPerTick = DoubleArray(dedup.size) { 60_000.0 / dedup[it].bpm / tpq }
        startMs = DoubleArray(dedup.size)
        for (i in 1 until dedup.size) startMs[i] = startMs[i - 1] + (ticks[i] - ticks[i - 1]) * msPerTick[i - 1]
    }

    fun tickToMs(tick: Long): Double {
        var lo = 0
        var hi = ticks.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (ticks[mid] <= tick) lo = mid else hi = mid - 1
        }
        return startMs[lo] + (tick - ticks[lo]) * msPerTick[lo]
    }

    fun msToTick(ms: Double): Long {
        var lo = 0
        var hi = startMs.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (startMs[mid] <= ms + 1e-9) lo = mid else hi = mid - 1
        }
        return ticks[lo] + Math.round((ms - startMs[lo]) / msPerTick[lo])
    }
}
