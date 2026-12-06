package app.keysagain.notation.export

import app.keysagain.model.Hand
import app.keysagain.model.Score
import app.keysagain.model.midi.SmfEvent
import app.keysagain.model.midi.SmfFile
import app.keysagain.model.midi.SmfMeta
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Score to a format-1 MIDI file: track 0 holds tempo, time and key signatures; track 1 is the
 * right hand (channel 1) and track 2 the left hand (channel 2), each named so [app.keysagain.notation.ScoreImport.fromMidi]
 * splits them back exactly. Tied notes are merged into one sounding note.
 */
internal object MidiExporter {

    const val DEFAULT_VELOCITY = 80
    const val RIGHT_NAME = "Right Hand"
    const val LEFT_NAME = "Left Hand"

    fun export(score: Score): SmfFile {
        val srcTpq = score.ticksPerQuarter.coerceAtLeast(1)
        val tpq = if (srcTpq > 32_767) 480 else srcTpq
        val scale = tpq.toDouble() / srcTpq
        fun t(tick: Long) = (tick * scale).roundToLong()

        val meta = ArrayList<SmfMeta>()
        meta += SmfMeta(0, 0, 0x03, score.title.toByteArray(Charsets.ISO_8859_1))
        for (tc in score.tempos.ifEmpty { listOf(app.keysagain.model.TempoChange(0, 120.0)) }) {
            val us = (60_000_000.0 / tc.bpm.coerceIn(1.0, 1000.0)).roundToInt().coerceIn(1, 0xFFFFFF)
            meta += SmfMeta(t(tc.tick), 0, 0x51, byteArrayOf((us shr 16).toByte(), (us shr 8).toByte(), us.toByte()))
        }
        var lastTs: Pair<Int, Int>? = null
        for (m in score.measures) {
            val ts = m.timeSignature.numerator to m.timeSignature.denominator
            if (ts == lastTs) continue
            lastTs = ts
            val log2 = (31 - Integer.numberOfLeadingZeros(ts.second.coerceAtLeast(1))).coerceIn(0, 6)
            meta += SmfMeta(t(m.startTick), 0, 0x58, byteArrayOf(ts.first.coerceIn(1, 127).toByte(), log2.toByte(), 24, 8))
        }
        for (k in score.keySignatures) {
            meta += SmfMeta(t(k.tick), 0, 0x59, byteArrayOf(k.fifths.coerceIn(-7, 7).toByte(), if (k.mode == app.keysagain.model.Mode.MINOR) 1 else 0))
        }

        val names = HashMap<Int, String>()
        names[0] = score.title
        val events = ArrayList<SmfEvent>()
        for ((track, hand) in listOf(1 to Hand.RIGHT, 2 to Hand.LEFT)) {
            val notes = score.notes.filter { it.hand == hand }.sortedWith(compareBy({ it.startTick }, { it.pitch }))
            if (notes.isEmpty()) continue
            val channel = track - 1
            val name = if (hand == Hand.RIGHT) RIGHT_NAME else LEFT_NAME
            names[track] = name
            meta += SmfMeta(0, track, 0x03, name.toByteArray(Charsets.ISO_8859_1))
            events += SmfEvent(0, track, 0xC0 or channel, 0, 0) // Acoustic Grand Piano

            // Merge tie chains into single sounding notes.
            val merged = ArrayList<LongArray>() // [pitch, start, end, velocity]
            val open = HashMap<Int, LongArray>()
            for (n in notes) {
                val prev = open[n.pitch]
                if (n.tiedFromPrevious && prev != null && prev[2] == n.startTick) { prev[2] = n.endTick; continue }
                val arr = longArrayOf(n.pitch.toLong(), n.startTick, n.endTick, (n.velocity ?: DEFAULT_VELOCITY).coerceIn(1, 127).toLong())
                open[n.pitch] = arr
                merged += arr
            }
            for (a in merged) {
                val start = t(a[1])
                val end = maxOf(t(a[2]), start + 1)
                events += SmfEvent(start, track, 0x90 or channel, a[0].toInt(), a[3].toInt())
                events += SmfEvent(end, track, 0x80 or channel, a[0].toInt(), 0)
            }
        }
        // Note-offs before note-ons on the same tick so repeated notes re-articulate.
        events.sortWith(compareBy<SmfEvent>({ it.tick }, { if (it.isNoteOff) 0 else if (it.type == 0xC0) 1 else 2 }, { it.track }))
        meta.sortWith(compareBy({ it.tick }, { it.track }))
        return SmfFile(format = 1, ticksPerQuarter = tpq, events = events, meta = meta, trackNames = names)
    }
}
