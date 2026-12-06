package app.keysagain.importer

import app.keysagain.importer.leadsheet.ChordChartParser
import app.keysagain.importer.leadsheet.LeadSheetBuilder
import app.keysagain.importer.leadsheet.LeadSheetOptions
import app.keysagain.importer.leadsheet.LeftHandStyle
import app.keysagain.importer.leadsheet.RightHandStyle
import app.keysagain.model.Hand
import app.keysagain.model.Mode
import app.keysagain.model.ScoreSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LeadSheetBuilderTest {
    @Test fun `chart becomes chord symbols and a root-fifth left hand`() {
        val chart = ChordChartParser.parse("Tempo: 80\n| C | Am | F G |")
        val score = LeadSheetBuilder.fromChart(chart, "ls", "Song")
        assertEquals(ScoreSource.LEAD_SHEET, score.source)
        assertEquals(3, score.measures.size)
        assertEquals(80.0, score.tempos.single().bpm, 0.0)
        assertEquals(listOf("C" to 0L, "Am" to 1920L, "F" to 3840L, "G" to 4800L), score.chordSymbols.map { it.symbol to it.tick })
        val lh = score.notes.filter { it.hand == Hand.LEFT }
        // C bar: C3 half + G3 half; Am bar: A2 + E3; F and G: 2 beats each, root only.
        assertEquals(listOf(48, 55, 45, 52, 53, 43), lh.map { it.pitch })
        assertTrue(lh.all { it.pitch in 43..66 })
        assertTrue(score.notes.none { it.hand == Hand.RIGHT })
        assertEquals(listOf(0, 0, 1, 1, 2, 2), lh.map { it.measureIndex })
    }

    @Test fun `key comes from the chart or is estimated`() {
        val g = LeadSheetBuilder.fromChart(ChordChartParser.parse("| G | C | D7 | G |"), "a")
        assertEquals(1, g.keySignatures.single().fifths)
        val written = LeadSheetBuilder.fromChart(ChordChartParser.parse("Key: Dm\n| Dm | A7 |"), "b")
        assertEquals(Mode.MINOR, written.keySignatures.single().mode)
        assertEquals(-1, written.keySignatures.single().fifths)
    }

    @Test fun `optional right-hand block chords and root-only left hand`() {
        val score = LeadSheetBuilder.fromChart(
            ChordChartParser.parse("| Bb |"), "c", options = LeadSheetOptions(LeftHandStyle.ROOT, RightHandStyle.BLOCK_CHORDS),
        )
        val rh = score.notes.filter { it.hand == Hand.RIGHT }.map { it.pitch }
        assertEquals(listOf(62, 65, 70), rh) // D4 F4 Bb4
        val lh = score.notes.filter { it.hand == Hand.LEFT }
        assertEquals(1, lh.size)
        assertEquals("Bb2", lh.single().spelling)
    }

    @Test fun `slash chord bass goes in the left hand`() {
        val score = LeadSheetBuilder.fromChart(ChordChartParser.parse("| C/E |"), "d")
        assertEquals(listOf(52), score.notes.filter { it.hand == Hand.LEFT }.map { it.pitch })
    }
}
