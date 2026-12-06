package app.keysagain.midi

import app.keysagain.midi.calibration.KeyRange
import app.keysagain.midi.calibration.LatencyCalibration
import app.keysagain.midi.calibration.VelocityCurve
import app.keysagain.model.ConnectionType
import app.keysagain.model.KeyboardProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class VelocityCurveTest {
    @Test fun mapsSoftAndLoudToTargets() {
        val c = VelocityCurve.build(25, 95)
        assertEquals(128, c.size)
        assertEquals(0, c[0])
        assertEquals(VelocityCurve.TARGET_SOFT, c[25])
        assertEquals(VelocityCurve.TARGET_LOUD, c[95])
        assertEquals(127, c[127])
    }

    @Test fun isMonotoneAndInRange() {
        for ((s, l) in listOf(1 to 127, 5 to 30, 60 to 64, 100 to 20, 40 to 127, 1 to 18)) {
            val c = VelocityCurve.build(s, l)
            for (i in 1..127) {
                assertTrue("curve($s,$l)[$i]", c[i] in 1..127)
                assertTrue("monotone($s,$l) at $i", c[i] >= c[i - 1])
            }
        }
    }

    @Test fun narrowSpanIsWidened() {
        val c = VelocityCurve.build(60, 64)
        // Without widening, 4 raw steps would cover 82 output steps.
        assertTrue(c[64] - c[60] < 40)
    }

    @Test fun lightKeyboardIsBoosted() {
        // A keyboard that only ever sends 10..60 should still reach ff.
        val c = VelocityCurve.fromSamples(listOf(8, 10, 12, 10, 11, 9), listOf(58, 60, 62, 61, 59, 60))!!
        assertEquals(VelocityCurve.TARGET_LOUD, c[60])
        assertTrue(c[10] in 28..32)
    }

    @Test fun profileUsesTheCurve() {
        val p = KeyboardProfile("k", "k", ConnectionType.USB_MIDI, velocityCurve = VelocityCurve.build(25, 95))
        assertEquals(VelocityCurve.TARGET_LOUD, p.mapVelocity(95))
        assertEquals(64, KeyboardProfile("k", "k", ConnectionType.USB_MIDI).mapVelocity(64))
    }

    @Test fun medianIgnoresZeros() {
        assertEquals(50, VelocityCurve.median(listOf(0, 40, 50, 60)))
        assertNull(VelocityCurve.median(emptyList()))
    }
}

class LatencyCalibrationTest {
    private val beat = 666_666_667L  // 90 bpm
    private fun clicks(n: Int, start: Long = 5_000_000_000L) = LongArray(n) { start + it * beat }

    @Test fun recoversConstantOffset() {
        val c = clicks(20)
        val rnd = Random(3)
        val taps = c.drop(4).map { it + 23_000_000L + ((rnd.nextDouble() * 2 - 1) * 8_000_000).toLong() }.toLongArray()
        val r = LatencyCalibration.compute(c, taps)!!
        assertEquals(23.0, r.offsetMs, 3.0)
        assertTrue(r.isConsistent)
        assertEquals(16, r.usedTaps)
    }

    @Test fun negativeOffsetWhenPlayerAnticipates() {
        val c = clicks(16)
        val taps = c.map { it - 15_000_000L }.toLongArray()
        assertEquals(-15.0, LatencyCalibration.compute(c, taps)!!.offsetMs, 0.01)
    }

    @Test fun rejectsOutliersAndDoubleHits() {
        val c = clicks(16)
        val good = c.map { it + 30_000_000L }
        val bad = listOf(c[3] + 200_000_000L, c[5] + 31_000_000L /* double hit */, c[9] - 250_000_000L)
        val r = LatencyCalibration.compute(c, (good + bad).sorted().toLongArray())!!
        assertEquals(30.0, r.offsetMs, 0.6)
        assertEquals(16, r.usedTaps)
        assertEquals(3, r.rejectedTaps)
    }

    @Test fun tooFewTapsGivesNull() {
        val c = clicks(16)
        assertNull(LatencyCalibration.compute(c, c.take(3).toLongArray()))
        assertNull(LatencyCalibration.compute(c, LongArray(0)))
    }

    @Test fun correctionMathsRoundTrips() {
        val raw = 10_000_000_000L
        val corrected = LatencyCalibration.correct(raw, 12.25)
        assertEquals(raw - 12_250_000L, corrected)
        // A tap that was 12.25 ms late lands exactly on the click once corrected.
        val c = clicks(8)
        val taps = c.map { LatencyCalibration.correct(it + 12_250_000L, 12.25) }.toLongArray()
        assertEquals(0.0, LatencyCalibration.compute(c, taps)!!.offsetMs, 0.001)
    }
}

class KeyRangeTest {
    @Test fun snapsToStandardSizes() {
        assertEquals(61, KeyRange.fromPresses(36, 96).preset?.keys)
        assertEquals(88, KeyRange.fromPresses(108, 21).preset?.keys)  // order doesn't matter
        assertEquals(76, KeyRange.fromPresses(28, 103).preset?.keys)
        // One key off (a slip) still snaps.
        val r = KeyRange.fromPresses(37, 95)
        assertEquals(61, r.preset?.keys)
        assertEquals(36, r.lowest)
        assertEquals(96, r.highest)
    }

    @Test fun transposedKeyboardKeepsItsEnds() {
        val r = KeyRange.fromPresses(48, 108)  // 61 keys shifted up an octave
        assertEquals(48, r.lowest)
        assertEquals(108, r.highest)
        assertEquals(61, r.preset?.keys)
    }

    @Test fun customRange() {
        val r = KeyRange.fromPresses(40, 70)
        assertNull(r.preset)
        assertEquals(31, r.keys)
    }
}
