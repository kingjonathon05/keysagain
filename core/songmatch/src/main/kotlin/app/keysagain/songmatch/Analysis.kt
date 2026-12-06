package app.keysagain.songmatch

import app.keysagain.model.Difficulty
import app.keysagain.model.TempoChange
import app.keysagain.model.TempoMap
import app.keysagain.model.TrackInfo
import app.keysagain.model.midi.SmfEvent
import app.keysagain.model.midi.SmfFile
import app.keysagain.model.midi.SmfMeta
import java.security.MessageDigest
import kotlin.math.roundToInt

/** Internals of [MidiAnalyzer]. */
internal object Analysis {
    const val DRUM_CHANNEL = 9
    private const val CHORD_WINDOW_MS = 40.0

    data class Note(val track: Int, val channel: Int, val pitch: Int, val velocity: Int, val startTick: Long, val startMs: Double, val endMs: Double) {
        val drum get() = channel == DRUM_CHANNEL
    }

    data class TrackStat(val info: TrackInfo, val musicalRole: String, val medianPitch: Int, val chordFraction: Double)

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** MIDI's default tempo is 120 bpm until the first tempo event (TempoMap alone would assume 100). */
    fun tempoMap(smf: SmfFile): TempoMap {
        val t = smf.tempos
        val withStart = if (t.first().tick != 0L) listOf(TempoChange(0, 120.0)) + t else t
        return TempoMap(smf.ticksPerQuarter, withStart)
    }

    /** Splits a single multi-channel track into one track per channel (index = channel + 1); see [MidiAnalysis.smf]. */
    fun normalise(smf: SmfFile): SmfFile {
        val noteTracks = smf.events.filter { it.type == 0x90 || it.type == 0x80 }.map { it.track }.toSet()
        if (noteTracks.size != 1) return smf
        val channels = smf.events.filter { it.type in 0x80..0xE0 }.map { it.channel }.toSet()
        if (channels.size < 2) return smf
        val track = noteTracks.single()
        val events = smf.events.map { if (it.track == track) it.copy(track = it.channel + 1) else it }
        val meta = smf.meta.map { if (it.track == track) it.copy(track = 0) else it }
        val names = smf.trackNames[track]?.let { mapOf(0 to it) } ?: emptyMap()
        return SmfFile(1, smf.ticksPerQuarter, events, meta, names)
    }

    /** Pairs note-ons with note-offs (first in, first out per track/channel/pitch). Unclosed notes end at the last event. */
    fun notes(smf: SmfFile): List<Note> {
        val map = tempoMap(smf)
        val lastTick = (smf.events.maxOfOrNull { it.tick } ?: 0L)
        val open = HashMap<Triple<Int, Int, Int>, ArrayDeque<SmfEvent>>()
        val out = ArrayList<Note>()
        fun close(on: SmfEvent, endTick: Long) {
            out += Note(on.track, on.channel, on.data1, on.data2, on.tick, map.tickToMs(on.tick), map.tickToMs(maxOf(endTick, on.tick)))
        }
        for (e in smf.events) {
            val key = Triple(e.track, e.channel, e.data1)
            when {
                e.isNoteOn -> open.getOrPut(key) { ArrayDeque() }.addLast(e)
                e.isNoteOff -> open[key]?.removeFirstOrNull()?.let { close(it, e.tick) }
            }
        }
        open.values.forEach { q -> q.forEach { close(it, lastTick) } }
        out.sortWith(compareBy<Note> { it.startMs }.thenBy { it.pitch })
        return out
    }

    fun lastEventMs(smf: SmfFile): Double {
        val last = maxOf(smf.events.maxOfOrNull { it.tick } ?: 0L, smf.meta.maxOfOrNull { it.tick } ?: 0L)
        return tempoMap(smf).tickToMs(last)
    }

    fun unionSeconds(notes: List<Note>): Double {
        if (notes.isEmpty()) return 0.0
        val sorted = notes.sortedBy { it.startMs }
        var total = 0.0
        var s = sorted[0].startMs
        var e = sorted[0].endMs
        for (n in sorted.drop(1)) {
            if (n.startMs > e) {
                total += e - s
                s = n.startMs; e = n.endMs
            } else if (n.endMs > e) {
                e = n.endMs
            }
        }
        total += e - s
        return total / 1000.0
    }

