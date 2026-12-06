package app.keysagain.notation

import app.keysagain.model.Hand
import app.keysagain.model.Measure
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.TempoChange
import app.keysagain.model.TimeSignature
import app.keysagain.notation.render.FallingModel
import app.keysagain.notation.render.KeyboardGeometry
import app.keysagain.notation.render.TickClock
import app.keysagain.testing.TestScores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderMathTest {

    @Test
    fun `61-key keyboard geometry`() {
        val g = KeyboardGeometry(36, 96)
        assertEquals(36, g.whiteCount)
        assertEquals(0f, g.left[36], 1e-6f)
        assertEquals(1f, g.right[96], 1e-6f)
        for (n in 36..96) assertTrue(g.contains(n))
        assertFalse(g.contains(35))
        // white key at the bottom, black key at the top of the same x
        val cSharpX = (g.left[37] + g.right[37]) / 2
        assertEquals(37, g.keyAt(cSharpX, 0.3f))
        assertTrue(g.keyAt(cSharpX, 0.9f) in setOf(36, 38))
        assertEquals(60, g.keyAt((g.left[60] + g.right[60]) / 2, 0.95f))
        assertEquals(-1, g.keyAt(1.2f, 0.5f))
        // black keys are narrower than white keys and never overlap each other
        assertTrue(g.right[37] - g.left[37] < g.whiteWidth)
        assertTrue(g.right[37] <= g.left[39])
    }

    @Test
    fun `keyboard that starts and ends on black keys pads with whites`() {
        val g = KeyboardGeometry(61, 70)
        assertEquals(60, g.firstWhite)
        assertEquals(71, g.lastWhite)
        assertTrue(g.contains(61) && g.contains(70))
    }

    @Test
    fun `tick clock agrees with the model tempo map`() {
        val tempos = listOf(TempoChange(0, 120.0), TempoChange(1920, 60.0), TempoChange(3840, 90.0))
        val clock = TickClock(480, tempos)
        val map = app.keysagain.model.TempoMap(480, tempos)
        for (t in listOf(0L, 100L, 1920L, 2500L, 3840L, 10_000L)) assertEquals(map.tickToMs(t), clock.ms(t), 1e-6)
        assertEquals(2000.0, clock.ms(1920), 1e-9)
    }

    @Test
    fun `falling model merges tie chains and maps every id`() {
        val notes = listOf(
            ScoreNote(0, 60, 0, 960, Hand.RIGHT, measureIndex = 0),
            ScoreNote(1, 60, 960, 960, Hand.RIGHT, measureIndex = 0, tiedFromPrevious = true),
            ScoreNote(2, 48, 0, 1920, Hand.LEFT, measureIndex = 0, finger = 5),
        ).sortedWith(compareBy({ it.startTick }, { it.pitch }))
        val s = Score("t", "t", notes = notes, measures = listOf(Measure(0, 1, 0, 1920, TimeSignature(4, 4))), tempos = listOf(TempoChange(0, 60.0)))
        val m = FallingModel(s)
        assertEquals(2, m.size)
        val c = (0 until m.size).first { m.pitch[it] == 60 }
        assertEquals(0.0, m.startMs[c], 1e-9)
        assertEquals(4000.0, m.endMs[c], 1e-6)
        assertEquals(m.indexOfId[0], m.indexOfId[1])
        assertEquals(5, m.finger[(0 until m.size).first { m.pitch[it] == 48 }])
        assertEquals(4000.0, m.maxDurMs, 1e-6)
    }

    @Test
    fun `visible window search skips finished notes`() {
        val m = FallingModel(TestScores.cMajorScale)
        val ms = m.startMs
        val i = m.firstVisible(ms[5])
        assertTrue(i <= 5)
        assertTrue(m.endMs.withIndex().filter { it.index < i }.all { it.value < ms[5] })
    }
}
