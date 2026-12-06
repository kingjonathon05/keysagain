package app.keysagain.midi

import app.keysagain.midi.parse.MidiByteParser
import app.keysagain.midi.parse.MidiMessageSink
import app.keysagain.midi.parse.UsbMidiPacketParser
import org.junit.Assert.assertEquals
import org.junit.Test

private class Recorder : MidiMessageSink {
    val messages = ArrayList<List<Int>>()
    val times = ArrayList<Long>()
    override fun onMessage(status: Int, data1: Int, data2: Int, timeNanos: Long) {
        messages += listOf(status, data1, data2)
        times += timeNanos
    }
}

private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

class UsbMidiPacketParserTest {
    @Test fun decodesNoteOnOffAndControlPackets() {
        val r = Recorder()
        val p = UsbMidiPacketParser(r)
        val data = bytes(
            0x09, 0x90, 60, 100,   // note on C4
            0x0B, 0xB0, 64, 127,   // sustain down
            0x08, 0x80, 60, 0,     // note off
            0x0E, 0xE0, 0x00, 0x40, // pitch bend centre
        )
        p.feed(data, data.size, 42L)
        assertEquals(listOf(listOf(0x90, 60, 100), listOf(0xB0, 64, 127), listOf(0x80, 60, 0), listOf(0xE0, 0, 0x40)), r.messages)
        assertEquals(List(4) { 42L }, r.times)
    }

    @Test fun programChangeHasOneDataByte() {
        val r = Recorder()
        UsbMidiPacketParser(r).feed(bytes(0x0C, 0xC3, 5, 99), 4, 0)
        assertEquals(listOf(listOf(0xC3, 5, 0)), r.messages)
    }

    @Test fun ignoresPaddingSysExAndRealTime() {
        val r = Recorder()
        val data = bytes(
            0, 0, 0, 0,                 // padding
            0x04, 0xF0, 0x43, 0x10,      // sysex start (Yamaha)
            0x07, 0x4C, 0x00, 0xF7,      // sysex end
            0x0F, 0xF8, 0, 0,            // timing clock
            0x0F, 0xFE, 0, 0,            // active sensing (Yamaha keyboards send this constantly)
            0x09, 0x90, 64, 80,
        )
        UsbMidiPacketParser(r).feed(data, data.size, 0)
        assertEquals(listOf(listOf(0x90, 64, 80)), r.messages)
    }

    @Test fun carriesPartialPacketsAcrossTransfers() {
        val r = Recorder()
        val p = UsbMidiPacketParser(r)
        p.feed(bytes(0x09, 0x90, 60, 100, 0x09, 0x90), 6, 1)
        assertEquals(1, r.messages.size)
        p.feed(bytes(62, 90, 0x08, 0x80, 60, 0), 6, 2)
        assertEquals(listOf(listOf(0x90, 60, 100), listOf(0x90, 62, 90), listOf(0x80, 60, 0)), r.messages)
        assertEquals(listOf(1L, 2L, 2L), r.times)
    }

    @Test fun acceptsChannelMessagesWithWrongCodeIndexNumber() {
        val r = Recorder()
        UsbMidiPacketParser(r).feed(bytes(0x00, 0x91, 48, 70, 0x01, 0xC0, 3, 0), 8, 0)
        assertEquals(listOf(listOf(0x91, 48, 70), listOf(0xC0, 3, 0)), r.messages)
    }

    @Test fun rejectsMismatchedStatus() {
        val r = Recorder()
        // CIN says note-on but the byte is data, not a status.
        UsbMidiPacketParser(r).feed(bytes(0x09, 0x30, 60, 100), 4, 0)
        assertEquals(0, r.messages.size)
    }

    @Test fun packsOutgoingPackets() {
        val packet = UsbMidiPacketParser.packet(0, 0x92, 61, 77)
        val out = ByteArray(4)
        UsbMidiPacketParser.writePacket(packet, out, 0)
        assertEquals(listOf(0x09, 0x92, 61, 77), out.map { it.toInt() and 0xFF })
        // Round trip.
        val r = Recorder()
        UsbMidiPacketParser(r).feed(out, 4, 0)
        assertEquals(listOf(listOf(0x92, 61, 77)), r.messages)
    }
}

class MidiByteParserTest {
    @Test fun parsesRunningStatus() {
        val r = Recorder()
        MidiByteParser(r).feed(bytes(0x90, 60, 100, 64, 90, 60, 0), 0, 7, 5)
        assertEquals(listOf(listOf(0x90, 60, 100), listOf(0x90, 64, 90), listOf(0x90, 60, 0)), r.messages)
    }

    @Test fun handlesMessagesSplitAcrossCalls() {
        val r = Recorder()
        val p = MidiByteParser(r)
        p.feed(bytes(0x90, 60), 0, 2, 1)
        p.feed(bytes(100, 0xB0), 0, 2, 2)
        p.feed(bytes(64, 127), 0, 2, 3)
        assertEquals(listOf(listOf(0x90, 60, 100), listOf(0xB0, 64, 127)), r.messages)
        assertEquals(listOf(2L, 3L), r.times)
    }

    @Test fun realTimeBytesInterleaveWithoutBreakingRunningStatus() {
        val r = Recorder()
        MidiByteParser(r).feed(bytes(0x90, 0xF8, 60, 0xFE, 100, 0xF8, 62, 90), 0, 8, 0)
        assertEquals(listOf(listOf(0x90, 60, 100), listOf(0x90, 62, 90)), r.messages)
    }

    @Test fun skipsSysExAndSystemCommon() {
        val r = Recorder()
        MidiByteParser(r).feed(bytes(0xF0, 0x43, 0x10, 0x4C, 0xF7, 0xF2, 1, 2, 0x80, 60, 0), 0, 11, 0)
        assertEquals(listOf(listOf(0x80, 60, 0)), r.messages)
    }

    @Test fun oneByteMessagesAndOffsets() {
        val r = Recorder()
        val buf = bytes(0, 0, 0xC0, 7, 8, 0xD1, 50)
        MidiByteParser(r).feed(buf, 2, 5, 0)
        assertEquals(listOf(listOf(0xC0, 7, 0), listOf(0xC0, 8, 0), listOf(0xD1, 50, 0)), r.messages)
    }

    @Test fun strayDataBeforeAnyStatusIsDropped() {
        val r = Recorder()
        MidiByteParser(r).feed(bytes(60, 100, 0x90, 60, 100), 0, 5, 0)
        assertEquals(listOf(listOf(0x90, 60, 100)), r.messages)
    }
}
