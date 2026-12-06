package app.keysagain.scoring

import app.keysagain.model.KeySignature
import app.keysagain.model.Mode
import app.keysagain.model.Pitch
import app.keysagain.scoring.chords.ChordIdentifier
import app.keysagain.scoring.chords.ChordQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChordIdentifierTest {
    private val cMajor = KeySignature(0, 0, Mode.MAJOR)
    private val aMinor = KeySignature(0, 0, Mode.MINOR)
    private val fMajor = KeySignature(0, -1, Mode.MAJOR)
    private val dMajor = KeySignature(0, 2, Mode.MAJOR)

    private fun notes(vararg names: String) = names.map { Pitch.parse(it) }
    private fun id(vararg names: String, key: KeySignature? = null) = ChordIdentifier.identify(notes(*names), key)
    private fun symbol(vararg names: String, key: KeySignature? = null) = id(*names, key = key)?.symbol

    @Test fun triads() {
        assertEquals("C", symbol("C4", "E4", "G4"))
        assertEquals("Am", symbol("A3", "C4", "E4"))
        assertEquals("Bdim", symbol("B3", "D4", "F4"))
        assertEquals("Caug", symbol("C4", "E4", "G#4"))
        assertEquals("Dsus2", symbol("D4", "E4", "A4"))
        assertEquals("Dsus4", symbol("D4", "G4", "A4"))
        assertEquals("E5", symbol("E2", "B2"))
    }

    @Test fun sevenths() {
        assertEquals("G7", symbol("G3", "B3", "D4", "F4"))
        assertEquals("Cmaj7", symbol("C4", "E4", "G4", "B4"))
        assertEquals("Dm7", symbol("D4", "F4", "A4", "C5"))
        assertEquals("Bm7b5", symbol("B3", "D4", "F4", "A4"))
        assertEquals("Bdim7", symbol("B3", "D4", "F4", "Ab4"))
        assertEquals("Cm(maj7)", symbol("C4", "Eb4", "G4", "B4"))
        assertEquals("G7sus4", symbol("G3", "C4", "D4", "F4"))
    }

    @Test fun sixthsAndAddedNotes() {
        assertEquals("C6", symbol("C4", "E4", "G4", "A4"))
        assertEquals("Am7", symbol("A3", "C4", "E4", "G4"))
        assertEquals("Cm6", symbol("C4", "Eb4", "G4", "A4"))
        assertEquals("Cadd9", symbol("C4", "D4", "E4", "G4"))
        assertEquals("Cmadd9", symbol("C4", "D4", "Eb4", "G4"))
        assertEquals("C6/9", symbol("C3", "E3", "G3", "A3", "D4"))
        assertEquals("G9", symbol("G2", "B2", "D3", "F3", "A3"))
        assertEquals("Cmaj9", symbol("C3", "E3", "G3", "B3", "D4"))
    }

    @Test fun inversionsAndSlashChords() {
        val first = id("E3", "G3", "C4")!!
        assertEquals("C/E", first.symbol)
        assertEquals(1, first.inversion)
        val second = id("G3", "C4", "E4")!!
        assertEquals("C/G", second.symbol)
        assertEquals(2, second.inversion)
        val third = id("F3", "G3", "B3", "D4")!!
        assertEquals("G7/F", third.symbol)
        assertEquals(3, third.inversion)
        val slash = id("D3", "C4", "E4", "G4")!!
        assertEquals("C/D", slash.symbol)
        assertTrue(slash.isSlashOverNonChordTone)
        assertEquals(-1, slash.inversion)
    }

    @Test fun omittedFifthAndDoublings() {
        val g7 = id("G2", "F3", "B3")!!
        assertEquals("G7", g7.symbol)
        assertTrue(g7.omitsFifth)
        assertEquals("C", symbol("C2", "C3", "G3", "C4", "E4", "G4", "C5"))
    }

    @Test fun nothingForSingleNotesOrClusters() {
        assertNull(id("C4"))
        assertNull(id("C4", "C5"))
        assertNull(id("C4", "C#4", "D4"))
        assertNull(ChordIdentifier.identify(emptyList()))
    }

    @Test fun spellingFollowsTheKey() {
        assertEquals("Bb", symbol("Bb3", "D4", "F4", key = fMajor))
        assertEquals("F#m", symbol("F#3", "A3", "C#4", key = dMajor))
        assertEquals("Eb", symbol("Eb3", "G3", "Bb3"))
    }

    @Test fun romanNumeralsInMajor() {
        assertEquals("I", id("C4", "E4", "G4", key = cMajor)!!.roman)
        assertEquals("ii", id("D4", "F4", "A4", key = cMajor)!!.roman)
        assertEquals("IV", id("F3", "A3", "C4", key = cMajor)!!.roman)
        assertEquals("V7", id("G3", "B3", "D4", "F4", key = cMajor)!!.roman)
        assertEquals("vi", id("A3", "C4", "E4", key = cMajor)!!.roman)
        assertEquals("vii°", id("B3", "D4", "F4", key = cMajor)!!.roman)
        assertEquals("I6", id("E3", "G3", "C4", key = cMajor)!!.roman)
        assertEquals("I64", id("G3", "C4", "E4", key = cMajor)!!.roman)
        assertEquals("V65", id("B2", "D3", "F3", "G3", key = cMajor)!!.roman)
        assertEquals("V42", id("F3", "G3", "B3", "D4", key = cMajor)!!.roman)
        assertEquals("IM7", id("C4", "E4", "G4", "B4", key = cMajor)!!.roman)
        assertEquals("ii7", id("D4", "F4", "A4", "C5", key = cMajor)!!.roman)
        assertEquals("viiø7", id("B3", "D4", "F4", "A4", key = cMajor)!!.roman)
    }

    @Test fun secondaryDominantsAndBorrowedChords() {
        assertEquals("V7/V", id("D3", "F#3", "A3", "C4", key = cMajor)!!.roman)
        assertEquals("V/vi", id("E3", "G#3", "B3", key = cMajor)!!.roman)
        assertEquals("vii°7/V", id("F#3", "A3", "C4", "Eb4", key = cMajor)!!.roman)
        assertEquals("bVI", id("Ab3", "C4", "Eb4", key = cMajor)!!.roman)
        assertEquals("bVII", id("Bb3", "D4", "F4", key = cMajor)!!.roman)
        assertEquals("iv", id("F3", "Ab3", "C4", key = cMajor)!!.roman)
        assertEquals("bII", id("Db4", "F4", "Ab4", key = cMajor)!!.roman)
    }

    @Test fun romanNumeralsInMinor() {
        assertEquals("i", id("A3", "C4", "E4", key = aMinor)!!.roman)
        assertEquals("iv", id("D4", "F4", "A4", key = aMinor)!!.roman)
        assertEquals("V", id("E3", "G#3", "B3", key = aMinor)!!.roman)
        assertEquals("V7", id("E3", "G#3", "B3", "D4", key = aMinor)!!.roman)
        assertEquals("v", id("E3", "G3", "B3", key = aMinor)!!.roman)
        assertEquals("III", id("C4", "E4", "G4", key = aMinor)!!.roman)
        assertEquals("VI", id("F3", "A3", "C4", key = aMinor)!!.roman)
        assertEquals("VII", id("G3", "B3", "D4", key = aMinor)!!.roman)
        assertEquals("vii°7", id("G#3", "B3", "D4", "F4", key = aMinor)!!.roman)
        assertEquals("ii°", id("B3", "D4", "F4", key = aMinor)!!.roman)
    }

    @Test fun tonicOfKeySignatures() {
        assertEquals(0, ChordIdentifier.tonicPc(cMajor))
        assertEquals(9, ChordIdentifier.tonicPc(aMinor))
        assertEquals(2, ChordIdentifier.tonicPc(dMajor))
        assertEquals(5, ChordIdentifier.tonicPc(fMajor))
        assertEquals(3, ChordIdentifier.tonicPc(KeySignature(0, -3, Mode.MAJOR)))
        assertEquals(6, ChordIdentifier.tonicPc(KeySignature(0, 3, Mode.MINOR)))
    }

    @Test fun everyTemplateRoundTripsInEveryKey() {
        for (q in ChordQuality.entries) for (root in 0 until 12) {
            val notes = q.intervals.map { 48 + root + it }
            val m = ChordIdentifier.identify(notes)
            assertEquals("root of $q on $root", root, m?.rootPc)
            assertEquals("quality on $root", q, m?.quality)
        }
    }
}
