package app.keysagain.importer

import app.keysagain.importer.posture.HandLandmark
import app.keysagain.importer.posture.PostureAnalyzer
import app.keysagain.importer.posture.PostureIssue
import app.keysagain.importer.posture.PostureReading
import app.keysagain.importer.posture.PostureSmoother
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Synthetic hands in world coordinates (metres): y points down, fingers point toward -z (toward the camera on the
 * music rest). Joint flexion bends fingers downward.
 */
class PostureAnalyzerTest {
    private class Hand(val lm: FloatArray = FloatArray(HandLandmark.COUNT * 3)) {
        fun set(i: Int, x: Double, y: Double, z: Double) { lm[i * 3] = x.toFloat(); lm[i * 3 + 1] = y.toFloat(); lm[i * 3 + 2] = z.toFloat() }
        fun get(i: Int) = Triple(lm[i * 3].toDouble(), lm[i * 3 + 1].toDouble(), lm[i * 3 + 2].toDouble())
    }

    private fun hand(pipFlex: Double = 45.0, dipFlex: Double = 30.0, wristY: Double = 0.0, thumb: String = "relaxed"): FloatArray {
        val h = Hand()
        h.set(HandLandmark.WRIST, 0.0, wristY, 0.0)
        val mcpX = doubleArrayOf(-0.03, -0.01, 0.01, 0.03)
        val mcpZ = doubleArrayOf(-0.09, -0.095, -0.09, -0.08)
        for (f in 0 until 4) {
            val base = HandLandmark.INDEX_MCP + 4 * f
            h.set(base, mcpX[f], 0.0, mcpZ[f])
            var angle = 15.0 // proximal phalanx slopes slightly down
            var (x, y, z) = h.get(base)
            val lengths = doubleArrayOf(0.045, 0.026, 0.02)
            for (seg in 0 until 3) {
                if (seg == 1) angle += pipFlex
                if (seg == 2) angle += dipFlex
                val r = Math.toRadians(angle)
                y += lengths[seg] * sin(r); z -= lengths[seg] * cos(r)
                h.set(base + seg + 1, x, y, z)
            }
        }
        h.set(HandLandmark.THUMB_CMC, -0.025, 0.01, -0.025)
        val dirs = if (thumb == "relaxed") {
            listOf(doubleArrayOf(-0.4, 0.3, -1.0), doubleArrayOf(-0.2, 0.7, -1.0), doubleArrayOf(-0.05, 1.2, -0.8))
        } else {
            listOf(doubleArrayOf(-1.0, 0.05, -0.1), doubleArrayOf(-1.0, 0.05, -0.1), doubleArrayOf(-1.0, 0.06, -0.1))
        }
        val lens = doubleArrayOf(0.035, 0.03, 0.025)
        var (x, y, z) = h.get(HandLandmark.THUMB_CMC)
        for (s in 0 until 3) {
            val d = dirs[s]; val n = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
            x += lens[s] * d[0] / n; y += lens[s] * d[1] / n; z += lens[s] * d[2] / n
            h.set(HandLandmark.THUMB_MCP + s, x, y, z)
        }
        return h.lm
    }

    private val analyzer = PostureAnalyzer()
    private fun issues(lm: FloatArray) = PostureIssue.fromMask(analyzer.analyze(lm, 0, PostureReading()))

    @Test fun `good hand has no issues`() {
        val reading = PostureReading()
        assertEquals(0, analyzer.analyze(hand(), 0, reading))
        assertEquals(75f, reading.fingerBend[1], 0.5f)
        assertTrue(reading.thumbSplayDeg < 60f)
    }

    @Test fun `straight fingers are flat`() = assertEquals(listOf(PostureIssue.FLAT_FINGERS), issues(hand(pipFlex = 5.0, dipFlex = 3.0)))

    @Test fun `wrist below the knuckles is collapsed`() = assertEquals(listOf(PostureIssue.COLLAPSED_WRIST), issues(hand(wristY = 0.04)))

    @Test fun `stiff outstretched thumb is tense`() = assertEquals(listOf(PostureIssue.TENSE_THUMB), issues(hand(thumb = "tense")))

    @Test fun `several issues at once`() =
        assertEquals(PostureIssue.entries.toList(), issues(hand(pipFlex = 2.0, dipFlex = 2.0, wristY = 0.05, thumb = "tense")))

    @Test fun `offset into a two-hand buffer`() {
        val buf = FloatArray(2 * HandLandmark.COUNT * 3)
        hand(pipFlex = 4.0, dipFlex = 4.0).copyInto(buf, HandLandmark.COUNT * 3)
        assertEquals(PostureIssue.FLAT_FINGERS.bit, analyzer.analyze(buf, HandLandmark.COUNT * 3, PostureReading()))
    }

    @Test fun `smoother needs a sustained issue and has hysteresis`() {
        val s = PostureSmoother(window = 10, onFraction = 0.6f, offFraction = 0.3f)
        val bit = PostureIssue.FLAT_FINGERS.bit
        repeat(5) { s.update(bit) }
        assertEquals(0, s.current)
        repeat(1) { s.update(bit) }
        assertEquals(bit, s.current)
        repeat(3) { s.update(0) } // 6 of the last 10 frames flagged... still above off threshold
        assertEquals(bit, s.current)
        repeat(4) { s.update(0) }
        assertEquals(0, s.current)
    }
}
