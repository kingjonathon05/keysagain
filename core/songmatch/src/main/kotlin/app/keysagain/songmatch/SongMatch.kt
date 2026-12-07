package app.keysagain.songmatch

import app.keysagain.model.Difficulty
import app.keysagain.model.MatchBreakdown
import app.keysagain.model.NotesSource
import app.keysagain.model.TrackInfo
import app.keysagain.model.midi.SmfFile
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * FROZEN CONTRACT — Find Notes analysis API (owner: backend workstream). Signatures fixed.
 *
 * [smf] is the *normalised* file: a format-0 file whose single track carries several channels is split into one track
 * per channel (track index = channel + 1, tempo/meta stay on track 0), so [TrackInfo.index] always names a track of
 * [smf] that [MidiAnalyzer.extract] can keep. Other files are returned as parsed.
 */
data class MidiAnalysis(
    val smf: SmfFile,
    val durationSec: Int,
    val tracks: List<TrackInfo>,
    /** Seconds of actual (non-drum) notes. */
    val noteSeconds: Double,
    val lowestNote: Int?,
    val highestNote: Int?,
    val difficulty: Difficulty,
    val fileHash: String,
)

sealed interface QualityCheck {
    data class Pass(val analysis: MidiAnalysis, val transposeOctaves: Int) : QualityCheck
    data class Fail(val reason: String) : QualityCheck
}

object MidiAnalyzer {
    /** Minimum seconds of sounding non-drum notes for a file to pass [check]. (Addition.) */
    const val MIN_NOTE_SECONDS = 30.0

    /** Share of the piano part's notes that may stay outside the keyboard after the octave shift. (Addition.) */
    const val RANGE_TOLERANCE = 0.02

    /** Parses and analyses a file. Throws IllegalArgumentException on invalid MIDI. */
    fun analyze(bytes: ByteArray): MidiAnalysis {
        val parsed = try {
            SmfFile.parse(bytes)
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            // Truncated chunks surface as index errors from the reader.
            throw IllegalArgumentException("broken MIDI data (${e.javaClass.simpleName})", e)
        }
        require(parsed.ticksPerQuarter > 0) { "bad MIDI division" }
        val smf = Analysis.normalise(parsed)
        val notes = Analysis.notes(smf)
        val stats = Analysis.trackStats(smf, notes)
        val nonDrum = notes.filter { !it.drum }
        val endMs = maxOf(notes.maxOfOrNull { it.endMs } ?: 0.0, Analysis.lastEventMs(smf))
        val chosen = Analysis.choose(stats).toSet()
        val pianoNotes = nonDrum.filter { it.track in chosen }
        return MidiAnalysis(
            smf = smf,
            durationSec = (endMs / 1000.0).roundToInt(),
            tracks = stats.map { it.info },
            noteSeconds = Analysis.unionSeconds(nonDrum),
            lowestNote = nonDrum.minOfOrNull { it.pitch },
            highestNote = nonDrum.maxOfOrNull { it.pitch },
            difficulty = Analysis.difficulty(pianoNotes.ifEmpty { nonDrum }),
            fileHash = Analysis.sha256(bytes),
        )
    }

    /** Plan's checks 1–3: valid MIDI, >= 30 s of non-drum notes, fits [lowestNote]..[highestNote] or can by octave shift. */
    fun check(bytes: ByteArray, lowestNote: Int, highestNote: Int): QualityCheck {
        val a = try {
            analyze(bytes)
        } catch (e: IllegalArgumentException) {
            return QualityCheck.Fail("Not a valid MIDI file: ${e.message}")
        }
        val notes = Analysis.notes(a.smf)
        if (notes.isEmpty()) return QualityCheck.Fail("The file has no notes")
        if (notes.all { it.drum }) return QualityCheck.Fail("Drums only")
        if (a.noteSeconds < MIN_NOTE_SECONDS) {
            return QualityCheck.Fail("Only ${a.noteSeconds.roundToInt()} s of notes (needs ${MIN_NOTE_SECONDS.roundToInt()} s)")
        }
        val chosen = choosePianoTracks(a).toSet()
        val part = notes.filter { !it.drum && it.track in chosen }.map { it.pitch }.ifEmpty { notes.filter { !it.drum }.map { it.pitch } }
        val shift = Analysis.bestOctaveShift(part, lowestNote, highestNote)
            ?: return QualityCheck.Fail(
                "Notes ${Analysis.noteName(part.min())}–${Analysis.noteName(part.max())} don't fit the keyboard " +
                    "(${Analysis.noteName(lowestNote)}–${Analysis.noteName(highestNote)}), even moved by octaves",
            )
        return QualityCheck.Pass(a, shift)
    }

    /** Picks the track indexes to use as the piano part: piano tracks, else melody + chords (+ bass). */
    fun choosePianoTracks(analysis: MidiAnalysis): List<Int> =
        Analysis.choose(Analysis.trackStats(analysis.smf, Analysis.notes(analysis.smf)))