    private val NON_PIANO_NAME = Regex(
        "bass|guitar|gtr|string|violin|viola|cello|flute|drum|perc|sax|trumpet|trombone|horn|voice|vocal|choir|synth|lead|pad|organ|clarinet|oboe|harp",
        RegexOption.IGNORE_CASE,
    )

    fun trackStats(smf: SmfFile, notes: List<Note>): List<TrackStat> {
        val byTrack = notes.groupBy { it.track }
        val stats = byTrack.keys.sorted().map { t ->
            val ns = byTrack.getValue(t)
            val channel = ns.groupingBy { it.channel }.eachCount().maxByOrNull { it.value }!!.key
            val drums = channel == DRUM_CHANNEL
            val program = smf.events.firstOrNull { it.track == t && it.type == 0xC0 && (it.channel == channel) }?.data1
                ?: smf.events.firstOrNull { it.track == t && it.type == 0xC0 }?.data1
            val name = smf.trackNames[t]?.trim()?.takeIf { it.isNotEmpty() }
            val pianoLike = !drums && when {
                program != null -> program in 0..7
                name != null && name.contains("piano", ignoreCase = true) -> true
                name != null && NON_PIANO_NAME.containsMatchIn(name) -> false
                else -> true // no program change: General MIDI plays acoustic grand
            }
            val pitches = ns.map { it.pitch }.sorted()
            val median = pitches[pitches.size / 2]
            val chordFraction = chordFraction(ns)
            val musical = when {
                drums -> "drums"
                program in 32..39 || (median < 48 && chordFraction < 0.3) -> "bass"
                chordFraction >= 0.45 -> "chords"
                chordFraction < 0.3 && median >= 55 -> "melody"
                else -> "other"
            }
            TrackStat(
                TrackInfo(
                    index = t, name = name, program = program, channel = channel, noteCount = ns.size, isDrums = drums,
                    lowestNote = pitches.first(), highestNote = pitches.last(), isPianoLike = pianoLike,
                    role = if (drums) "drums" else if (pianoLike) "piano" else musical,
                ),
                musical, median, chordFraction,
            )
        }
        // Make sure there is a melody when anything could be one: highest, least chordal, non-bass track.
        if (stats.none { it.musicalRole == "melody" }) {
            val cand = stats.filter { it.musicalRole == "other" || it.musicalRole == "chords" }
                .filter { it.chordFraction < 0.5 }
                .maxByOrNull { it.medianPitch - 40 * it.chordFraction + it.info.noteCount / 1000.0 }
            if (cand != null) {
                return stats.map {
                    if (it !== cand) it
                    else it.copy(musicalRole = "melody", info = if (it.info.isPianoLike) it.info else it.info.copy(role = "melody"))
                }
            }
        }
        return stats
    }

    /** Share of notes that start together (within 40 ms) with another note of the same track. */
    private fun chordFraction(ns: List<Note>): Double {
        if (ns.size < 2) return 0.0
        val starts = ns.map { it.startMs }.sorted()
        var together = 0
        for (i in starts.indices) {
            val near = (i > 0 && starts[i] - starts[i - 1] <= CHORD_WINDOW_MS) || (i < starts.size - 1 && starts[i + 1] - starts[i] <= CHORD_WINDOW_MS)
            if (near) together++
        }
        return together.toDouble() / starts.size
    }

    /** Piano tracks (unless every one of 3+ tracks claims to be piano), else melody + chords + bass, else the busiest tracks. */
    fun choose(stats: List<TrackStat>): List<Int> {
        val playable = stats.filter { !it.info.isDrums && it.info.noteCount > 0 }
        if (playable.isEmpty()) return emptyList()
        val piano = playable.filter { it.info.isPianoLike }
        if (piano.isNotEmpty() && !(piano.size == playable.size && playable.size >= 3)) return piano.map { it.info.index }.sorted()
        fun best(role: String) = playable.filter { it.musicalRole == role }.maxByOrNull { it.info.noteCount }
        val picks = listOfNotNull(best("melody"), best("chords"), best("bass")).map { it.info.index }
        if (picks.isNotEmpty()) return picks.distinct().sorted()
        return playable.sortedByDescending { it.info.noteCount }.take(2).map { it.info.index }.sorted()
    }

