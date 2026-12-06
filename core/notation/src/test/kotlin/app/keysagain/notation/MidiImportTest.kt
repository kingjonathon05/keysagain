package app.keysagain.notation

import app.keysagain.model.Hand
import app.keysagain.model.ScoreSource
import app.keysagain.model.TimeSignature
import app.keysagain.model.midi.SmfEvent
import app.keysagain.model.midi.SmfFile
import app.keysagain.model.midi.SmfMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MidiImportTest {

    private fun notes(track: Int, channel: Int, vararg n: Triple<Int, Long, Long>, velocity: Int = 90): List<SmfEvent> =
        n.flatMap { (p, s, d) -> listOf(SmfEvent(s, track, 0x90 or channel, p, velocity), SmfEvent(s + d, track, 0x80 or channel, p, 0)) }

    private fun smf(events: List<SmfEvent>, meta: List<SmfMeta> = emptyList(), names: Map<Int, String> = emptyMap(), tpq: Int = 480) =
        SmfFile(1, tpq, events.sortedWith(compareBy<SmfEvent>({ it.tick }, { if (it.isNoteOff) 0 else 1 })), meta, names)

    @Test
    fun `hands come from track names`() {
        val ev = notes(1, 0, Triple(48, 0, 480), Triple(43, 480, 480)) + notes(2, 0, Triple(72, 0, 480), Triple(74, 480, 480))
        // Track 1 is deliberately the low part but named; names beat register.
        val s = ScoreImport.fromMidi(smf(ev, names = mapOf(1 to "Piano L.H.", 2 to "Piano RH")), "m", "Named")
        assertEquals("Named", s.title)
        assertEquals(ScoreSource.MIDI, s.source)
        assertEquals(listOf(48, 43), s.notes.filter { it.hand == Hand.LEFT }.map { it.pitch })
        assertEquals(listOf(72, 74), s.notes.filter { it.hand == Hand.RIGHT }.map { it.pitch })

        // Reversed names flip the hands even though the register disagrees.
        val flipped = ScoreImport.fromMidi(smf(ev, names = mapOf(1 to "Right hand", 2 to "Bass")), "m", "Flipped")
        assertEquals(listOf(48, 43), flipped.notes.filter { it.hand == Hand.RIGHT }.map { it.pitch })
    }

    @Test
    fun `unnamed tracks split by register and channels count as separate parts`() {
        val ev = notes(0, 0, Triple(76, 0, 480)) + notes(0, 1, Triple(40, 0, 480))
        val s = ScoreImport.fromMidi(smf(ev), "m", "Channels")
        assertEquals(Hand.RIGHT, s.notes.first { it.pitch == 76 }.hand)
        assertEquals(Hand.LEFT, s.notes.first { it.pitch == 40 }.hand)
    }

    @Test
    fun `single track is split with pitch continuity rather than a hard middle C`() {
        val q = 480L
        val rh = listOf(67, 65, 64, 62, 60, 59, 60, 62) // melody dips below middle C
        val lh = listOf(36, 43, 40, 43, 36, 43, 41, 43) // bass stays low
        val ev = notes(0, 0, *rh.mapIndexed { i, p -> Triple(p, i * q, q) }.toTypedArray()) +
            notes(0, 0, *lh.mapIndexed { i, p -> Triple(p, i * q, q) }.toTypedArray()) +
            // later the left hand climbs above middle C under a high melody
            notes(0, 0, Triple(79, 8 * q, q), Triple(62, 8 * q, q), Triple(81, 9 * q, q), Triple(64, 9 * q, q))
        val s = ScoreImport.fromMidi(smf(ev), "m", "Split")
        val right = s.notes.filter { it.hand == Hand.RIGHT }.map { it.pitch }
        val left = s.notes.filter { it.hand == Hand.LEFT }.map { it.pitch }
        assertEquals(rh + listOf(79, 81), right)
        assertEquals(lh + listOf(62, 64), left)
    }

    @Test
    fun `chords are divided at the widest gap that keeps both hands in reach`() {
        // A wide chord: C2 G2 C3 | E4 G4 C5
        val ev = notes(0, 0, Triple(36, 0, 960), Triple(43, 0, 960), Triple(48, 0, 960), Triple(64, 0, 960), Triple(67, 0, 960), Triple(72, 0, 960))
        val s = ScoreImport.fromMidi(smf(ev), "m", "Chord")
        assertEquals(listOf(36, 43, 48), s.notes.filter { it.hand == Hand.LEFT }.map { it.pitch })
        assertEquals(listOf(64, 67, 72), s.notes.filter { it.hand == Hand.RIGHT }.map { it.pitch })
    }

    @Test
    fun `human timing is quantised and measures follow time signatures`() {
        val tpq = 96
        // 3/4 for two bars then 2/4; onsets jittered by a few ticks.
        val ts34 = SmfMeta(0, 0, 0x58, byteArrayOf(3, 2, 24, 8))
        val ts24 = SmfMeta(6L * tpq, 0, 0x58, byteArrayOf(2, 2, 24, 8))
        val tempo = SmfMeta(0, 0, 0x51, byteArrayOf(0x07, 0xA1.toByte(), 0x20)) // 500000 us = 120 bpm
        val jitter = longArrayOf(0, 3, -2, 4, 1, -3, 2, 0)
        val ev = notes(0, 0, *(0 until 8).map { i -> Triple(72 + i % 3, (i * tpq + jitter[i]).coerceAtLeast(0), tpq - 10L) }.toTypedArray())
        val s = ScoreImport.fromMidi(smf(ev, listOf(ts34, ts24, tempo), tpq = tpq), "m", "Quant")
        assertEquals(480, s.ticksPerQuarter)
        assertEquals((0 until 8).map { it * 480L }, s.notes.map { it.startTick })
        assertTrue(s.notes.all { it.durationTicks == 480L })
        assertEquals(listOf(TimeSignature(3, 4), TimeSignature(3, 4), TimeSignature(2, 4)), s.measures.map { it.timeSignature })
        assertEquals(listOf(0L, 1440L, 2880L), s.measures.map { it.startTick })
        assertEquals(listOf(0, 0, 0, 1, 1, 1, 2, 2), s.notes.map { it.measureIndex })
        assertEquals(120.0, s.tempoMap.bpmAt(0), 1e-6)
    }

    @Test
    fun `triplets survive quantisation and drums are ignored`() {
        val ev = notes(0, 0, Triple(60, 0, 160), Triple(62, 160, 160), Triple(64, 320, 160)) + notes(0, 9, Triple(36, 0, 120))
        val s = ScoreImport.fromMidi(smf(ev), "m", "Trip")
        assertEquals(listOf(0L, 160L, 320L), s.notes.map { it.startTick })
        assertTrue(s.notes.none { it.pitch == 36 })
    }

    @Test
    fun `overlapping re-strikes of one key do not overlap`() {
        val ev = listOf(
            SmfEvent(0, 0, 0x90, 60, 80), SmfEvent(240, 0, 0x90, 60, 80),
            SmfEvent(400, 0, 0x80, 60, 0), SmfEvent(600, 0, 0x80, 60, 0),
        )
        val s = ScoreImport.fromMidi(smf(ev), "m", "Restrike")
        assertEquals(2, s.notes.size)
        assertTrue(s.notes[0].endTick <= s.notes[1].startTick)
    }
}
