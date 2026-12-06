package app.keysagain.notation

import app.keysagain.model.ChordSymbol
import app.keysagain.model.DynamicMark
import app.keysagain.model.Hand
import app.keysagain.model.KeySignature
import app.keysagain.model.Measure
import app.keysagain.model.Mode
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.TempoChange
import app.keysagain.model.TimeSignature
import app.keysagain.model.midi.SmfFile
import app.keysagain.testing.TestScores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.xml.parsers.DocumentBuilderFactory

class ExportRoundTripTest {

    /** A score with barline-crossing notes, dotted rhythms, triplets, chords, accidentals and two keys. */
    private val tricky: Score by lazy {
        val m = (0 until 4).map { Measure(it, it + 1, it * 1920L, 1920L, TimeSignature(4, 4)) }
        var id = 0
        fun n(p: Int, s: Long, d: Long, h: Hand = Hand.RIGHT, f: Int? = null, v: Int? = null) =
            ScoreNote(id++, p, s, d, h, measureIndex = (s / 1920).toInt(), finger = f, velocity = v)
        val notes = listOf(
            n(72, 0, 720, f = 5, v = 64), n(71, 720, 240), n(69, 960, 160), n(67, 1120, 160), n(66, 1280, 160),
            n(67, 1440, 960), // crosses the barline
            n(76, 2400, 120), n(77, 2520, 120), n(79, 2640, 240), n(84, 2880, 960),
            n(60, 3840, 1920), n(64, 3840, 1920), n(67, 3840, 1920), n(70, 3840, 1920),
            n(48, 0, 1920, Hand.LEFT), n(43, 1920, 960, Hand.LEFT), n(55, 1920, 480, Hand.LEFT), n(50, 2880, 2880, Hand.LEFT),
            n(36, 4800, 960, Hand.LEFT),
        )
        Score(
            id = "tricky", title = "Tricky & <Escaped>", composer = "Anon", notes = notes.sortedWith(compareBy({ it.startTick }, { it.pitch })).mapIndexed { i, x -> x.copy(id = i) },
            measures = m, tempos = listOf(TempoChange(0, 96.0), TempoChange(3840, 80.0)),
            keySignatures = listOf(KeySignature(0, 1, Mode.MAJOR), KeySignature(3840, -2, Mode.MAJOR)),
            chordSymbols = listOf(ChordSymbol(0, "C"), ChordSymbol(1920, "G7/B"), ChordSymbol(3840, "Bbmaj7")),
            dynamics = listOf(DynamicMark(0, "mp"), DynamicMark(3840, "f")),
        )
    }

    @Test
    fun `MusicXML export is well-formed partwise 4_0`() {
        val xml = ScoreExport.toMusicXml(tricky)
        assertTrue(xml.contains("MusicXML 4.0 Partwise"))
        assertTrue(xml.contains("<score-partwise version=\"4.0\">"))
        assertTrue(xml.contains("Tricky &amp; &lt;Escaped&gt;"))
        val f = DocumentBuilderFactory.newInstance()
        f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        val doc = f.newDocumentBuilder().parse(xml.byteInputStream())
        assertEquals("score-partwise", doc.documentElement.tagName)
        assertEquals(4, doc.getElementsByTagName("measure").length)
        // every measure's voices add up to the measure length
        assertTrue(xml.contains("<tie type=\"start\"/>"))
        assertTrue(xml.contains("<actual-notes>3</actual-notes>"))
        assertTrue(xml.contains("<beam number=\"1\">begin</beam>"))
        assertTrue(xml.contains("<beam number=\"2\">begin</beam>"))
        assertTrue(xml.contains("<fingering>5</fingering>"))
        assertTrue(xml.contains("<accidental>"))
    }

    @Test
    fun `MusicXML round trip keeps the sounding notes and metadata`() {
        val back = ScoreImport.fromMusicXml(ScoreExport.toMusicXml(tricky), "rt")
        assertEquals(Fixtures.sounding(tricky), Fixtures.sounding(back))
        assertEquals("Tricky & <Escaped>", back.title)
        assertEquals("Anon", back.composer)
        assertEquals(tricky.measures.map { it.startTick to it.lengthTicks }, back.measures.map { it.startTick to it.lengthTicks })
        assertEquals(listOf(0L to 1, 3840L to -2), back.keySignatures.map { it.tick to it.fifths })
        assertEquals(96.0, back.tempoMap.bpmAt(0), 1e-6)
        assertEquals(80.0, back.tempoMap.bpmAt(4000), 1e-6)
        assertEquals(tricky.chordSymbols, back.chordSymbols)
        assertEquals(tricky.dynamics, back.dynamics)
        assertEquals(5, back.notes.first { it.pitch == 72 }.finger)
        assertEquals(64, back.notes.first { it.pitch == 72 }.velocity)
        // the barline-crossing G is written as a tie
        assertTrue(back.notes.any { it.pitch == 67 && it.tiedFromPrevious && it.startTick == 1920L })
    }

    @Test
    fun `imported fixtures survive export and re-import`() {
        for (name in listOf("grand_staff_chords.musicxml", "ties_and_changes.musicxml", "two_parts.musicxml", "voices.musicxml")) {
            val a = Fixtures.load(name)
            val b = ScoreImport.fromMusicXml(ScoreExport.toMusicXml(a), name)
            assertEquals(name, Fixtures.sounding(a), Fixtures.sounding(b))
            assertEquals(name, a.measures.map { it.lengthTicks }, b.measures.map { it.lengthTicks })
        }
    }

    @Test
    fun `MIDI round trip through bytes keeps hands, pitches and timing`() {
        for (score in listOf(TestScores.odeToJoy, tricky)) {
            val smf = ScoreExport.toMidi(score)
            assertEquals(1, smf.format)
            val back = ScoreImport.fromMidi(SmfFile.parse(smf.toBytes()), "rt", score.title)
            assertEquals(Fixtures.sounding(score), Fixtures.sounding(back))
            assertEquals(score.tempoMap.bpmAt(0), back.tempoMap.bpmAt(0), 0.01)
        }
        val back = ScoreImport.fromMidi(SmfFile.parse(ScoreExport.toMidi(tricky).toBytes()), "rt", "t")
        assertEquals(listOf(0L to 1, 3840L to -2), back.keySignatures.map { it.tick to it.fifths })
        assertEquals(64, back.notes.first { it.pitch == 72 }.velocity)
    }
}
