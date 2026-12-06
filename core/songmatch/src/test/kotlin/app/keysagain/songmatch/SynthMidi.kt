package app.keysagain.songmatch

import app.keysagain.model.midi.SmfEvent
import app.keysagain.model.midi.SmfFile
import app.keysagain.model.midi.SmfMeta

/** Builds synthetic MIDI files through [SmfFile] for tests. Times are in beats (quarter notes). */
object SynthMidi {
    const val TPQ = 480

    data class N(val beat: Double, val len: Double, val pitch: Int, val vel: Int = 90)
    data class Track(val channel: Int, val notes: List<N>, val program: Int? = null, val name: String? = null)

    fun smf(tracks: List<Track>, bpm: Double = 120.0, tempoChanges: List<Pair<Double, Double>> = emptyList(), tempoAtStart: Boolean = true, format0: Boolean = false): SmfFile {
        val events = ArrayList<SmfEvent>()
        val meta = ArrayList<SmfMeta>()
        fun tick(beat: Double) = (beat * TPQ).toLong()
        if (tempoAtStart) meta += tempo(0, bpm)
        tempoChanges.forEach { (beat, b) -> meta += tempo(tick(beat), b) }
        tracks.forEachIndexed { i, t ->
            val trackIndex = if (format0) 0 else i + 1
            t.name?.let { meta += SmfMeta(0, trackIndex, 0x03, it.toByteArray(Charsets.ISO_8859_1)) }
            t.program?.let { events += SmfEvent(0, trackIndex, 0xC0 or t.channel, it, 0) }
            t.notes.forEach { n ->
                events += SmfEvent(tick(n.beat), trackIndex, 0x90 or t.channel, n.pitch, n.vel)
                events += SmfEvent(tick(n.beat + n.len), trackIndex, 0x80 or t.channel, n.pitch, 0)
            }
        }
        events.sortWith(compareBy<SmfEvent> { it.tick }.thenBy { if (it.isNoteOff) 0 else 1 })
        return SmfFile(if (format0) 0 else 1, TPQ, events, meta.sortedBy { it.tick })
    }

    fun bytes(tracks: List<Track>, bpm: Double = 120.0, tempoChanges: List<Pair<Double, Double>> = emptyList(), tempoAtStart: Boolean = true, format0: Boolean = false) =
        smf(tracks, bpm, tempoChanges, tempoAtStart, format0).toBytes()

    private fun tempo(tick: Long, bpm: Double): SmfMeta {
        val us = (60_000_000 / bpm).toInt()
        return SmfMeta(tick, 0, 0x51, byteArrayOf((us shr 16).toByte(), (us shr 8).toByte(), us.toByte()))
    }

    /** One note per beat, a stepwise tune around [base]. */
    fun melody(beats: Int, base: Int = 72, step: Double = 1.0) = (0 until (beats / step).toInt()).map { i ->
        N(i * step, step * 0.9, base + listOf(0, 2, 4, 5, 7, 5, 4, 2)[i % 8])
    }

    /** A triad every two beats. */
    fun chords(beats: Int, root: Int = 60) = (0 until beats / 2).flatMap { i ->
        val r = root + listOf(0, 5, 7, 0)[i % 4]
        listOf(N(i * 2.0, 1.9, r), N(i * 2.0, 1.9, r + 4), N(i * 2.0, 1.9, r + 7))
    }

    fun bass(beats: Int, root: Int = 36) = (0 until beats / 2).map { i -> N(i * 2.0, 1.9, root + listOf(0, 5, 7, 0)[i % 4]) }

    fun drums(beats: Int) = (0 until beats).flatMap { i -> listOf(N(i.toDouble(), 0.2, 36), N(i + 0.5, 0.2, 42)) }
}
