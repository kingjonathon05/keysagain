package app.keysagain.importer.findnotes

import app.keysagain.data.findnotes.NotesFileStore
import app.keysagain.model.Difficulty
import app.keysagain.model.TrackInfo
import app.keysagain.model.midi.SmfEvent
import app.keysagain.model.midi.SmfFile
import app.keysagain.model.midi.SmfMeta
import app.keysagain.songmatch.MidiAnalysis
import app.keysagain.songmatch.MidiAnalyzer

/**
 * Calls :core:songmatch's [MidiAnalyzer] and falls back to [LocalMidi] while it is still a stub
 * (NotImplementedError). Once the real analyzer lands, the fallbacks are never used.
 */
object SongMatchSafe {
    fun analyze(bytes: ByteArray): MidiAnalysis = try {
        MidiAnalyzer.analyze(bytes)
    } catch (e: NotImplementedError) {
        LocalMidi.analyze(bytes)
    }

    fun choosePianoTracks(analysis: MidiAnalysis): List<Int> = try {
        MidiAnalyzer.choosePianoTracks(analysis)
    } catch (e: NotImplementedError) {
        LocalMidi.choosePianoTracks(analysis.tracks)
    }

    fun extract(smf: SmfFile, tracks: List<Int>, transposeSemitones: Int = 0, tempoPercent: Int = 100, trimStartMs: Long? = null, trimEndMs: Long? = null): SmfFile = try {
        MidiAnalyzer.extract(smf, tracks, transposeSemitones, tempoPercent, trimStartMs, trimEndMs)
    } catch (e: NotImplementedError) {
        LocalMidi.extract(smf, tracks, transposeSemitones, tempoPercent, trimStartMs, trimEndMs)
    }
}

/** Simple whole-file MIDI handling used until the real analyzer is implemented. */
object LocalMidi {
    private const val DRUM_CHANNEL = 9

    fun analyze(bytes: ByteArray): MidiAnalysis {
        val smf = try { SmfFile.parse(bytes) } catch (e: Exception) { throw IllegalArgumentException("Not a valid MIDI file", e) }
        val map = smf.tempoMap
        val byTrack = smf.events.groupBy { it.track }
        val tracks = byTrack.keys.sorted().mapNotNull { t ->
            val evs = byTrack.getValue(t)
            val ons = evs.filter { it.isNoteOn }
            if (ons.isEmpty()) return@mapNotNull null
            val program = evs.firstOrNull { it.type == 0xC0 }?.data1
            val channel = ons.first().channel
            val drums = channel == DRUM_CHANNEL
            val pianoLike = !drums && (program == null || program in 0..7)
            val avg = ons.map { it.data1 }.average()
            val chordy = ons.groupBy { it.tick }.values.count { it.size >= 3 } > ons.size / 8
            val role = when {
                drums -> "drums"
                pianoLike -> "piano"
                avg < 48 -> "bass"
                chordy -> "chords"
                avg >= 58 -> "melody"
                else -> "other"
            }
            TrackInfo(
                index = t, name = smf.trackNames[t], program = program, channel = channel, noteCount = ons.size, isDrums = drums,
                lowestNote = if (drums) null else ons.minOf { it.data1 }, highestNote = if (drums) null else ons.maxOf { it.data1 },
                isPianoLike = pianoLike, role = role,
            )
        }
        val pitched = smf.events.filter { it.isNoteOn && it.channel != DRUM_CHANNEL }
        val lastTick = smf.events.maxOfOrNull { it.tick } ?: 0L
        val duration = (map.tickToMs(lastTick) / 1000.0)
        val noteSeconds = if (pitched.isEmpty()) 0.0 else (map.tickToMs(pitched.maxOf { it.tick }) - map.tickToMs(pitched.minOf { it.tick })) / 1000.0
        val nps = if (noteSeconds > 0) pitched.size / noteSeconds else 0.0
        return MidiAnalysis(
            smf = smf, durationSec = duration.toInt(), tracks = tracks, noteSeconds = noteSeconds,
            lowestNote = pitched.minOfOrNull { it.data1 }, highestNote = pitched.maxOfOrNull { it.data1 },
            difficulty = when { nps < 3 -> Difficulty.EASY; nps < 7 -> Difficulty.MEDIUM; else -> Difficulty.HARD },
            fileHash = NotesFileStore.sha256(bytes),
        )
    }