    /**
     * Points from note speed (onsets per second), chord size, hand span (90th percentile spread of each hand's notes in
     * a chord, split at middle C) and range; 0–2 points each: 0–2 EASY, 3–5 MEDIUM, 6–8 HARD.
     */
    fun difficulty(notes: List<Note>): Difficulty {
        if (notes.isEmpty()) return Difficulty.EASY
        val groups = ArrayList<MutableList<Note>>()
        for (n in notes.sortedBy { it.startMs }) {
            val g = groups.lastOrNull()
            if (g != null && n.startMs - g.first().startMs <= CHORD_WINDOW_MS) g += n else groups += mutableListOf(n)
        }
        val seconds = unionSeconds(notes).coerceAtLeast(1.0)
        val nps = groups.size / seconds
        val avgChord = notes.size.toDouble() / groups.size
        val spans = groups.flatMap { g ->
            listOf(g.filter { it.pitch < 60 }, g.filter { it.pitch >= 60 }).filter { it.size >= 2 }.map { h -> h.maxOf { it.pitch } - h.minOf { it.pitch } }
        }.sorted()
        val span90 = if (spans.isEmpty()) 0 else spans[((spans.size - 1) * 0.9).roundToInt()]
        val range = notes.maxOf { it.pitch } - notes.minOf { it.pitch }
        val points = (if (nps < 2.5) 0 else if (nps < 5.0) 1 else 2) +
            (if (avgChord < 1.5) 0 else if (avgChord < 2.5) 1 else 2) +
            (if (span90 <= 7) 0 else if (span90 <= 12) 1 else 2) +
            (if (range <= 24) 0 else if (range <= 40) 1 else 2)
        return when {
            points <= 2 -> Difficulty.EASY
            points <= 5 -> Difficulty.MEDIUM
            else -> Difficulty.HARD
        }
    }

    /** Smallest octave shift (0, -1, +1, -2, +2, -3, +3) leaving at most [MidiAnalyzer.RANGE_TOLERANCE] of notes outside. */
    fun bestOctaveShift(pitches: List<Int>, low: Int, high: Int): Int? {
        if (pitches.isEmpty()) return 0
        if (low > high) return null
        var best: Int? = null
        var bestOut = Int.MAX_VALUE
        for (k in listOf(0, -1, 1, -2, 2, -3, 3)) {
            val out = pitches.count { it + 12 * k !in low..high }
            if (out < bestOut) { bestOut = out; best = k }
        }
        return if (bestOut.toDouble() / pitches.size <= MidiAnalyzer.RANGE_TOLERANCE) best else null
    }

    fun noteName(p: Int): String = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")[Math.floorMod(p, 12)] + (Math.floorDiv(p, 12) - 1)

    private val CONDUCTOR_META = setOf(0x51, 0x58, 0x59)

