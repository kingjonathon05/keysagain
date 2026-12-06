package app.keysagain.midi.parse

/**
 * Streaming parser for a raw MIDI 1.0 byte stream (Android MidiReceiver, BLE MIDI after Android has decoded
 * it). Handles running status, messages split across calls, real-time bytes interleaved anywhere, and skips
 * SysEx and system-common messages. Allocation free; one instance per input port (not thread safe).
 */
class MidiByteParser(private val sink: MidiMessageSink) {
    private var runningStatus = 0
    private var needed = 0
    private var count = 0
    private var data1 = 0
    private var inSysEx = false
    /** Data bytes still to skip for a system-common message (F1, F2, F3). */
    private var skipping = 0

    fun reset() {
        runningStatus = 0; needed = 0; count = 0; inSysEx = false; skipping = 0
    }

    fun feed(bytes: ByteArray, offset: Int, length: Int, timeNanos: Long) {
        val end = offset + length
        var i = offset
        while (i < end) {
            val b = bytes[i++].toInt() and 0xFF
            if (b >= 0xF8) continue                    // real-time: clock, start/stop, active sensing, reset
            if (b and 0x80 != 0) {
                status(b)
                continue
            }
            // Data byte.
            if (inSysEx) continue
            if (skipping > 0) { skipping--; continue }
            if (runningStatus == 0) continue           // stray data with no status: drop
            if (count == 0) {
                data1 = b
                count = 1
                if (needed == 1) {
                    sink.onMessage(runningStatus, data1, 0, timeNanos)
                    count = 0
                }
            } else {
                sink.onMessage(runningStatus, data1, b, timeNanos)
                count = 0
            }
        }
    }

    private fun status(b: Int) {
        inSysEx = false
        skipping = 0
        count = 0
        when {
            b < 0xF0 -> {
                runningStatus = b
                needed = channelDataLength(b)
            }
            b == 0xF0 -> { inSysEx = true; runningStatus = 0 }
            b == 0xF1 || b == 0xF3 -> { skipping = 1; runningStatus = 0 }
            b == 0xF2 -> { skipping = 2; runningStatus = 0 }
            else -> runningStatus = 0                  // F4..F7: undefined / tune request / end of SysEx
        }
    }
}
