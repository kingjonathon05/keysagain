package app.keysagain.audio

import app.keysagain.model.MetronomeSettings

/**
 * Turns [MetronomeSettings] into one bar of click positions (in quarter-note beats from the bar start) and
 * click types, which the native metronome loops sample-accurately. Pure, so the musical maths is unit tested.
 */
object MetronomePattern {
    const val ACCENT = 0
    const val BEAT = 1
    const val SUBDIVISION = 2
    const val COUNT_IN_ACCENT = 3
    const val COUNT_IN = 4

    const val MAX_BEATS_PER_BAR = 16
    const val MAX_SUBDIVISION = 8

    class Bar(val positions: DoubleArray, val types: IntArray) {
        val size get() = positions.size
    }

    fun beatsPerBar(settings: MetronomeSettings) = settings.beatsPerBar.coerceIn(1, MAX_BEATS_PER_BAR)
    fun subdivision(settings: MetronomeSettings) = settings.subdivision.coerceIn(1, MAX_SUBDIVISION)

    /**
     * Position of subdivision [index] (0-based) inside a beat split into [subdivision] parts. With swing, every
     * second subdivision of a pair is pushed late: swing 0 = straight eighths at 0.5, swing 1/3 = triplet feel
     * at 2/3 (the long-short "shuffle"). Odd subdivisions are never swung.
     */
    fun subdivisionPosition(index: Int, subdivision: Int, swing: Double): Double {
        val s = swing.coerceIn(0.0, 0.9)
        if (subdivision % 2 != 0 || s == 0.0) return index.toDouble() / subdivision
        val pair = index / 2
        val second = index % 2
        return (2 * pair + second * (1 + s)) / subdivision
    }

    fun isAccented(settings: MetronomeSettings, beat: Int): Boolean = settings.accents.getOrElse(beat) { false }

    fun mainBar(settings: MetronomeSettings): Bar {
        val beats = beatsPerBar(settings)
        val sub = subdivision(settings)
        val positions = DoubleArray(beats * sub)
        val types = IntArray(beats * sub)
        var i = 0
        for (b in 0 until beats) {
            for (s in 0 until sub) {
                positions[i] = b + subdivisionPosition(s, sub, settings.swing)
                types[i] = when {
                    s > 0 -> SUBDIVISION
                    isAccented(settings, b) -> ACCENT
                    else -> BEAT
                }
                i++
            }
        }
        return Bar(positions, types)
    }

    /** Count-in bars click on every beat (no subdivisions), with the downbeat marked. */
    fun countInBar(settings: MetronomeSettings): Bar {
        val beats = beatsPerBar(settings)
        return Bar(DoubleArray(beats) { it.toDouble() }, IntArray(beats) { if (it == 0) COUNT_IN_ACCENT else COUNT_IN })
    }

    /** Nanoseconds per quarter-note beat. */
    fun beatNanos(bpm: Double): Double = 60e9 / bpm.coerceAtLeast(1.0)

    /** Time of the first beat after the count-in, given when bar 0 of the count-in starts. */
    fun firstBarNanos(settings: MetronomeSettings, countInStartNanos: Long): Long =
        countInStartNanos + (settings.countInBars.coerceAtLeast(0) * beatsPerBar(settings) * beatNanos(settings.bpm)).toLong()

    /** Click times in nanoseconds for the first [bars] bars after [firstBarNanos] (tests, previews, calibration). */
    fun clickTimes(settings: MetronomeSettings, firstBarNanos: Long, bars: Int): LongArray {
        val bar = mainBar(settings)
        val beat = beatNanos(settings.bpm)
        val barNanos = beat * beatsPerBar(settings)
        val out = LongArray(bar.size * bars)
        var i = 0
        for (b in 0 until bars) for (k in 0 until bar.size) {
            out[i++] = firstBarNanos + Math.round(b * barNanos + bar.positions[k] * beat)
        }
        return out
    }
}
