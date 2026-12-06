package app.keysagain.songmatch

import app.keysagain.model.Difficulty
import app.keysagain.model.midi.SmfFile
import app.keysagain.songmatch.SynthMidi.N
import app.keysagain.songmatch.SynthMidi.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest

class MidiAnalyzerTest {

    private fun band(beats: Int = 80) = listOf(
        Track(0, SynthMidi.melody(beats), program = 73, name = "Flute"),
        Track(1, SynthMidi.chords(beats), program = 48, name = "Strings"),
        Track(2, SynthMidi.bass(beats), program = 33, name = "Bass"),
        Track(9, SynthMidi.drums(beats), name = "Drums"),
    )

    @Test
    fun `duration follows the tempo map`() {
        // 80 beats at 120 bpm = 40 s.
        assertEquals(40, MidiAnalyzer.analyze(SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80)))) ).durationSec)
        // 40 beats at 120 (20 s) then 40 beats at 60 (40 s).
        val a = MidiAnalyzer.analyze(SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80))), tempoChanges = listOf(40.0 to 60.0)))
        assertEquals(60, a.durationSec)
    }

    @Test
    fun `files without a tempo at tick 0 play at 120 bpm until the first change`() {
        val a = MidiAnalyzer.analyze(SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80))), tempoAtStart = false, tempoChanges = listOf(40.0 to 60.0)))
        assertEquals(60, a.durationSec)
    }

    @Test
    fun `tracks get programs, drums and roles`() {
        val a = MidiAnalyzer.analyze(SynthMidi.bytes(band()))
        assertEquals(4, a.tracks.size)
        val byName = a.tracks.associateBy { it.name }
        assertEquals(73, byName["Flute"]!!.program)
        assertEquals("melody", byName["Flute"]!!.role)
        assertEquals("chords", byName["Strings"]!!.role)
        assertEquals("bass", byName["Bass"]!!.role)
        val drums = byName["Drums"]!!
        assertTrue(drums.isDrums); assertEquals(9, drums.channel); assertEquals("drums", drums.role)
        assertTrue(a.tracks.none { it.isPianoLike })
        // Drums don't count towards the note range.
        assertEquals(36, a.lowestNote); assertEquals(79, a.highestNote)
        assertEquals(38.0, a.noteSeconds, 0.5) // 40 s minus the short gaps between notes
    }

    @Test
    fun `piano program and missing program are piano-like`() {
        val a = MidiAnalyzer.analyze(SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80), program = 0), Track(1, SynthMidi.chords(80), program = 1))))
        assertTrue(a.tracks.all { it.isPianoLike && it.role == "piano" })
        val noProgram = MidiAnalyzer.analyze(SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80)))))
        assertTrue(noProgram.tracks.single().isPianoLike)
        val namedGuitar = MidiAnalyzer.analyze(SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80), name = "Lead Guitar"))))
        assertFalse(namedGuitar.tracks.single().isPianoLike)
    }

    @Test
    fun `format 0 files are split one track per channel`() {
        val bytes = SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80), program = 73), Track(2, SynthMidi.bass(80), program = 33)), format0 = true)
        assertEquals(1, SmfFile.parse(bytes).events.map { it.track }.distinct().size)
        val a = MidiAnalyzer.analyze(bytes)
        assertEquals(listOf(1, 3), a.tracks.map { it.index })
        assertEquals(listOf(1, 3), MidiAnalyzer.choosePianoTracks(a))
        val melodyOnly = MidiAnalyzer.extract(a.smf, listOf(1))
        assertTrue(melodyOnly.events.filter { it.isNoteOn }.all { it.channel == 0 })
    }

    @Test
    fun `invalid midi throws and fails the check`() {
        try {
            MidiAnalyzer.analyze("not midi at all".toByteArray()); fail()
        } catch (_: IllegalArgumentException) {
        }
        val good = SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80))))
        try {
            MidiAnalyzer.analyze(good.copyOf(30)); fail()
        } catch (_: IllegalArgumentException) {
        }
        val r = MidiAnalyzer.check(ByteArray(10), 21, 108)
        assertTrue(r is QualityCheck.Fail && r.reason.startsWith("Not a valid MIDI file"))
    }

    @Test
    fun `check needs 30 seconds of non-drum notes`() {
        val short = MidiAnalyzer.check(SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(40)))), 21, 108) // 20 s
        assertTrue(short is QualityCheck.Fail && short.reason.contains("needs 30 s"))
        val drumsOnly = MidiAnalyzer.check(SynthMidi.bytes(listOf(Track(9, SynthMidi.drums(120)))), 21, 108)
        assertEquals("Drums only", (drumsOnly as QualityCheck.Fail).reason)
        assertTrue(MidiAnalyzer.check(SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80)))), 21, 108) is QualityCheck.Pass)
    }

    @Test
    fun `range check shifts by octaves or fails`() {
        // Melody 72..79 on a keyboard 36..72 needs one octave down.
        val r = MidiAnalyzer.check(SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80)))), 36, 72)
        assertEquals(-1, (r as QualityCheck.Pass).transposeOctaves)
        // Fits as is.
        assertEquals(0, (MidiAnalyzer.check(SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80)))), 36, 96) as QualityCheck.Pass).transposeOctaves)
        // Low notes 24..31 on 36..96 need one octave up.
        assertEquals(1, (MidiAnalyzer.check(SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80, base = 24)))), 36, 96) as QualityCheck.Pass).transposeOctaves)
        // Four octaves wide never fits a two-octave keyboard.
        val wide = (0 until 80).map { N(it.toDouble(), 0.9, if (it % 2 == 0) 30 else 80) }
        assertTrue(MidiAnalyzer.check(SynthMidi.bytes(listOf(Track(0, wide))), 48, 72) is QualityCheck.Fail)
    }

    @Test
    fun `piano tracks are chosen first, else melody chords and bass`() {
        val withPiano = SynthMidi.bytes(band() + Track(3, SynthMidi.chords(80, 48), program = 0, name = "Piano"))
        val a = MidiAnalyzer.analyze(withPiano)
        assertEquals(listOf(a.tracks.single { it.name == "Piano" }.index), MidiAnalyzer.choosePianoTracks(a))

        val b = MidiAnalyzer.analyze(SynthMidi.bytes(band()))
        val chosen = MidiAnalyzer.choosePianoTracks(b).map { i -> b.tracks.single { it.index == i }.name }
        assertEquals(listOf("Flute", "Strings", "Bass"), chosen)
    }

    @Test
    fun `difficulty grows with speed, chords, span and range`() {
        val easy = MidiAnalyzer.analyze(SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80), program = 0))))
        assertEquals(Difficulty.EASY, easy.difficulty)
        val hard = (0 until 400).flatMap { i ->
            val b = i * 0.25
            listOf(N(b, 0.2, 36 + i % 12), N(b, 0.2, 50 + i % 12), N(b, 0.2, 64 + i % 5), N(b, 0.2, 76 + i % 5), N(b, 0.2, 88 + i % 7))
        }
        assertEquals(Difficulty.HARD, MidiAnalyzer.analyze(SynthMidi.bytes(listOf(Track(0, hard, program = 0)))).difficulty)
        val medium = SynthMidi.melody(80, step = 0.5) + SynthMidi.chords(80, 48)
        assertEquals(Difficulty.MEDIUM, MidiAnalyzer.analyze(SynthMidi.bytes(listOf(Track(0, medium, program = 0)))).difficulty)
    }

    @Test
    fun `hash is sha-256 of the bytes`() {
        val bytes = SynthMidi.bytes(listOf(Track(0, SynthMidi.melody(80))))
        val expected = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(expected, MidiAnalyzer.analyze(bytes).fileHash)
        assertEquals(64, expected.length)
    }

    @Test
    fun `extract keeps tracks, transposes, scales tempo and trims`() {
        val a = MidiAnalyzer.analyze(SynthMidi.bytes(band()))
        val flute = a.tracks.single { it.name == "Flute" }.index
        val drums = a.tracks.single { it.isDrums }.index

        val only = MidiAnalyzer.extract(a.smf, listOf(flute, drums), transposeSemitones = 2)
        val re = MidiAnalyzer.analyze(only.toBytes())
        assertEquals(2, re.tracks.size)
        assertEquals(74, re.tracks.single { !it.isDrums }.lowestNote)
        assertEquals(36, re.tracks.single { it.isDrums }.lowestNote) // drums never transposed
        assertEquals(40, re.durationSec)

        val slow = MidiAnalyzer.analyze(MidiAnalyzer.extract(a.smf, listOf(flute), tempoPercent = 50).toBytes())
        assertEquals(80, slow.durationSec)

        // Bars from 10 s to 20 s: 20 beats -> 10 s, notes all closed at the cut.
        val cut = MidiAnalyzer.extract(a.smf, listOf(flute), trimStartMs = 10_000, trimEndMs = 20_000)
        val cutA = MidiAnalyzer.analyze(cut.toBytes())
        assertEquals(10, cutA.durationSec)
        assertEquals(20, cut.events.count { it.isNoteOn })
        assertEquals(cut.events.count { it.isNoteOn }, cut.events.count { it.isNoteOff })
        assertEquals(0L, cut.events.minOf { it.tick })
        assertNull(cut.trackNames[drums])
    }

    @Test
    fun `extract keeps the program in force at the trim start`() {
        val smf = SynthMidi.smf(listOf(Track(0, SynthMidi.melody(80), program = 40)))
        val cut = MidiAnalyzer.extract(smf, smf.events.map { it.track }.distinct(), trimStartMs = 5_000)
        assertEquals(40, cut.events.first { it.type == 0xC0 }.data1)
        assertEquals(0L, cut.events.first { it.type == 0xC0 }.tick)
    }
}