    /** A new SmfFile keeping only [tracks] (+ tempo/meta), optionally transposed, tempo-scaled and trimmed. */
    fun extract(smf: SmfFile, tracks: List<Int>, transposeSemitones: Int = 0, tempoPercent: Int = 100, trimStartMs: Long? = null, trimEndMs: Long? = null): SmfFile =
        Analysis.extract(smf, tracks.toSet(), transposeSemitones, tempoPercent, trimStartMs, trimEndMs)
}

/**
 * Match score out of 100 (plan: title 40, artist 20, length 15, piano-friendly 15, source 10).
 *
 * Unknown parts are imputed, not punished: when there is no Spotify length (or the file has none) the length part
 * scores the same share of its 15 points as the known parts score of theirs (title + artist + piano + source, out of
 * 85); when the query has no artist the artist part scores the same share of its 20 points as the title does of its 40.
 * So a file isn't marked down because Spotify gave no length, and every part stays within its maximum.
 */
object MatchScorer {
    /** Lower-cases and strips "Remastered", "feat.", brackets, punctuation, "(Live)" etc. */
    fun normalizeTitle(s: String): String = TextMatch.normalizeTitle(s)

    fun score(
        queryTitle: String,
        queryArtist: String?,
        queryDurationMs: Long?,
        candidateTitle: String,
        candidateArtist: String?,
        candidateFileName: String?,
        analysis: MidiAnalysis,
        source: NotesSource,
        sourceWeight: Int,
    ): MatchBreakdown {
        val text = textScore(queryTitle, queryArtist, candidateTitle, candidateArtist, candidateFileName)
        val piano = pianoPoints(analysis)
        val src = sourceWeight.coerceIn(0, 10)
        val fileMs = analysis.durationSec * 1000L
        val length = if (queryDurationMs == null || queryDurationMs <= 0 || fileMs <= 0) {
            (15.0 * (text.title + text.artist + piano + src) / 85.0).roundToInt().coerceIn(0, 15)
        } else {
            lengthPoints(queryDurationMs, fileMs)
        }
        return MatchBreakdown(text.title, text.artist, length, piano, src)
    }

    /** Title (0..40) and artist (0..20) parts only: used to rank listings before downloading anything. (Addition.) */
    fun textScore(queryTitle: String, queryArtist: String?, candidateTitle: String, candidateArtist: String?, candidateFileName: String?): TextScore {
        val plain = textScoreOf(queryTitle, queryArtist, candidateTitle, candidateArtist, candidateFileName)
        if (!queryArtist.isNullOrBlank()) return plain
        // Free text that names the artist as well ("let it be beatles"): score it as title + artist when the
        // candidate's artist makes up the start or end of the query.
        val split = TextMatch.splitTitleArtist(queryTitle, candidateArtist) ?: return plain
        val asPair = textScoreOf(split.first, split.second, candidateTitle, candidateArtist, candidateFileName)
        return if (asPair.total > plain.total) asPair else plain
    }

    private fun textScoreOf(queryTitle: String, queryArtist: String?, candidateTitle: String, candidateArtist: String?, candidateFileName: String?): TextScore {
        val artistTokens = queryArtist?.let { TextMatch.artistTokens(it) }.orEmpty()
        val titleSim = maxOf(
            TextMatch.titleSimilarity(queryTitle, candidateTitle, artistTokens, candidateArtist),
            candidateFileName?.let { TextMatch.titleSimilarity(queryTitle, it, artistTokens, candidateArtist) } ?: 0.0,
        )
        val title = (40 * titleSim).roundToInt().coerceIn(0, 40)
        val artist = if (queryArtist.isNullOrBlank()) {
            (20 * titleSim).roundToInt().coerceIn(0, 20)
        } else {
            val sim = TextMatch.artistSimilarity(queryArtist, candidateArtist, listOfNotNull(candidateTitle, candidateFileName))
            (20 * sim).roundToInt().coerceIn(0, 20)
        }
        return TextScore(title, artist)
    }

    /** (Addition.) */
    data class TextScore(val title: Int, val artist: Int) {
        val total get() = title + artist
    }

    /** 15 within 10 % of the Spotify length, 0 at 60 % or more off, linear in between. */
    internal fun lengthPoints(queryMs: Long, fileMs: Long): Int {
        val r = abs(fileMs - queryMs).toDouble() / queryMs
        return when {
            r <= 0.10 -> 15
            r >= 0.60 -> 0
            else -> (15 * (0.60 - r) / 0.50).roundToInt()
        }
    }

    /** 15 = piano part covering both hands; 12 = one-hand piano part; 10 = clear melody + chords; 6 = melody only. */
    internal fun pianoPoints(a: MidiAnalysis): Int {
        val playable = a.tracks.filter { !it.isDrums && it.noteCount > 0 }
        val piano = playable.filter { it.isPianoLike }
        if (piano.isNotEmpty()) {
            val lo = piano.minOf { it.lowestNote ?: 60 }
            val hi = piano.maxOf { it.highestNote ?: 60 }
            return if (hi - lo >= 24 || piano.size >= 2) 15 else 12
        }
        val roles = playable.map { it.role }.toSet()
        return when {
            "melody" in roles && "chords" in roles -> 10
            "melody" in roles -> 6
            playable.isNotEmpty() -> 3
            else -> 0
        }
    }
}
