package app.keysagain.importer

import app.keysagain.importer.leadsheet.ChordParseException
import app.keysagain.importer.leadsheet.ChordSymbols
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChordSymbolsTest {
    private fun pcs(s: String) = ChordSymbols.parse(s).let { c -> c.intervals.map { (c.root + it) % 12 }.toSet() }

    @Test fun `major minor and sevenths`() {
        assertEquals(setOf(0, 4, 7), pcs("C"))
        assertEquals(setOf(9, 0, 4), pcs("Am"))
        assertEquals(setOf(7, 11, 2, 5), pcs("G7"))
        assertEquals(setOf(5, 9, 0, 4), pcs("Fmaj7"))
        assertEquals(setOf(2, 5, 9, 0), pcs("Dm7"))
        assertEquals(setOf(2, 5, 9, 0), pcs("Dmin7"))
        assertEquals(setOf(2, 5, 9, 0), pcs("D-7"))
    }

    @Test fun `accidentals and spelling`() {
        val bb = ChordSymbols.parse("Bbmaj7")
        assertEquals(10, bb.root); assertTrue(bb.rootUsesFlat)
        val fs = ChordSymbols.parse("F#m7b5")
        assertEquals(6, fs.root); assertEquals(listOf(0, 3, 6, 10), fs.intervals); assertFalse(fs.rootUsesFlat)
        assertTrue(ChordSymbols.parse("Ebm").isMinor)
    }

    @Test fun `slash chords keep the bass`() {
        val c = ChordSymbols.parse("G/B")
        assertEquals(7, c.root); assertEquals(11, c.bass)
        assertNull(ChordSymbols.parse("C/C").bass)
        // 6/9 is a quality, not a slash chord.
        assertEquals(listOf(0, 4, 7, 9, 14), ChordSymbols.parse("C6/9").intervals)
    }

    @Test fun `diminished augmented suspended and alterations`() {
        assertEquals(listOf(0, 3, 6, 9), ChordSymbols.parse("Bdim7").intervals)
        assertEquals(listOf(0, 4, 8), ChordSymbols.parse("C+").intervals)
        assertEquals(listOf(0, 5, 7), ChordSymbols.parse("Dsus4").intervals)
        assertEquals(listOf(0, 5, 7, 10), ChordSymbols.parse("A7sus4").intervals)
        assertEquals(listOf(0, 4, 7, 10, 15), ChordSymbols.parse("E7#9").intervals)
        assertEquals(listOf(0, 4, 7, 14), ChordSymbols.parse("Cadd9").intervals)
        assertEquals(listOf(0, 4, 7, 10, 13), ChordSymbols.parse("G7(b9)").intervals)
    }

    @Test(expected = ChordParseException::class) fun `garbage is rejected`() { ChordSymbols.parse("Hello") }

    @Test fun `no chord markers`() {
        assertTrue(ChordSymbols.isNoChord("N.C."))
        assertTrue(ChordSymbols.isNoChord("NC"))
        assertFalse(ChordSymbols.isNoChord("C"))
    }
}
