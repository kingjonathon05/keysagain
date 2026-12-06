package app.keysagain.model

import app.keysagain.model.midi.SmfFile
import org.junit.Assert.assertEquals
import org.junit.Test

class ContractsTest {
    @Test fun tempoMapRoundTrips() {
        val map = TempoMap(480, listOf(TempoChange(0, 120.0), TempoChange(1920, 60.0)))
        assertEquals(2000.0, map.tickToMs(1920), 1e-6)       // 4 beats at 120 bpm
        assertEquals(3000.0, map.tickToMs(2400), 1e-6)       // + 1 beat at 60 bpm
        assertEquals(2400L, map.msToTick(3000.0))
        assertEquals(60.0, map.bpmAt(5000), 0.0)
    }

    @Test fun smfRoundTrip() {
        val events = listOf(
            NoteEvent.NoteOn(60, 90, 0), NoteEvent.Control(64, 127, 100_000_000),
            NoteEvent.NoteOff(60, 500_000_000), NoteEvent.NoteOn(64, 70, 500_000_000), NoteEvent.NoteOff(64, 1_000_000_000),
        )
        val smf = SmfFile.parse(SmfFile.fromNoteEvents(events).toBytes())
        val back = smf.toNoteEvents()
        assertEquals(events.size, back.size)
        assertEquals(events.map { it::class }, back.map { it::class })
        back.zip(events).forEach { (a, b) -> assertEquals(b.timeNanos / 1e6, a.timeNanos / 1e6, 2.0) }
    }

    @Test fun pitchNames() {
        assertEquals("C4", Pitch.name(60)); assertEquals(61, Pitch.parse("Db4")); assertEquals(70, Pitch.parse("A#4"))
    }
}
