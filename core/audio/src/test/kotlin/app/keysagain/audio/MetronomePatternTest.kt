package app.keysagain.audio

import app.keysagain.model.MetronomeSettings
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class MetronomePatternTest {
    @Test fun straightQuartersAccentFirstBeatOnly() {
        val bar = MetronomePattern.mainBar(MetronomeSettings(bpm = 120.0, beatsPerBar = 4))
        assertArrayEquals(doubleArrayOf(0.0, 1.0, 2.0, 3.0), bar.positions, 1e-9)
        assertArrayEquals(intArrayOf(MetronomePattern.ACCENT, MetronomePattern.BEAT, MetronomePattern.BEAT, MetronomePattern.BEAT), bar.types)
    }

    @Test fun straightEighths() {
        val bar = MetronomePattern.mainBar(MetronomeSettings(bpm = 100.0, beatsPerBar = 2, subdivision = 2))
        assertArrayEquals(doubleArrayOf(0.0, 0.5, 1.0, 1.5), bar.positions, 1e-9)
        assertEquals(MetronomePattern.SUBDIVISION, bar.types[1])
    }

    @Test fun tripletSwingPushesOffbeatToTwoThirds() {
        val bar = MetronomePattern.mainBar(MetronomeSettings(bpm = 100.0, beatsPerBar = 1, subdivision = 2, swing = 1.0 / 3))
        assertEquals(2.0 / 3, bar.positions[1], 1e-9)
    }

    @Test fun swingAppliesToPairsInSixteenths() {
        val p = (0 until 4).map { MetronomePattern.subdivisionPosition(it, 4, 0.5) }
        assertEquals(listOf(0.0, 0.375, 0.5, 0.875), p)
    }

    @Test fun oddSubdivisionsAreNeverSwung() {
        val p = (0 until 3).map { MetronomePattern.subdivisionPosition(it, 3, 0.5) }
        assertEquals(0.0, p[0], 1e-9); assertEquals(1.0 / 3, p[1], 1e-9); assertEquals(2.0 / 3, p[2], 1e-9)
    }

    @Test fun customAccents() {
        val bar = MetronomePattern.mainBar(MetronomeSettings(bpm = 90.0, beatsPerBar = 6, accents = listOf(true, false, false, true)))
        assertArrayEquals(intArrayOf(0, 1, 1, 0, 1, 1), bar.types)
    }

    @Test fun countInIsOneClickPerBeat() {
        val bar = MetronomePattern.countInBar(MetronomeSettings(bpm = 90.0, beatsPerBar = 3, subdivision = 4))
        assertArrayEquals(doubleArrayOf(0.0, 1.0, 2.0), bar.positions, 1e-9)
        assertArrayEquals(intArrayOf(MetronomePattern.COUNT_IN_ACCENT, MetronomePattern.COUNT_IN, MetronomePattern.COUNT_IN), bar.types)
    }

    @Test fun firstBarAfterCountIn() {
        val s = MetronomeSettings(bpm = 120.0, beatsPerBar = 4, countInBars = 2)
        // 2 bars x 4 beats x 0.5 s
        assertEquals(1_000L + 4_000_000_000L, MetronomePattern.firstBarNanos(s, 1_000L))
    }

    @Test fun clickTimesDoNotDrift() {
        val s = MetronomeSettings(bpm = 97.0, beatsPerBar = 4, subdivision = 3)
        val times = MetronomePattern.clickTimes(s, 0, bars = 500)
        val beat = 60e9 / 97.0
        // The 6000th click (index 5999 = bar 499 beat 3 third triplet) is exactly where maths says.
        val expected = Math.round(499 * 4 * beat + (3 + 2.0 / 3) * beat)
        assertEquals(expected, times.last())
    }

    @Test fun limitsAreClamped() {
        val bar = MetronomePattern.mainBar(MetronomeSettings(bpm = 60.0, beatsPerBar = 40, subdivision = 20))
        assertEquals(MetronomePattern.MAX_BEATS_PER_BAR * MetronomePattern.MAX_SUBDIVISION, bar.size)
    }
}
