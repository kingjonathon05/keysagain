package app.keysagain.midi

import app.keysagain.midi.calibration.VelocityCurve
import app.keysagain.midi.pipeline.HeldNoteSet
import app.keysagain.midi.pipeline.NoteEventPipeline
import app.keysagain.model.ConnectionType
import app.keysagain.model.KeyboardProfile
import app.keysagain.model.NoteEvent
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteEventPipelineTest {
    private val profile = KeyboardProfile(
        id = "kb", name = "DGX", connectionType = ConnectionType.USB_MIDI,
        latencyOffsetMs = 12.5, velocityCurve = VelocityCurve.build(20, 100),
    )

    @Test fun appliesLatencyOffsetAndVelocityCurve() = runTest(UnconfinedTestDispatcher()) {
        val p = NoteEventPipeline()
        p.setProfile(profile)
        val got = ArrayList<NoteEvent>()
        val job = launch { p.events.take(2).toList(got) }
        p.onMessage(0x90, 60, 100, 1_000_000_000L)
        p.onMessage(0x80, 60, 0, 1_500_000_000L)
        job.join()
        val on = got[0] as NoteEvent.NoteOn
        assertEquals(1_000_000_000L - 12_500_000L, on.timeNanos)
        assertEquals(VelocityCurve.TARGET_LOUD, on.velocity)
        assertEquals(1_500_000_000L - 12_500_000L, got[1].timeNanos)
    }

    @Test fun noteOnWithZeroVelocityIsNoteOff() = runTest(UnconfinedTestDispatcher()) {
        val p = NoteEventPipeline()
        val got = ArrayList<NoteEvent>()
        val job = launch { p.events.take(2).toList(got) }
        p.onMessage(0x90, 64, 70, 10)
        p.onMessage(0x90, 64, 0, 20)
        job.join()
        assertTrue(got[1] is NoteEvent.NoteOff)
        assertTrue(p.heldNotes.value.isEmpty())
    }

    @Test fun tracksHeldNotesAndPedalsSeparately() {
        val p = NoteEventPipeline()
        p.onMessage(0x90, 60, 70, 0)
        p.onMessage(0x90, 64, 70, 0)
        p.onMessage(0xB0, 64, 127, 0)
        assertEquals(setOf(60, 64), p.heldNotes.value)
        p.onMessage(0x80, 60, 0, 0)
        assertEquals(setOf(64), p.heldNotes.value)
        p.releaseAll(5)
        assertTrue(p.heldNotes.value.isEmpty())
    }

    @Test fun calibrationBypassPassesRawValues() = runTest(UnconfinedTestDispatcher()) {
        val p = NoteEventPipeline()
        p.setProfile(profile)
        p.calibrationBypass = true
        val got = ArrayList<NoteEvent>()
        val job = launch { p.events.take(1).toList(got) }
        p.onMessage(0x90, 60, 33, 777)
        job.join()
        assertEquals(NoteEvent.NoteOn(60, 33, 777), got[0])
    }

    @Test fun pitchBendAndChannelFilter() = runTest(UnconfinedTestDispatcher()) {
        val p = NoteEventPipeline()
        p.channelFilter = 0
        val got = ArrayList<NoteEvent>()
        val job = launch { p.events.take(1).toList(got) }
        p.onMessage(0x91, 60, 100, 0)          // other channel: ignored
        p.onMessage(0xE0, 0x7F, 0x7F, 9)       // max bend
        job.join()
        assertEquals(NoteEvent.PitchBend(8191, 9), got[0])
        assertFalse(p.heldNotes.value.contains(60))
    }

    @Test fun strayNoteOffIsIgnored() = runTest(UnconfinedTestDispatcher()) {
        val p = NoteEventPipeline()
        p.onMessage(0x80, 60, 0, 0)
        assertEquals(0L, p.eventCount)
    }
}

class HeldNoteSetTest {
    @Test fun addRemoveIterate() {
        var s = HeldNoteSet.EMPTY
        for (n in listOf(0, 21, 63, 64, 100, 127)) s = s.plus(n)
        assertEquals(listOf(0, 21, 63, 64, 100, 127), s.toList())
        assertEquals(6, s.size)
        assertEquals(0, s.lowest)
        assertEquals(127, s.highest)
        s = s.minus(0).minus(127)
        assertEquals(setOf(21, 63, 64, 100), s)
        assertEquals(21, s.lowest)
        assertEquals(100, s.highest)
        assertTrue(s.minus(21).minus(63).minus(64).minus(100) === HeldNoteSet.EMPTY)
    }

    @Test fun equalsOtherSets() {
        assertEquals(setOf(60, 64, 67), HeldNoteSet.of(60, 64, 67))
        assertEquals(HeldNoteSet.of(60, 64, 67), setOf(67, 64, 60))
        assertEquals(setOf(60, 64, 67).hashCode(), HeldNoteSet.of(60, 64, 67).hashCode())
        assertFalse(HeldNoteSet.of(60).contains(200))
    }
}