    fun extract(smf: SmfFile, keep: Set<Int>, transpose: Int, tempoPercent: Int, trimStartMs: Long?, trimEndMs: Long?): SmfFile {
        val pct = tempoPercent.coerceIn(10, 400)
        val map = tempoMap(smf)
        val startTick = trimStartMs?.takeIf { it > 0 }?.let { map.msToTick(it.toDouble()) } ?: 0L
        val endTick = trimEndMs?.let { map.msToTick(it.toDouble()) } ?: Long.MAX_VALUE
        require(endTick > startTick) { "trim end must be after trim start" }
        fun shifted(tick: Long) = tick - startTick

        // Conductor meta (tempo, time and key signature) from any track goes to track 0; the state at the trim start is kept.
        val conductor = ArrayList<SmfMeta>()
        smf.meta.filter { it.type in CONDUCTOR_META }.groupBy { it.type }.forEach { (_, list) ->
            list.lastOrNull { it.tick <= startTick }?.let { conductor += it.copy(tick = 0, track = 0) }
            list.filter { it.tick > startTick && it.tick < endTick }.forEach { conductor += it.copy(tick = shifted(it.tick), track = 0) }
        }
        val scaledConductor = conductor.map { m ->
            if (m.type != 0x51 || m.data.size != 3) m else {
                val us = ((m.data[0].toInt() and 0xFF) shl 16) or ((m.data[1].toInt() and 0xFF) shl 8) or (m.data[2].toInt() and 0xFF)
                m.copy(data = tempoBytes((us.toLong() * 100 / pct).toInt()))
            }
        }.toMutableList()
        if (scaledConductor.none { it.type == 0x51 }) scaledConductor += SmfMeta(0, 0, 0x51, tempoBytes((500_000L * 100 / pct).toInt()))

        val otherMeta = smf.meta.filter { it.type !in CONDUCTOR_META && it.track in keep }
            .filter { it.type == 0x03 || (it.tick >= startTick && it.tick < endTick) }
            .map { if (it.type == 0x03) it.copy(tick = 0) else it.copy(tick = shifted(it.tick)) }

        val out = ArrayList<SmfEvent>()
        val lastProgram = HashMap<Pair<Int, Int>, SmfEvent>()
        val open = HashMap<Triple<Int, Int, Int>, Int>()
        for (e in smf.events) {
            if (e.track !in keep) continue
            if (e.tick < startTick) {
                if (e.type == 0xC0) lastProgram[e.track to e.channel] = e
                continue
            }
            val isNote = e.isNoteOn || e.isNoteOff
            val key = Triple(e.track, e.channel, e.data1)
            if (e.tick >= endTick) {
                // Close notes still sounding at the cut.
                if (e.isNoteOff && (open[key] ?: 0) > 0) {
                    open[key] = open.getValue(key) - 1
                    out += noteOff(e, endTick - startTick, transpose)
                }
                continue
            }
            if (!isNote) {
                out += e.copy(tick = shifted(e.tick))
                continue
            }
            val pitch = if (e.channel == DRUM_CHANNEL) e.data1 else e.data1 + transpose
            if (pitch !in 0..127) continue
            if (e.isNoteOn) {
                open[key] = (open[key] ?: 0) + 1
                out += e.copy(tick = shifted(e.tick), data1 = pitch)
            } else if ((open[key] ?: 0) > 0) {
                open[key] = open.getValue(key) - 1
                out += noteOff(e, shifted(e.tick), transpose)
            }
        }
        if (endTick != Long.MAX_VALUE) {
            // Notes with no note-off at all before the end of the file.
            open.filterValues { it > 0 }.forEach { (k, n) ->
                repeat(n) { out += SmfEvent(endTick - startTick, k.first, 0x80 or k.second, if (k.second == DRUM_CHANNEL) k.third else k.third + transpose, 0) }
            }
        }
        lastProgram.values.forEach { out += it.copy(tick = 0) }
        out.sortWith(compareBy<SmfEvent> { it.tick }.thenBy { if (it.isNoteOff) 0 else if (it.type == 0xC0) 1 else 2 })
        val metas = (scaledConductor + otherMeta).sortedBy { it.tick }
        val tracks = (out.map { it.track } + metas.map { it.track }).toSet()
        return SmfFile(
            format = if (tracks.size > 1) 1 else 0,
            ticksPerQuarter = smf.ticksPerQuarter,
            events = out,
            meta = metas,
            trackNames = smf.trackNames.filterKeys { it in keep },
        )
    }

    private fun noteOff(e: SmfEvent, tick: Long, transpose: Int): SmfEvent {
        val pitch = if (e.channel == DRUM_CHANNEL) e.data1 else e.data1 + transpose
        return e.copy(tick = tick, data1 = pitch)
    }

    private fun tempoBytes(us: Int): ByteArray {
        val v = us.coerceIn(1, 0xFFFFFF)
        return byteArrayOf((v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    }
}
