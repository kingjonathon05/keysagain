package app.keysagain.importer.importing

import app.keysagain.importer.common.DraftNote
import app.keysagain.importer.common.ScoreBuilder
import app.keysagain.model.Hand
import app.keysagain.model.KeySignature
import app.keysagain.model.Mode
import app.keysagain.model.Score
import app.keysagain.model.ScoreSource
import app.keysagain.model.TimeSignature
import app.keysagain.model.midi.SmfFile
import app.keysagain.notation.ScoreImport

enum class ImportKind(val label: String) {
    MUSICXML("MusicXML"), MXL("Compressed MusicXML"), MIDI("MIDI"), PDF("PDF"), IMAGE("Image"), AUDIO("Audio"), UNKNOWN("Unknown");
}

/** Recognises an import by its first bytes, falling back to name and MIME type. */
object ImportKinds {
    fun detect(name: String?, mime: String?, head: ByteArray): ImportKind {
        fun at(i: Int, s: String) = head.size >= i + s.length && (s.indices).all { head[i + it] == s[it].code.toByte() }
        val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        when {
            at(0, "MThd") -> return ImportKind.MIDI
            at(0, "%PDF") -> return ImportKind.PDF
            at(0, "PK\u0003\u0004") -> return if (ext == "mxl" || mime?.contains("musicxml") == true || ext != "zip") ImportKind.MXL else ImportKind.UNKNOWN
            at(0, "\u0089PNG") || (head.size > 2 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()) ||
                (at(0, "RIFF") && at(8, "WEBP")) -> return ImportKind.IMAGE
            at(0, "ID3") || at(0, "fLaC") || at(0, "OggS") || (at(0, "RIFF") && at(8, "WAVE")) || at(4, "ftyp") ||
                (head.size > 1 && head[0] == 0xFF.toByte() && head[1] != 0xFE.toByte() && (head[1].toInt() and 0xE0) == 0xE0) -> return ImportKind.AUDIO
        }
        val text = String(head, 0, minOf(head.size, 2048), Charsets.UTF_8)
        if (text.contains("<score-partwise") || text.contains("<score-timewise") || text.contains("MusicXML")) return ImportKind.MUSICXML
        return when {
            ext in setOf("musicxml", "xml") -> ImportKind.MUSICXML
            ext == "mxl" -> ImportKind.MXL
            ext in setOf("mid", "midi", "kar") -> ImportKind.MIDI
            ext == "pdf" -> ImportKind.PDF
            ext in setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus") || mime?.startsWith("audio/") == true -> ImportKind.AUDIO
            ext in setOf("png", "jpg", "jpeg", "webp") || mime?.startsWith("image/") == true -> ImportKind.IMAGE
            text.trimStart().startsWith("<?xml") -> ImportKind.MUSICXML
            else -> ImportKind.UNKNOWN
        }
    }
}

sealed class ScoreParseException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** The notation module's parser hasn't been built yet (step-zero stub). */
    class ParserUnavailable(format: String, cause: Throwable? = null) :
        ScoreParseException("$format reading isn't available in this build yet. Try a MIDI file, or update the app.", cause)
    class Invalid(message: String, cause: Throwable? = null) : ScoreParseException(message, cause)
}

/** Parses score files via :core:notation's [ScoreImport], with an in-module MIDI fallback. */
object ScoreParsing {
    fun parse(kind: ImportKind, bytes: ByteArray, id: String, title: String): Score = when (kind) {
        ImportKind.MUSICXML -> guard("MusicXML") {
            val xml = decodeXml(bytes)
            ScoreImport.fromMusicXml(xml, id)
        }.withTitle(title)
        ImportKind.MXL -> guard("MusicXML") { ScoreImport.fromMxl(bytes, id) }.withTitle(title)
        ImportKind.MIDI -> {
            val smf = try { SmfFile.parse(bytes) } catch (e: Exception) { throw ScoreParseException.Invalid("That MIDI file couldn't be read (${e.message})", e) }
            try {
                ScoreImport.fromMidi(smf, id, title)
            } catch (_: NotImplementedError) {
                MidiToScore.convert(smf, id, title)
            } catch (e: Exception) {
                throw ScoreParseException.Invalid("That MIDI file couldn't be read (${e.message})", e)
            }
        }
        else -> throw ScoreParseException.Invalid("${kind.label} files can't be read as a score")
    }.also { if (it.notes.isEmpty()) throw ScoreParseException.Invalid("No notes found in that file") }

