package app.keysagain.learn

import app.keysagain.learn.music.Chord
import app.keysagain.learn.music.ChordIdentifier
import app.keysagain.learn.music.ChordQuality
import app.keysagain.learn.music.Key
import app.keysagain.learn.music.Notes
import app.keysagain.learn.music.RomanNumerals
import app.keysagain.learn.music.Voicing
import app.keysagain.model.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicTheoryTest {
    @Test fun keySignatures() {
        assertEquals(0, Key(0, Mode.MAJOR).fifths)
        assertEquals(1, Key(7, Mode.MAJOR).fifths)
        assertEquals(-1, Key(5, Mode.MAJOR).fifths)
        assertEquals(-3, Key(3, Mode.MAJOR).fifths) // Eb
        assertEquals(5, Key(11, Mode.MAJOR).fifths) // B
        assertEquals(0, Key(9, Mode.MINOR).fifths) // A minor
        assertEquals(-6, Key(3, Mode.MINOR).fifths) // Eb minor
        assertEquals(24, Key.ALL.size)
        assertEquals(24, Key.ALL.map { it.id() }.toSet().size)
        for (k in Key.ALL) assertEquals(k, Key.fromId(k.id()))
        assertEquals(Key(2, Mode.MAJOR), Key.forFifths(2, Mode.MAJOR))
        assertEquals(Key(4, Mode.MINOR), Key.forFifths(1, Mode.MINOR))
        assertEquals("Bb major", Key(10, Mode.MAJOR).name)
    }

    @Test fun identifiesChordsAndInversions() {
        assertEquals("C", ChordIdentifier.identify(listOf(60, 64, 67))!!.chord.symbol())
        assertEquals("Am7", ChordIdentifier.identify(listOf(57, 60, 64, 67))!!.chord.symbol())
        val g7b = ChordIdentifier.identify(listOf(47, 50, 53, 55))!!.chord
        assertEquals("G7/B", g7b.symbol())
        assertEquals(1, g7b.inversion)
        val noFifth = ChordIdentifier.identify(listOf(48, 52, 59))!!
        assertEquals(ChordQuality.MAJOR7, noFifth.chord.quality)
        assertTrue(!noFifth.exact)
        assertNull(ChordIdentifier.identify(listOf(60)))
        assertNull(ChordIdentifier.identify(listOf(60, 72)))
    }

    @Test fun romanNumerals() {
        val c = Key(0, Mode.MAJOR)
        assertEquals("V7", ChordIdentifier.romanNumeral(Chord(7, ChordQuality.DOMINANT7), c))
        assertEquals("ii", ChordIdentifier.romanNumeral(Chord(2, ChordQuality.MINOR), c))
        assertEquals("vii°", ChordIdentifier.romanNumeral(Chord(11, ChordQuality.DIMINISHED), c))
        assertEquals("bVII", ChordIdentifier.romanNumeral(Chord(10, ChordQuality.MAJOR), c))
        assertEquals("I6", ChordIdentifier.romanNumeral(Chord(0, ChordQuality.MAJOR, bass = 4), c))
        val diatonic = (0..6).map { ChordIdentifier.diatonic(c, it).symbol() }
        assertEquals(listOf("C", "Dm", "Em", "F", "G", "Am", "Bdim"), diatonic)
        assertEquals("G7", ChordIdentifier.diatonic(c, 4, seventh = true).symbol())
        assertEquals(Chord(7, ChordQuality.DOMINANT7), RomanNumerals.parse("V7", c))
        assertEquals(Chord(10, ChordQuality.MAJOR), RomanNumerals.parse("bVII", c))
        assertEquals(Chord(2, ChordQuality.MINOR7), RomanNumerals.parse("ii7", c))
    }

    @Test fun parsesChordSymbols() {
        assertEquals(Chord(6, ChordQuality.HALF_DIMINISHED7), Chord.parse("F#m7b5"))
        assertEquals(Chord(10, ChordQuality.DOMINANT7), Chord.parse("Bb7"))
        assertEquals(Chord(7, ChordQuality.MAJOR, bass = 11), Chord.parse("G/B"))
        assertEquals(Chord(0, ChordQuality.MAJOR7), Chord.parse("Cmaj7"))
        assertEquals(Chord(3, ChordQuality.MINOR), Chord.parse("Ebm"))
        assertNull(Chord.parse("H7"))
        for (q in ChordQuality.entries) for (root in 0 until 12) {
            val ch = Chord(root, q)
            assertEquals("round trip ${ch.symbol()}", ch, Chord.parse(ch.symbol()))
        }
    }

    @Test fun voicingMovesSmoothly() {
        val c = Chord(0, ChordQuality.MAJOR)
        val f = Chord(5, ChordQuality.MAJOR)
        val cv = Voicing.nearest(c, null, 64)
        val fv = Voicing.nearest(f, cv, 64)
        val moved = fv.sumOf { p -> cv.minOf { kotlin.math.abs(it - p) } }
        assertTrue("moved $moved", moved <= 4)
        assertNotNull(Notes.parsePc("Bb").takeIf { it == 10 })
    }
}
