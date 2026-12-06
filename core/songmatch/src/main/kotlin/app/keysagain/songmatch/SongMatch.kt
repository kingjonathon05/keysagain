package app.keysagain.songmatch

import app.keysagain.model.Difficulty
import app.keysagain.model.MatchBreakdown
import app.keysagain.model.NotesSource
import app.keysagain.model.TrackInfo
import app.keysagain.model.midi.SmfFile

/**
 * FROZEN CONTRACT — Find Notes analysis API (owner: backend workstream). Signatures fixed; bodies are stubs.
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
    /** Parses and analyses a file. Throws IllegalArgumentException on invalid MIDI. */
    fun analyze(bytes: ByteArray): MidiAnalysis = TODO("backend workstream")

    /** Plan's checks 1–3: valid MIDI, >= 30 s of non-drum notes, fits [lowestNote]..[highestNote] or can by octave shift. */
    fun check(bytes: ByteArray, lowestNote: Int, highestNote: Int): QualityCheck = TODO("backend workstream")

    /** Picks the track indexes to use as the piano part: piano tracks, else melody + chords (+ bass). */
    fun choosePianoTracks(analysis: MidiAnalysis): List<Int> = TODO("backend workstream")

    /** A new SmfFile keeping only [tracks] (+ tempo/meta), optionally transposed, tempo-scaled and trimmed. */
    fun extract(smf: SmfFile, tracks: List<Int>, transposeSemitones: Int = 0, tempoPercent: Int = 100, trimStartMs: Long? = null, trimEndMs: Long? = null): SmfFile = TODO("backend workstream")
}

object MatchScorer {
    /** Lower-cases and strips "Remastered", "feat.", brackets, punctuation, "(Live)" etc. */
    fun normalizeTitle(s: String): String = TODO("backend workstream")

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
    ): MatchBreakdown = TODO("backend workstream")
}
