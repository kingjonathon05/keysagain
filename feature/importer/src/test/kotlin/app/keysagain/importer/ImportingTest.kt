package app.keysagain.importer

import app.keysagain.importer.common.DraftNote
import app.keysagain.importer.common.ScoreBuilder
import app.keysagain.importer.importing.Difficulty
import app.keysagain.importer.importing.ImportKind
import app.keysagain.importer.importing.ImportKinds
import app.keysagain.importer.importing.ScoreParseException
import app.keysagain.importer.importing.ScoreParsing
import app.keysagain.importer.scan.HttpOmrClient
import app.keysagain.importer.scan.Multipart
import app.keysagain.importer.scan.OmrPage
import app.keysagain.importer.scan.OmrResult
import app.keysagain.model.Hand
import app.keysagain.model.Mode
import app.keysagain.model.NoteEvent
import app.keysagain.model.ScoreSource
import app.keysagain.model.TimeSignature
import app.keysagain.model.midi.SmfEvent
import app.keysagain.model.midi.SmfFile
import app.keysagain.model.midi.SmfMeta
import app.keysagain.testing.TestScores
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportingTest {
    @Test fun `score builder sorts, ids and covers notes with measures`() {
        val score = ScoreBuilder.build(
            "s", "S",
            listOf(DraftNote(64, 1440, 480, Hand.RIGHT), DraftNote(60, 0, 480, Hand.RIGHT), DraftNote(48, 0, 1920, Hand.LEFT), DraftNote(200, 0, 1, Hand.RIGHT)),
            timeSignatures = listOf(0L to TimeSignature(3, 4), 1440L to TimeSignature(2, 4)),
            source = ScoreSource.GENERATED,
        )
        assertEquals(listOf(48, 60, 64), score.notes.map { it.pitch })
        assertEquals(listOf(0, 1, 2), score.notes.map { it.id })
        assertEquals(listOf(0L to 1440L, 1440L to 960L), score.measures.map { it.startTick to it.lengthTicks })
        assertEquals(1, score.notes.last().measureIndex)
    }

    @Test fun `file kinds by magic bytes and name`() {
        assertEquals(ImportKind.MIDI, ImportKinds.detect("x.bin", null, "MThd\u0000\u0000".toByteArray()))
        assertEquals(ImportKind.PDF, ImportKinds.detect(null, null, "%PDF-1.7".toByteArray()))
        assertEquals(ImportKind.MXL, ImportKinds.detect("song.mxl", null, byteArrayOf(0x50, 0x4B, 3, 4)))
        assertEquals(ImportKind.MUSICXML, ImportKinds.detect("a.xml", null, "<?xml version=\"1.0\"?><score-partwise>".toByteArray()))
        assertEquals(ImportKind.AUDIO, ImportKinds.detect("a", null, "ID3\u0003".toByteArray()))
        assertEquals(ImportKind.AUDIO, ImportKinds.detect("song.m4a", null, byteArrayOf(0, 0, 0, 0x20) + "ftypM4A ".toByteArray()))
        assertEquals(ImportKind.IMAGE, ImportKinds.detect("p.jpg", null, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0)))
        assertEquals(ImportKind.MUSICXML, ImportKinds.detect("utf16.musicxml", null, byteArrayOf(0xFF.toByte(), 0xFE.toByte(), '<'.code.toByte(), 0)))
        assertEquals(ImportKind.UNKNOWN, ImportKinds.detect("notes.txt", "text/plain", "hello".toByteArray()))
    }

    @Test fun `midi falls back to the in-module converter and splits hands by track`() {
        val tpq = 480
        val events = listOf(
            SmfEvent(0, 1, 0x90, 72, 90), SmfEvent(480, 1, 0x80, 72, 0),
            SmfEvent(480, 1, 0x90, 74, 90), SmfEvent(960, 1, 0x90, 74, 0),
            SmfEvent(0, 2, 0x91, 48, 70), SmfEvent(960, 2, 0x81, 48, 0),
            SmfEvent(0, 2, 0x99, 36, 100), SmfEvent(100, 2, 0x89, 36, 0), // drums ignored
        )
        val meta = listOf(
            SmfMeta(0, 0, 0x51, byteArrayOf(0x07, 0xA1.toByte(), 0x20)), // 120 bpm
            SmfMeta(0, 0, 0x58, byteArrayOf(3, 2, 24, 8)),
            SmfMeta(0, 0, 0x59, byteArrayOf(-1, 1)), // D minor
        )
        val smf = SmfFile.parse(SmfFile(1, tpq, events, meta).toBytes())
        val score = ScoreParsing.parse(ImportKind.MIDI, smf.toBytes(), "m", "Tune")
        assertEquals(ScoreSource.MIDI, score.source)
        assertEquals(listOf(48 to Hand.LEFT, 72 to Hand.RIGHT, 74 to Hand.RIGHT), score.notes.map { it.pitch to it.hand })
        assertEquals(120.0, score.tempos.first().bpm, 0.01)
        assertEquals(TimeSignature(3, 4), score.measures.first().timeSignature)
        assertEquals(Mode.MINOR, score.keySignatures.first().mode)
        assertEquals(-1, score.keySignatures.first().fifths)
        assertEquals(90, score.notes[1].velocity)
    }

    @Test fun `single-track midi splits at middle C`() {
        val evs = listOf(NoteEvent.NoteOn(43, 80, 0), NoteEvent.NoteOn(67, 80, 0), NoteEvent.NoteOff(43, 500_000_000), NoteEvent.NoteOff(67, 500_000_000))
        val bytes = SmfFile.fromNoteEvents(evs).toBytes()
        val score = ScoreParsing.parse(ImportKind.MIDI, bytes, "x", "")
        assertEquals(listOf(Hand.LEFT, Hand.RIGHT), score.notes.map { it.hand })
    }

    @Test fun `musicxml parser stub reports unavailable rather than crashing`() {
        try {
            ScoreParsing.parse(ImportKind.MUSICXML, "<score-partwise/>".toByteArray(), "x", "t")
        } catch (e: ScoreParseException.ParserUnavailable) {
            return // expected until :core:notation's parser lands
        } catch (e: ScoreParseException.Invalid) {
            return // the real parser may reject this minimal document
        }
    }

    @Test(expected = ScoreParseException.Invalid::class) fun `broken midi is invalid`() {
        ScoreParsing.parse(ImportKind.MIDI, "MThd garbage".toByteArray(), "x", "t")
    }

    @Test fun `omr responses`() {
        val xml = "<?xml version=\"1.0\"?><score-partwise/>".toByteArray()
        assertTrue((HttpOmrClient.parseResponse(xml, "application/vnd.recordare.musicxml+xml") as OmrResult.Success).let { !it.compressed })
        assertTrue((HttpOmrClient.parseResponse(byteArrayOf(0x50, 0x4B, 3, 4, 9), null) as OmrResult.Success).compressed)
        val json = HttpOmrClient.parseResponse("{\"musicxml\":\"<score-partwise/>\"}".toByteArray(), "application/json") as OmrResult.Success
        assertEquals("<score-partwise/>", String(json.bytes))
        val mxl = HttpOmrClient.parseResponse("{\"mxl\":\"UEsDBA==\"}".toByteArray(), "application/json") as OmrResult.Success
        assertArrayEquals(byteArrayOf(0x50, 0x4B, 3, 4), mxl.bytes)
        assertEquals("nothing found", (HttpOmrClient.parseResponse("{\"error\":\"nothing found\"}".toByteArray(), "application/json") as OmrResult.Failed).message)
    }

    @Test fun `multipart body has one file part per page`() {
        val body = String(Multipart.build("B", listOf(OmrPage(byteArrayOf(1, 2), "image/jpeg", "page 1.jpg"), OmrPage(byteArrayOf(3), "image/jpeg", "p2.jpg"))), Charsets.ISO_8859_1)
        assertEquals(2, Regex("name=\"file\"").findAll(body).count())
        assertTrue(body.contains("filename=\"page_1.jpg\""))
        assertTrue(body.contains("name=\"pages\"\r\n\r\n2\r\n"))
        assertTrue(body.endsWith("--B--\r\n"))
    }

    @Test fun `difficulty grows with density and chords`() {
        val easy = Difficulty.estimate(TestScores.cMajorScale)
        val hard = Difficulty.estimate(ScoreBuilder.build("h", "h", (0 until 64).flatMap { i ->
            listOf(60, 64, 67, 72).map { DraftNote(it + (i % 5), i * 120L, 120, Hand.RIGHT) } + DraftNote(36 + i % 12, i * 120L, 120, Hand.LEFT)
        }, tempos = listOf(app.keysagain.model.TempoChange(0, 140.0)), source = ScoreSource.GENERATED))
        assertTrue("easy=$easy hard=$hard", easy < hard)
        assertTrue(easy in 1..4)
    }
}
