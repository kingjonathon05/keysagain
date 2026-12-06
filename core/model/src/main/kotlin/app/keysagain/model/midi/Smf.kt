package app.keysagain.model.midi

import app.keysagain.model.NoteEvent
import app.keysagain.model.TempoChange
import app.keysagain.model.TempoMap
import java.io.ByteArrayOutputStream

/**
 * Minimal Standard MIDI File (format 0/1) reader and writer. Shared by the fake keyboard,
 * recordings, MIDI import and export.
 */
data class SmfEvent(val tick: Long, val track: Int, val status: Int, val data1: Int, val data2: Int) {
    val type get() = status and 0xF0
    val channel get() = status and 0x0F
    val isNoteOn get() = type == 0x90 && data2 > 0
    val isNoteOff get() = type == 0x80 || (type == 0x90 && data2 == 0)
}

data class SmfMeta(val tick: Long, val track: Int, val type: Int, val data: ByteArray)

data class SmfFile(
    val format: Int,
    val ticksPerQuarter: Int,
    val events: List<SmfEvent>,
    val meta: List<SmfMeta>,
    val trackNames: Map<Int, String> = emptyMap(),
) {
    val tempos: List<TempoChange>
        get() = meta.filter { it.type == 0x51 && it.data.size == 3 }.map {
            val us = ((it.data[0].toInt() and 0xFF) shl 16) or ((it.data[1].toInt() and 0xFF) shl 8) or (it.data[2].toInt() and 0xFF)
            TempoChange(it.tick, 60_000_000.0 / us)
        }.ifEmpty { listOf(TempoChange(0, 120.0)) }

    /** (numerator, denominator) pairs at ticks. */
    val timeSignatures: List<Pair<Long, Pair<Int, Int>>>
        get() = meta.filter { it.type == 0x58 && it.data.size >= 2 }.map {
            it.tick to ((it.data[0].toInt() and 0xFF) to (1 shl (it.data[1].toInt() and 0xFF)))
        }

    val tempoMap get() = TempoMap(ticksPerQuarter, tempos)

    /** Converts to timestamped [NoteEvent]s, starting at [startNanos], at [speed] (1.0 = written tempo). */
    fun toNoteEvents(startNanos: Long = 0, speed: Double = 1.0): List<NoteEvent> {
        val map = tempoMap
        return events.mapNotNull { e ->
            val t = startNanos + (map.tickToMs(e.tick) / speed * 1_000_000).toLong()
            when {
                e.isNoteOn -> NoteEvent.NoteOn(e.data1, e.data2, t)
                e.isNoteOff -> NoteEvent.NoteOff(e.data1, t)
                e.type == 0xB0 -> NoteEvent.Control(e.data1, e.data2, t)
                e.type == 0xE0 -> NoteEvent.PitchBend(((e.data2 shl 7) or e.data1) - 8192, t)
                else -> null
            }
        }
    }

    companion object {
        fun parse(bytes: ByteArray): SmfFile {
            val r = Reader(bytes)
            require(r.str(4) == "MThd") { "Not a MIDI file" }
            val hdrLen = r.u32()
            val format = r.u16(); val nTracks = r.u16(); val division = r.u16()
            r.skip(hdrLen - 6)
            require(division and 0x8000 == 0) { "SMPTE timing not supported" }
            val events = ArrayList<SmfEvent>(); val meta = ArrayList<SmfMeta>(); val names = HashMap<Int, String>()
            for (track in 0 until nTracks) {
                if (r.remaining() < 8) break
                val id = r.str(4); val len = r.u32()
                if (id != "MTrk") { r.skip(len); continue }
                val end = r.pos + len
                var tick = 0L; var running = 0
                while (r.pos < end) {
                    tick += r.vlq()
                    var status = r.u8()
                    if (status < 0x80) { r.pos--; status = running } else if (status < 0xF0) running = status
                    when {
                        status == 0xFF -> {
                            val type = r.u8(); val l = r.vlq().toInt(); val data = r.bytes(l)
                            if (type == 0x03) names[track] = String(data, Charsets.ISO_8859_1)
                            meta += SmfMeta(tick, track, type, data)
                        }
                        status == 0xF0 || status == 0xF7 -> r.skip(r.vlq().toInt())
                        else -> {
                            val d1 = r.u8()
                            val d2 = if ((status and 0xF0) == 0xC0 || (status and 0xF0) == 0xD0) 0 else r.u8()
                            events += SmfEvent(tick, track, status, d1, d2)
                        }
                    }
                }
                r.pos = end
            }
            events.sortWith(compareBy<SmfEvent> { it.tick }.thenBy { if (it.isNoteOff) 0 else 1 })
            meta.sortBy { it.tick }
            return SmfFile(format, division, events, meta, names)
        }

        /** Writes a format-0 file from live events (e.g. a recorded take). */
        fun fromNoteEvents(events: List<NoteEvent>, ticksPerQuarter: Int = 480, bpm: Double = 120.0): SmfFile {
            if (events.isEmpty()) return SmfFile(0, ticksPerQuarter, emptyList(), emptyList())
            val t0 = events.minOf { it.timeNanos }
            val ticksPerNano = ticksPerQuarter * bpm / 60.0 / 1e9
            val out = events.sortedBy { it.timeNanos }.mapNotNull { e ->
                val tick = ((e.timeNanos - t0) * ticksPerNano).toLong()
                when (e) {
                    is NoteEvent.NoteOn -> SmfEvent(tick, 0, 0x90, e.note, e.velocity)
                    is NoteEvent.NoteOff -> SmfEvent(tick, 0, 0x80, e.note, 0)
                    is NoteEvent.Control -> SmfEvent(tick, 0, 0xB0, e.controller, e.value)
                    is NoteEvent.PitchBend -> (e.value + 8192).let { SmfEvent(tick, 0, 0xE0, it and 0x7F, (it shr 7) and 0x7F) }
                }
            }
            val us = (60_000_000 / bpm).toInt()
            val tempo = SmfMeta(0, 0, 0x51, byteArrayOf((us shr 16).toByte(), (us shr 8).toByte(), us.toByte()))
            return SmfFile(0, ticksPerQuarter, out, listOf(tempo))
        }
    }

    fun toBytes(): ByteArray {
        val tracks = (events.map { it.track } + meta.map { it.track }).distinct().sorted().ifEmpty { listOf(0) }
        val out = ByteArrayOutputStream()
        fun u32(v: Int, o: ByteArrayOutputStream) { o.write(v ushr 24); o.write(v ushr 16); o.write(v ushr 8); o.write(v) }
        fun u16(v: Int) { out.write(v ushr 8); out.write(v) }
        out.write("MThd".toByteArray()); u32(6, out); u16(if (tracks.size > 1) 1 else 0); u16(tracks.size); u16(ticksPerQuarter)
        for (t in tracks) {
            val body = ByteArrayOutputStream()
            fun vlq(v0: Long) {
                var v = v0; val buf = ArrayList<Int>(); buf += (v and 0x7F).toInt(); v = v shr 7
                while (v > 0) { buf += ((v and 0x7F) or 0x80).toInt(); v = v shr 7 }
                buf.asReversed().forEach { body.write(it) }
            }
            data class Item(val tick: Long, val write: () -> Unit)
            val items = meta.filter { it.track == t }.map { m -> Item(m.tick) { body.write(0xFF); body.write(m.type); vlq(m.data.size.toLong()); body.write(m.data) } } +
                events.filter { it.track == t }.map { e -> Item(e.tick) {
                    body.write(e.status); body.write(e.data1)
                    if (e.type != 0xC0 && e.type != 0xD0) body.write(e.data2)
                } }
            var last = 0L
            for (item in items.sortedBy { it.tick }) { vlq(item.tick - last); last = item.tick; item.write() }
            vlq(0); body.write(0xFF); body.write(0x2F); body.write(0)
            out.write("MTrk".toByteArray()); u32(body.size(), out); out.write(body.toByteArray())
        }
        return out.toByteArray()
    }

    private class Reader(val b: ByteArray) {
        var pos = 0
        fun remaining() = b.size - pos
        fun u8() = b[pos++].toInt() and 0xFF
        fun u16() = (u8() shl 8) or u8()
        fun u32() = (u16() shl 16) or u16()
        fun str(n: Int) = String(b, pos, n, Charsets.ISO_8859_1).also { pos += n }
        fun bytes(n: Int) = b.copyOfRange(pos, pos + n).also { pos += n }
        fun skip(n: Int) { pos += n }
        fun vlq(): Long { var v = 0L; while (true) { val c = u8(); v = (v shl 7) or (c and 0x7F).toLong(); if (c and 0x80 == 0) return v } }
    }
}
