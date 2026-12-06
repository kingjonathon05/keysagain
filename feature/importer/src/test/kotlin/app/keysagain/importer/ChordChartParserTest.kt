package app.keysagain.importer

import app.keysagain.importer.leadsheet.ChordChartException
import app.keysagain.importer.leadsheet.ChordChartParser
import app.keysagain.model.TimeSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChordChartParserTest {
    private fun symbols(text: String) = ChordChartParser.parse(text).bars.map { b -> b.chords.map { "${it.chord?.symbol ?: "NC"}:${it.beats}" } }

    @Test fun `simple bars share beats evenly`() {
        assertEquals(listOf(listOf("C:4"), listOf("Am:4"), listOf("F:2", "G:2")), symbols("| C | Am | F G |"))
    }

    @Test fun `three chords in four-four front-load the extra beat`() {
        assertEquals(listOf(listOf("C:2", "F:1", "G:1")), symbols("| C F G |"))
    }

    @Test fun `slashes are beats of the previous chord`() {
        assertEquals(listOf(listOf("C:2", "G:2"), listOf("F:3", "C:1")), symbols("| C / G / | F / / C |"))
    }

    @Test fun `percent repeats the previous bar and NC is no chord`() {
        assertEquals(listOf(listOf("D:4"), listOf("D:4"), listOf("NC:4")), symbols("| D | % | N.C. |"))
    }

    @Test fun `repeat signs with and without counts`() {
        assertEquals(listOf("Am", "F", "Am", "F"), symbols("|: Am | F :|").map { it.single().substringBefore(':') })
        assertEquals(listOf("C", "G", "C", "G", "C", "G", "E"), symbols("|: C | G :| x3\n| E |").map { it.single().substringBefore(':') })
        assertEquals(listOf("C", "C", "C", "C"), symbols("| C | x4").map { it.single().substringBefore(':') })
    }

    @Test fun `headers time signature and sections`() {
        val chart = ChordChartParser.parse("Title: Waltz\nTempo: 96 bpm\nKey: G\n3/4\n[Verse]\n| G | D7 G |\nChorus:\nC D G")
        assertEquals("Waltz", chart.title)
        assertEquals(96.0, chart.bpm!!, 0.0)
        assertEquals("G", chart.key)
        assertEquals(TimeSignature(3, 4), chart.timeSignature)
        assertEquals(5, chart.bars.size)
        assertEquals(listOf(2, 1), chart.bars[1].chords.map { it.beats })
        assertTrue(chart.warnings.isEmpty())
    }

    @Test fun `sharps are not comments and bad tokens become warnings`() {
        val chart = ChordChartParser.parse("| C#m | Xyz F# |")
        assertEquals("C#m", chart.bars[0].chords.single().chord!!.symbol)
        assertEquals("F#", chart.bars[1].chords.single().chord!!.symbol)
        assertEquals(1, chart.warnings.size)
        assertNull(ChordChartParser.parse("C").title)
    }

    @Test(expected = ChordChartException::class) fun `empty chart is an error`() { ChordChartParser.parse("Title: Nothing\n\n") }
}