    fun choosePianoTracks(tracks: List<TrackInfo>): List<Int> {
        val pitched = tracks.filter { !it.isDrums && it.noteCount > 0 }
        val piano = pitched.filter { it.isPianoLike || it.role == "piano" }
        if (piano.isNotEmpty()) return piano.map { it.index }
        val parts = pitched.filter { it.role in setOf("melody", "chords", "bass") }
        return (parts.ifEmpty { pitched }).map { it.index }
    }

    fun extract(smf: SmfFile, tracks: List<Int>, transposeSemitones: Int, tempoPercent: Int, trimStartMs: Long?, trimEndMs: Long?): SmfFile {
        val keep = tracks.toSet()
        val events0 = smf.events.filter { e ->
            val isNote = e.isNoteOn || e.isNoteOff
            (keep.isEmpty() || e.track in keep) && !(isNote && e.channel == DRUM_CHANNEL && keep.isEmpty())
        }
        // Trim (in the file's own time, before tempo scaling).
        val map = smf.tempoMap
        val startTick = trimStartMs?.let { map.msToTick(it.toDouble()) }?.coerceAtLeast(0) ?: 0L
        val endTick = trimEndMs?.let { map.msToTick(it.toDouble()) } ?: Long.MAX_VALUE
        val open = HashSet<Triple<Int, Int, Int>>()
        val trimmed = ArrayList<SmfEvent>()
        for (e in events0.sortedBy { it.tick }) {
            val key = Triple(e.track, e.channel, e.data1)
            when {
                e.isNoteOn -> if (e.tick in startTick until endTick) { open += key; trimmed += e.copy(tick = e.tick - startTick) }
                e.isNoteOff -> if (open.remove(key)) trimmed += e.copy(tick = (minOf(e.tick, endTick) - startTick).coerceAtLeast(0))
                else -> if (e.tick < endTick) trimmed += e.copy(tick = (e.tick - startTick).coerceAtLeast(0))
            }
        }
        val endShift = if (endTick == Long.MAX_VALUE) null else endTick - startTick
        open.forEach { (t, c, n) -> trimmed += SmfEvent(endShift ?: trimmed.maxOfOrNull { it.tick } ?: 0L, t, 0x80 or c, n, 0) }

        val transposed = if (transposeSemitones == 0) trimmed else trimmed.map { e ->
            if ((e.isNoteOn || e.isNoteOff) && e.channel != DRUM_CHANNEL) e.copy(data1 = (e.data1 + transposeSemitones).coerceIn(0, 127)) else e
        }

        // Meta: tempo changes before the trim start collapse to tick 0; everything else shifts.
        val pct = tempoPercent.coerceIn(10, 400)
        val meta = ArrayList<SmfMeta>()
        val tempos = smf.meta.filter { it.type == 0x51 && it.data.size == 3 }
        val startTempo = tempos.lastOrNull { it.tick <= startTick }
        val defaultUs = 500_000
        fun scaled(m: SmfMeta?, tick: Long): SmfMeta {
            val us = m?.let { ((it.data[0].toInt() and 0xFF) shl 16) or ((it.data[1].toInt() and 0xFF) shl 8) or (it.data[2].toInt() and 0xFF) } ?: defaultUs
            val v = (us.toLong() * 100 / pct).toInt().coerceIn(1, 0xFFFFFF)
            return SmfMeta(tick, m?.track ?: 0, 0x51, byteArrayOf((v shr 16).toByte(), (v shr 8).toByte(), v.toByte()))
        }
        if (pct != 100 || startTick > 0 || startTempo != null) meta += scaled(startTempo, 0)
        tempos.filter { it.tick > startTick && it.tick < endTick }.forEach { meta += scaled(it, it.tick - startTick) }
        smf.meta.filter { it.type != 0x51 && (keep.isEmpty() || it.track in keep || it.track == 0) }.forEach { m ->
            if (m.tick < endTick) meta += m.copy(tick = (m.tick - startTick).coerceAtLeast(0))
        }
        return SmfFile(smf.format, smf.ticksPerQuarter, transposed.sortedBy { it.tick }, meta.sortedBy { it.tick }, smf.trackNames.filterKeys { keep.isEmpty() || it in keep })
    }
}
