/*
 * Copyright (C) K.Shoji (USB-MIDI-Driver, https://github.com/kshoji/USB-MIDI-Driver)
 * Copyright (C) 2026 Keys Again contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Ported to Kotlin from jp.kshoji.driver.midi.device.MidiInputDevice (the USB-MIDI event packet decoder in
 * WaiterThread.run). Changes: allocation-free, only channel-voice messages are forwarded, partial packets are
 * carried across transfers, and malformed packets with a bad Code Index Number but a valid channel status
 * byte are accepted (seen on some non-compliant keyboards).
 */
package app.keysagain.midi.parse

/**
 * Decodes USB-MIDI 1.0 event packets (4 bytes: cable/CIN, then up to 3 MIDI bytes) read from a bulk or
 * interrupt endpoint. Not thread safe: one instance per reader thread.
 */
class UsbMidiPacketParser(private val sink: MidiMessageSink) {
    private val pending = ByteArray(4)
    private var pendingCount = 0

    /** Packets seen on each cable, for diagnostics. */
    var lastCable = -1
        private set

    fun reset() { pendingCount = 0 }

    fun feed(bytes: ByteArray, length: Int, timeNanos: Long) {
        var i = 0
        // Complete a packet split across two transfers.
        if (pendingCount > 0) {
            while (pendingCount < 4 && i < length) pending[pendingCount++] = bytes[i++]
            if (pendingCount < 4) return
            decode(pending[0].toInt() and 0xFF, pending[1].toInt() and 0xFF, pending[2].toInt() and 0xFF, pending[3].toInt() and 0xFF, timeNanos)
            pendingCount = 0
        }
        while (i + 4 <= length) {
            decode(bytes[i].toInt() and 0xFF, bytes[i + 1].toInt() and 0xFF, bytes[i + 2].toInt() and 0xFF, bytes[i + 3].toInt() and 0xFF, timeNanos)
            i += 4
        }
        while (i < length) pending[pendingCount++] = bytes[i++]
    }

    private fun decode(header: Int, b1: Int, b2: Int, b3: Int, timeNanos: Long) {
        if (header == 0 && b1 == 0 && b2 == 0 && b3 == 0) return  // padding
        val cin = header and 0x0F
        lastCable = header shr 4
        when (cin) {
            0x8, 0x9, 0xA, 0xB, 0xE -> if (isChannelStatus(b1)) sink.onMessage(b1, b2 and 0x7F, b3 and 0x7F, timeNanos)
            0xC, 0xD -> if (isChannelStatus(b1)) sink.onMessage(b1, b2 and 0x7F, 0, timeNanos)
            // 0x0 (reserved) / 0x1 (cable event): a compliant device never puts channel messages here, but some
            // do; accept them when the status byte is a channel-voice status.
            0x0, 0x1 -> if (isChannelStatus(b1)) {
                val two = channelDataLength(b1) == 2
                sink.onMessage(b1, b2 and 0x7F, if (two) b3 and 0x7F else 0, timeNanos)
            }
            // 0x2/0x3 system common, 0x4..0x7 SysEx, 0xF single byte (real-time): not needed for playing.
            else -> Unit
        }
    }

    private fun isChannelStatus(b: Int) = b in 0x80..0xEF

    companion object {
        /** Packs a channel-voice message into a USB-MIDI event packet (big-endian int: header, status, d1, d2). */
        fun packet(cable: Int, status: Int, data1: Int, data2: Int): Int {
            val cin = (status shr 4) and 0x0F
            return ((cable and 0x0F) shl 28) or (cin shl 24) or ((status and 0xFF) shl 16) or ((data1 and 0x7F) shl 8) or (data2 and 0x7F)
        }

        fun writePacket(packet: Int, out: ByteArray, offset: Int) {
            out[offset] = (packet ushr 24).toByte()
            out[offset + 1] = (packet ushr 16).toByte()
            out[offset + 2] = (packet ushr 8).toByte()
            out[offset + 3] = packet.toByte()
        }
    }
}
