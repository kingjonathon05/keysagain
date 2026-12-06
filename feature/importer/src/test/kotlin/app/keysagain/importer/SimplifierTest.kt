package app.keysagain.importer

import app.keysagain.importer.common.DraftNote
import app.keysagain.importer.common.ScoreBuilder
import app.keysagain.importer.simplify.ContentSimplifier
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

/** The importer's Simplifier seam, now backed by :core:content's ArrangementSimplifier. */
class SimplifierTest {
    private val s = ContentSimplifier()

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

    @Test fun `easy keeps the melody and thins the left hand`() {
        val b = busy()
        val easy = s.simplify(b, ArrangementLevel.EASY)
        assertEquals(listOf(76, 74, 72, 74, 76, 76, 76, 74), easy.notes.filter { it.hand == Hand.RIGHT }.map { it.pitch })
        val lh = easy.notes.filter { it.hand == Hand.LEFT }
        assertTrue(lh.isNotEmpty() && lh.size < b.notes.count { it.hand == Hand.LEFT })
        assertEquals(b.id, easy.id)
        assertEquals(b.title, easy.title)
        assertEquals(b.measures.size, easy.measures.size)
        assertEquals(b.chordSymbols, easy.chordSymbols)
    }

    @Test fun `medium thins chords to at most two notes per hand without octave doublings`() {
        val med = s.simplify(busy(), ArrangementLevel.MEDIUM)
        val rhGroups = med.notes.filter { it.hand == Hand.RIGHT }.groupBy { it.startTick }
        assertTrue(rhGroups.values.all { it.size <= 2 })
        assertTrue(rhGroups.values.all { g -> g.map { it.pitch % 12 }.distinct().size == g.size })
        assertEquals(76, rhGroups[0L]!!.maxOf { it.pitch })
    }

    @Test fun `easy builds a bass line from chord symbols when there is no left hand`() {
        val rhOnly = TestScores.cMajorScale.copy(chordSymbols = listOf(ChordSymbol(0, "C"), ChordSymbol(1920, "G7")))
        val easy = s.simplify(rhOnly, ArrangementLevel.EASY)
        val lh = easy.notes.filter { it.hand == Hand.LEFT }
        assertTrue(lh.isNotEmpty())
        assertEquals(0, lh.first { it.startTick == 0L }.pitch % 12)
        assertEquals(7, lh.first { it.startTick >= 1920L }.pitch % 12)
    }

    @Test fun `ode to joy easy keeps every melody note`() {
        val easy = s.simplify(TestScores.odeToJoy, ArrangementLevel.EASY)
        assertEquals(TestScores.odeToJoy.notes.filter { it.hand == Hand.RIGHT }.map { it.pitch }, easy.notes.filter { it.hand == Hand.RIGHT }.map { it.pitch })
        assertTrue(easy.notes.count { it.hand == Hand.LEFT } < TestScores.odeToJoy.notes.count { it.hand == Hand.LEFT })
    }
}