    private inline fun guard(format: String, block: () -> Score): Score = try {
        block()
    } catch (e: NotImplementedError) {
        throw ScoreParseException.ParserUnavailable(format, e)
    } catch (e: ScoreParseException) {
        throw e
    } catch (e: Exception) {
        throw ScoreParseException.Invalid("That $format file couldn't be read (${e.message ?: e::class.simpleName})", e)
    }

    private fun Score.withTitle(fallback: String) = if (title.isBlank()) copy(title = fallback) else this

    /** UTF-8 by default; honours a UTF-16 BOM. */
    fun decodeXml(bytes: ByteArray): String = when {
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> String(bytes, Charsets.UTF_16BE)
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> String(bytes, Charsets.UTF_16LE)
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        else -> String(bytes, Charsets.UTF_8)
    }
}

/**
 * MIDI → Score used until :core:notation's ScoreImport.fromMidi lands. Pairs note-ons with note-offs per
 * channel and pitch; assigns hands by track (two or more note tracks: the lower one is the left hand), else by
 * channel, else a split at middle C. Percussion (channel 10) is skipped.
 */
object MidiToScore {
    fun convert(smf: SmfFile, id: String, title: String): Score {
        data class Open(val tick: Long, val velocity: Int, val track: Int)
        val open = HashMap<Int, ArrayDeque<Open>>() // key = channel*128 + pitch
        data class Raw(val pitch: Int, val start: Long, val dur: Long, val vel: Int, val track: Int, val channel: Int)
        val raw = ArrayList<Raw>()
        for (e in smf.events) {
            if (e.channel == 9) continue
            val key = e.channel * 128 + e.data1
            when {
                e.isNoteOn -> open.getOrPut(key) { ArrayDeque() }.addLast(Open(e.tick, e.data2, e.track))
                e.isNoteOff -> open[key]?.removeFirstOrNull()?.let { o -> raw += Raw(e.data1, o.tick, (e.tick - o.tick).coerceAtLeast(1), o.velocity, o.track, e.channel) }
            }
        }
        val endTick = smf.events.maxOfOrNull { it.tick } ?: 0L
        for ((key, q) in open) for (o in q) raw += Raw(key % 128, o.tick, (endTick - o.tick).coerceAtLeast(smf.ticksPerQuarter.toLong()), o.velocity, o.track, key / 128)

        val byTrack = raw.groupBy { it.track }.filterValues { it.isNotEmpty() }
        val byChannel = raw.groupBy { it.channel }
        val handOf: (Raw) -> Hand = when {
            byTrack.size >= 2 -> {
                val lowest = byTrack.minBy { (_, ns) -> ns.map { it.pitch }.average() }.key
                ({ r -> if (r.track == lowest) Hand.LEFT else Hand.RIGHT })
            }
            byChannel.size >= 2 -> {
                val lowest = byChannel.minBy { (_, ns) -> ns.map { it.pitch }.average() }.key
                ({ r -> if (r.channel == lowest) Hand.LEFT else Hand.RIGHT })
            }
            else -> ({ r -> if (r.pitch < 60) Hand.LEFT else Hand.RIGHT })
        }
        val sigs = smf.timeSignatures.map { (tick, ts) -> tick to TimeSignature(ts.first, ts.second) }.ifEmpty { listOf(0L to TimeSignature(4, 4)) }
        val keys = smf.meta.filter { it.type == 0x59 && it.data.size >= 2 }.map {
            KeySignature(it.tick, it.data[0].toInt().coerceIn(-7, 7), if (it.data[1].toInt() == 1) Mode.MINOR else Mode.MAJOR)
        }.distinctBy { it.tick }
        val name = title.ifBlank { smf.trackNames.values.firstOrNull { it.isNotBlank() } ?: "Imported MIDI" }
        return ScoreBuilder.build(
            id = id,
            title = name,
            notes = raw.map { DraftNote(it.pitch, it.start, it.dur, handOf(it), velocity = it.vel) },
            ticksPerQuarter = smf.ticksPerQuarter,
            timeSignatures = sigs,
            tempos = smf.tempos,
            keySignatures = keys.ifEmpty { listOf(KeySignature(0, 0, Mode.MAJOR)) },
            source = ScoreSource.MIDI,
        )
    }
}
