package app.keysagain.midi.calibration

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Latency calibration: the player taps along to clicks whose real presentation times (speaker time on the
 * System.nanoTime() clock) are known. Each tap is paired with its nearest click; the robust mean of
 * (tap - click) is the input path's offset, saved as KeyboardProfile.latencyOffsetMs and later subtracted from
 * every raw timestamp.
 */
object LatencyCalibration {
    const val MIN_TAPS = 6
    /** Taps further than this from the median error are treated as mistakes. */
    const val OUTLIER_MS = 60.0

    data class Result(
        val offsetMs: Double,
        val stdDevMs: Double,
        val usedTaps: Int,
        val rejectedTaps: Int,
    ) {
        /** Under ~15 ms spread means the player was steady enough for the offset to be trusted. */
        val isConsistent get() = stdDevMs <= 25.0
    }

    /**
     * [clicksNanos] ascending click times, [tapsNanos] raw tap times. Returns null when fewer than [MIN_TAPS]
     * usable taps remain.
     */
    fun compute(clicksNanos: LongArray, tapsNanos: LongArray): Result? {
        if (clicksNanos.size < 2 || tapsNanos.isEmpty()) return null
        val sortedClicks = clicksNanos.sortedArray()
        val interval = (sortedClicks.last() - sortedClicks.first()).toDouble() / (sortedClicks.size - 1)
        // Pair each tap with its nearest click; a tap nearly half a beat away is ambiguous and dropped.
        val clickOf = IntArray(tapsNanos.size) { -1 }
        val errOf = DoubleArray(tapsNanos.size)
        val all = ArrayList<Double>(tapsNanos.size)
        for ((i, tap) in tapsNanos.withIndex()) {
            val idx = nearest(sortedClicks, tap)
            val errNanos = (tap - sortedClicks[idx]).toDouble()
            if (abs(errNanos) > interval * 0.45) continue
            clickOf[i] = idx
            errOf[i] = errNanos / 1e6
            all += errOf[i]
        }
        if (all.size < MIN_TAPS) return null
        // Several taps on one click (a double hit or a stray key): keep the one most like the others.
        val typical = median(all)
        val best = HashMap<Int, Double>()
        for (i in tapsNanos.indices) {
            val c = clickOf[i]
            if (c < 0) continue
            val prev = best[c]
            if (prev == null || abs(errOf[i] - typical) < abs(prev - typical)) best[c] = errOf[i]
        }
        val errors = ArrayList(best.values)
        if (errors.size < MIN_TAPS) return null
        val med = median(errors)
        val kept = errors.filter { abs(it - med) <= OUTLIER_MS }
        if (kept.size < MIN_TAPS) return null
        val mean = kept.average()
        val sd = sqrt(kept.sumOf { (it - mean) * (it - mean) } / kept.size)
        return Result(offsetMs = mean, stdDevMs = sd, usedTaps = kept.size, rejectedTaps = tapsNanos.size - kept.size)
    }

    /** Corrected timestamp for a raw one, given a profile offset (what the pipeline does). */
    fun correct(rawNanos: Long, offsetMs: Double): Long = rawNanos - (offsetMs * 1_000_000.0).toLong()

    private fun nearest(sorted: LongArray, t: Long): Int {
        var i = java.util.Arrays.binarySearch(sorted, t)
        if (i >= 0) return i
        i = -i - 1
        if (i == 0) return 0
        if (i >= sorted.size) return sorted.size - 1
        return if (t - sorted[i - 1] <= sorted[i] - t) i - 1 else i
    }

    private fun median(v: List<Double>): Double {
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }
}
