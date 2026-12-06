package app.keysagain.notation

import app.keysagain.notation.engrave.DrawOp
import app.keysagain.notation.engrave.Engraver
import app.keysagain.notation.notate.Notator
import app.keysagain.notation.render.SheetLayout
import app.keysagain.testing.TestScores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngraverTest {
    private val ode = Notator.notate(TestScores.odeToJoy)

    @Test
    fun `systems cover every measure in order and fit the width`() {
        for (width in listOf(40f, 70f, 120f, 300f)) {
            val e = Engraver.engrave(ode, width)
            val measures = e.systems.flatMap { (it.firstMeasure..it.lastMeasure).toList() }
            assertEquals(ode.measures.indices.toList(), measures)
            for (s in e.systems) {
                assertTrue("width $width system ${s.index} overflows: ${s.contentRight}", s.contentRight <= width + 0.01f || s.firstMeasure == s.lastMeasure)
                for (k in 1 until s.measureLeft.size) assertEquals(s.measureRight[k - 1], s.measureLeft[k], 1e-3f)
                assertTrue(s.measureLeft.zip(s.measureRight).all { (l, r) -> r > l })
            }
            assertTrue(e.systems.zipWithNext().all { (a, b) -> a.endTick == b.startTick })
        }
        val narrow = Engraver.engrave(ode, 40f).systems.size
        val wide = Engraver.engrave(ode, 300f).systems.size
        assertTrue(narrow > wide)
        assertEquals(1, wide)
    }

    @Test
    fun `justified systems end at the right margin except a short last line`() {
        val e = Engraver.engrave(ode, 70f)
        for (s in e.systems.dropLast(1)) assertEquals(69.5f, s.contentRight, 0.05f)
    }

    @Test
    fun `cursor moves monotonically and lands on note columns`() {
        val e = Engraver.engrave(ode, 80f)
        for (s in e.systems) {
            var last = -1f
            var t = s.startTick
            while (t <= s.endTick) {
                val x = s.xForTick(t)
                assertTrue("cursor went backwards at $t", x >= last - 1e-4f)
                last = x
                t += 60
            }
        }
        val first = e.systems.first()
        val headCenter = first.headX.minOrNull()!! + 0.59f
        assertEquals(headCenter, first.xForTick(0), 0.01f)
        assertEquals(0, e.systemForTick(0))
        assertEquals(e.systems.lastIndex, e.systemForTick(ode.measures.last().startTick))
    }

    @Test
    fun `one notehead per written note and grand staff furniture`() {
        val e = Engraver.engrave(ode, 80f)
        assertEquals(TestScores.odeToJoy.notes.size, e.systems.sumOf { it.headX.size })
        assertEquals(TestScores.odeToJoy.notes.map { it.id }.toSet(), e.systems.flatMap { it.headNoteId.toList() }.toSet())
        assertEquals(2, e.staffTops.size)
        assertTrue(e.staffTops[1] - e.staffTops[0] >= 11f)
        val ops = e.systems.flatMap { it.ops }
        assertTrue(ops.any { it is DrawOp.Glyph && it.glyph == '' }) // treble clef
        assertTrue(ops.any { it is DrawOp.Glyph && it.glyph == '' }) // bass clef
        assertTrue(ops.any { it is DrawOp.Glyph && it.glyph == '' }) // brace
        // final barline: a thick line at the end of the last system
        val lastSys = e.systems.last()
        assertTrue(lastSys.ops.any { it is DrawOp.Line && it.width >= 0.5f && it.x1 > lastSys.contentRight - 1f })
    }

    @Test
    fun `eighths get beams, ties and ledger lines are drawn`() {
        val s = Fixtures.load("grand_staff_chords.musicxml")
        val e = Engraver.engrave(Notator.notate(s), 100f)
        val ops = e.systems.flatMap { it.ops }
        assertTrue(ops.any { it is DrawOp.Beam })
        val ties = Engraver.engrave(Notator.notate(Fixtures.load("ties_and_changes.musicxml")), 100f).systems.flatMap { it.ops }
        assertTrue(ties.count { it is DrawOp.Tie } >= 1)
        assertTrue(ties.any { it is DrawOp.Glyph && it.glyph == '' }.not()) // no tuplets there
        // chord symbols and dynamics are placed
        assertTrue(ops.any { it is DrawOp.Text && it.text == "G7/B" })
        assertTrue(ops.any { it is DrawOp.Glyph && it.glyph == '' }) // the m of mf
        // fingering for C5 (1) and E5 (3)
        assertEquals(setOf('', ''), e.systems.flatMap { it.fingerGlyph.toList() }.toSet())
    }

    @Test
    fun `a tie across systems is split into two arcs`() {
        val s = Fixtures.load("ties_and_changes.musicxml")
        val ns = Notator.notate(s)
        // Narrow enough that every measure is its own system.
        val e = Engraver.engrave(ns, 20f)
        assertEquals(3, e.systems.size)
        assertTrue(e.systems[1].ops.any { it is DrawOp.Tie })
        assertTrue(e.systems[2].ops.any { it is DrawOp.Tie && it.x1 < e.systems[2].contentLeft })
    }

    @Test
    fun `staff space fits the requested number of lines`() {
        val h = Engraver.vertical(ode).height
        val one = SheetLayout.staffSpace(h, 3000f, 1200f, 1, 10f)
        val two = SheetLayout.staffSpace(h, 3000f, 1200f, 2, 10f)
        assertEquals(1200f / h, one, 1e-3f)
        assertEquals(one / 2, two, 1e-3f)
        // portrait: width-limited so a line still holds a few measures
        val portrait = SheetLayout.staffSpace(h, 1080f, 2000f, 1, 10f)
        assertEquals(1080f / 36f, portrait, 1e-3f)
        // never below the minimum
        assertEquals(10f, SheetLayout.staffSpace(h, 100f, 100f, 3, 10f), 1e-3f)
    }
}
