package app.keysagain.importer

import app.keysagain.importer.common.DraftNote
import app.keysagain.importer.common.ScoreBuilder
import app.keysagain.importer.simplify.DefaultSimplifier
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.ChordSymbol
import app.keysagain.model.Hand
import app.keysagain.model.Score
import app.keysagain.model.ScoreSource
import app.keysagain.testing.TestScores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SimplifierTest {
    private val s = DefaultSimplifier()

    /** Two bars: RH octave-doubled melody with chords; LH octaves and an Alberti-ish pattern. */
    private fun busy(): Score {
        val q = 480L
        val notes = ArrayList<DraftNote>()
        val melody = listOf(76, 74, 72, 74, 76, 76, 76, 74)
        melody.forEachIndexed { i, p ->
            notes += DraftNote(p, i * q, q, Hand.RIGHT)
            notes += DraftNote(p - 12, i * q, q, Hand.RIGHT) // octave doubling
            notes += DraftNote(p - 5, i * q, q, Hand.RIGHT)  // inner chord tone
        }
        for (i in 0 until 8) {
            notes += DraftNote(36, i * q, q / 2, Hand.LEFT)
            notes += DraftNote(48, i * q, q / 2, Hand.LEFT)
            notes += DraftNote(55, i * q + q / 2, q / 2, Hand.LEFT)
        }
        return ScoreBuilder.build("busy", "Busy", notes, source = ScoreSource.MUSICXML)
            .copy(chordSymbols = listOf(ChordSymbol(0, "C")), musicXml = "<score-partwise/>")
    }

    @Test fun `full is unchanged`() { val b = busy(); assertSame(b, s.simplify(b, ArrangementLevel.FULL)) }

    @Test fun `easy keeps the melody and one bass note per half bar`() {
        val easy = s.simplify(busy(), ArrangementLevel.EASY)
        val rh = easy.notes.filter { it.hand == Hand.RIGHT }
        assertEquals(listOf(76, 74, 72, 74, 76, 76, 76, 74), rh.map { it.pitch })
        val lh = easy.notes.filter { it.hand == Hand.LEFT }
        assertEquals(4, lh.size)
        assertTrue(lh.all { it.pitch in DefaultSimplifier.EASY_LH_LOW..DefaultSimplifier.EASY_LH_HIGH })
        assertTrue(lh.all { it.durationTicks == 960L })
        assertEquals(listOf(48, 48, 48, 48), lh.map { it.pitch })
        assertEquals(busy().measures, easy.measures)
        assertEquals(busy().chordSymbols, easy.chordSymbols)
        assertEquals(null, easy.musicXml)
        assertEquals(easy.notes.indices.toList(), easy.notes.map { it.id })
    }

    @Test fun `medium thins chords to two notes without octave doublings`() {
        val med = s.simplify(busy(), ArrangementLevel.MEDIUM)
        val rhGroups = med.notes.filter { it.hand == Hand.RIGHT }.groupBy { it.startTick }
        assertTrue(rhGroups.values.all { it.size == 2 })
        assertTrue(rhGroups.values.all { g -> g.map { it.pitch % 12 }.distinct().size == 2 })
        assertEquals(listOf(76, 71), rhGroups[0L]!!.map { it.pitch }.sortedDescending())
        val lhAtZero = med.notes.filter { it.hand == Hand.LEFT && it.startTick == 0L }
        assertEquals(1, lhAtZero.size) // C2+C3 octave collapses to one note, folded up to C2 range
        assertTrue(lhAtZero.single().pitch >= 36)
    }

    @Test fun `easy builds a bass line from chord symbols when there is no left hand`() {
        val rhOnly = TestScores.cMajorScale.copy(chordSymbols = listOf(ChordSymbol(0, "C"), ChordSymbol(1920, "G7")))
        val easy = s.simplify(rhOnly, ArrangementLevel.EASY)
        val lh = easy.notes.filter { it.hand == Hand.LEFT }
        assertEquals(listOf(48 to 0L, 43 to 1920L), lh.map { it.pitch to it.startTick })
    }

    @Test fun `ode to joy easy keeps every melody note`() {
        val easy = s.simplify(TestScores.odeToJoy, ArrangementLevel.EASY)
        assertEquals(TestScores.odeToJoy.notes.filter { it.hand == Hand.RIGHT }.map { it.pitch }, easy.notes.filter { it.hand == Hand.RIGHT }.map { it.pitch })
        assertTrue(easy.notes.count { it.hand == Hand.LEFT } < TestScores.odeToJoy.notes.count { it.hand == Hand.LEFT })
    }
}
