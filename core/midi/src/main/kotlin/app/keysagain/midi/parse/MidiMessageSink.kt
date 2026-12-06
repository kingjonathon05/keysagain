package app.keysagain.midi.parse

/**
 * Receives complete MIDI channel-voice messages (status 0x80..0xEF). [data2] is 0 for one-data-byte messages
 * (program change, channel pressure). [timeNanos] is on the System.nanoTime() clock, uncorrected.
 * Implementations must not block: they are called on MIDI / USB reader threads.
 */
fun interface MidiMessageSink {
    fun onMessage(status: Int, data1: Int, data2: Int, timeNanos: Long)
}

/** Number of data bytes that follow a channel-voice status byte. */
internal fun channelDataLength(status: Int): Int = when (status and 0xF0) {
    0xC0, 0xD0 -> 1
    else -> 2
}
