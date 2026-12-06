package app.keysagain.midi.calibration

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Builds a keyboard's 128-entry velocity curve (KeyboardProfile.velocityCurve) from the player's softest and
 * loudest playing, so "soft" and "loud" mean the same thing on every keyboard: the softest playing maps to
 * [TARGET_SOFT] (pp) and the loudest to [TARGET_LOUD] (ff), with a smooth monotone curve (Fritsch-Carlson
 * cubic) in between and towards the ends.
 */
object VelocityCurve {
    const val TARGET_SOFT = 30
    const val TARGET_LOUD = 112
    /** Soft and loud must be at least this far apart, or the curve would be absurdly steep. */
    const val MIN_SPAN = 16

    val IDENTITY: List<Int> = List(128) { it }

    /** Median of the samples, ignoring zeros. */
    fun median(samples: List<Int>): Int? {
        val s = samples.filter { it in 1..127 }.sorted()
        if (s.isEmpty()) return null
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2] + 1) / 2
    }

    fun fromSamples(soft: List<Int>, loud: List<Int>): List<Int>? {
        val s = median(soft) ?: return null
        val l = median(loud) ?: return null
        return build(s, l)
    }

    /** Curve mapping raw [softRaw] -> TARGET_SOFT and raw [loudRaw] -> TARGET_LOUD. Entry 0 stays 0. */
    fun build(softRaw: Int, loudRaw: Int): List<Int> {
        var soft = minOf(softRaw, loudRaw).coerceIn(1, 126)
        var loud = maxOf(softRaw, loudRaw).coerceIn(2, 127)
        if (loud - soft < MIN_SPAN) {
            // Widen symmetrically around the middle, staying inside 1..127.
            val mid = (soft + loud) / 2.0
            soft = (mid - MIN_SPAN / 2.0).roundToInt().coerceIn(1, 127 - MIN_SPAN)
            loud = soft + MIN_SPAN
        }
        val xs = ArrayList<Double>(4)
        val ys = ArrayList<Double>(4)
        fun add(x: Int, y: Int) {
            if (xs.isNotEmpty() && x.toDouble() <= xs.last()) { ys[ys.size - 1] = maxOf(ys.last(), y.toDouble()); return }
            xs += x.toDouble(); ys += y.toDouble()
        }
        add(0, 0)
        add(soft, TARGET_SOFT)
        add(loud, TARGET_LOUD)
        add(127, 127)
        val f = MonotoneCubic(xs.toDoubleArray(), ys.toDoubleArray())
        val out = IntArray(128)
        var prev = 0
        for (r in 1..127) {
            val v = f(r.toDouble()).roundToInt().coerceIn(1, 127)
            out[r] = maxOf(prev, v)
            prev = out[r]
        }
        return out.toList()
    }

    /** Fritsch-Carlson monotone cubic interpolation: never overshoots, so the curve never goes backwards. */
    class MonotoneCubic(private val x: DoubleArray, private val y: DoubleArray) {
        private val m = DoubleArray(x.size)

        init {
            val n = x.size
            require(n >= 2)
            val d = DoubleArray(n - 1) { (y[it + 1] - y[it]) / (x[it + 1] - x[it]) }
            m[0] = d[0]
            m[n - 1] = d[n - 2]
            for (i in 1 until n - 1) m[i] = if (d[i - 1] * d[i] <= 0) 0.0 else (d[i - 1] + d[i]) / 2
            for (i in 0 until n - 1) {
                if (abs(d[i]) < 1e-12) { m[i] = 0.0; m[i + 1] = 0.0; continue }
                val a = m[i] / d[i]
                val b = m[i + 1] / d[i]
                val h = a * a + b * b
                if (h > 9) {
                    val t = 3 / Math.sqrt(h)
                    m[i] = t * a * d[i]
                    m[i + 1] = t * b * d[i]
                }
            }
        }

        operator fun invoke(v: Double): Double {
            if (v <= x[0]) return y[0]
            if (v >= x[x.size - 1]) return y[y.size - 1]
            var k = 0
            while (v > x[k + 1]) k++
            val h = x[k + 1] - x[k]
            val t = (v - x[k]) / h
            val t2 = t * t
            val t3 = t2 * t
            return (2 * t3 - 3 * t2 + 1) * y[k] + (t3 - 2 * t2 + t) * h * m[k] + (-2 * t3 + 3 * t2) * y[k + 1] + (t3 - t2) * h * m[k + 1]
        }
    }
}
