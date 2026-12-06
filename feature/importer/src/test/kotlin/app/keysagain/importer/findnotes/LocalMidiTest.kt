package app.keysagain.importer.findnotes

import app.keysagain.model.midi.SmfFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMidiTest {
    private val smf = Fixtures.midi(beats = 80)
    private val bytes = smf.toBytes()

    @Test fun `analyze finds piano, bass and drums`() {
        val a = LocalMidi.analyze(bytes)
        val roles = a.tracks.associate { it.index to it.role }
        assertEquals("piano", roles[1]); assertEquals("bass", roles[2]); assertEquals("drums", roles[3])
        assertEquals(39, a.durationSec) // last note-off at 39.9 s
        assertEquals(listOf(1), LocalMidi.choosePianoTracks(a.tracks))
    }

    @Test fun `extract keeps tracks, transposes, scales tempo and trims`() {
        val out = LocalMidi.extract(smf, listOf(1), transposeSemitones = 2, tempoPercent = 50, trimStartMs = 10_000, trimEndMs = 20_000)
        val ons = out.events.filter { it.isNoteOn }
        assertTrue(ons.all { it.track == 1 })
        assertEquals(20, ons.size) // beats 20..39
        assertEquals(60 + 20 % 12 + 2, ons.first().data1)
        assertEquals(0L, ons.first().tick)
        assertEquals(60.0, out.tempos.first().bpm, 0.01) // 120 BPM at 50%
        val parsed = SmfFile.parse(out.toBytes())
        assertEquals(ons.size, parsed.events.count { it.isNoteOn })
        assertEquals(parsed.events.count { it.isNoteOn }, parsed.events.count { it.isNoteOff })
    }

    @Test fun `safe wrappers work while the analyzer is a stub`() {
        val a = SongMatchSafe.analyze(bytes)
        assertTrue(a.tracks.isNotEmpty())
        val tracks = SongMatchSafe.choosePianoTracks(a)
        assertTrue(1 in tracks)
        val out = SongMatchSafe.extract(smf, tracks)
        assertTrue(out.events.any { it.isNoteOn && it.track == 1 })
    }
}
