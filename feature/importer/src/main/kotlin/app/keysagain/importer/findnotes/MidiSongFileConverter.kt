package app.keysagain.importer.findnotes

import app.keysagain.data.findnotes.SongFileConverter
import app.keysagain.importer.simplify.Simplifier
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Difficulty
import app.keysagain.model.FindNotesRepository
import app.keysagain.model.LibrarySong
import app.keysagain.model.Piece
import app.keysagain.model.PieceLibrary
import app.keysagain.model.Score
import app.keysagain.model.ScoreSource
import app.keysagain.model.SongFile
import app.keysagain.model.midi.SmfFile
import app.keysagain.notation.ScoreImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import app.keysagain.importer.importing.Difficulty as ScoreDifficulty

/** Find Notes difficulty <-> the 1..10 piece scale. */
object DifficultyScale {
    fun toPiece(d: Difficulty): Int = when (d) { Difficulty.EASY -> 3; Difficulty.MEDIUM -> 6; Difficulty.HARD -> 9 }
    fun fromPiece(level: Int): Difficulty = when { level <= 4 -> Difficulty.EASY; level <= 7 -> Difficulty.MEDIUM; else -> Difficulty.HARD }
}

/**
 * Pure part of the conversion: SongFile + bytes -> practice score. Piano tracks (or the analyzer's pick), transpose,
 * tempo and trim go through MidiAnalyzer.extract, then ScoreImport.fromMidi; easy/medium files go through the simplifier.
 */
object SongFileScores {
    fun tracksFor(file: SongFile, bytes: ByteArray): List<Int> =
        file.pianoTracks.ifEmpty { SongMatchSafe.choosePianoTracks(SongMatchSafe.analyze(bytes)) }

    fun extracted(file: SongFile, bytes: ByteArray): SmfFile {
        val smf = try { SmfFile.parse(bytes) } catch (e: Exception) { throw IllegalArgumentException("That file isn't valid MIDI", e) }
        return SongMatchSafe.extract(smf, tracksFor(file, bytes), file.transposeSemitones, file.tempoPercent, file.trimStartMs, file.trimEndMs)
    }

    fun title(song: LibrarySong, file: SongFile): String {
        val base = file.displayName?.takeIf { it.isNotBlank() } ?: song.title
        return if (file.arrangementLevel == ArrangementLevel.FULL) base
        else "$base (${file.arrangementLevel.name.lowercase().replaceFirstChar { it.uppercase() }})"
    }

    fun score(song: LibrarySong, file: SongFile, bytes: ByteArray, simplifier: Simplifier?): Score {
        val id = SongFileConverter.pieceIdFor(file)
        val title = title(song, file)
        var score = ScoreImport.fromMidi(extracted(file, bytes), id, title).copy(composer = song.artist, source = ScoreSource.MIDI)
        if (score.notes.isEmpty()) throw IllegalArgumentException("The chosen tracks have no notes")
        if (file.arrangementLevel != ArrangementLevel.FULL && simplifier != null) {
            score = simplifier.simplify(score, file.arrangementLevel).copy(id = id, title = title, composer = song.artist)
        }
        return score
    }
}

/** The real [SongFileConverter]: saves the converted piece through [PieceLibrary] (user pieces live in UserPieceStore). */
@Singleton
class MidiSongFileConverter @Inject constructor(
    private val library: PieceLibrary,
    private val simplifier: Simplifier,
    private val repo: FindNotesRepository,
) : SongFileConverter {
    override suspend fun convert(song: LibrarySong, file: SongFile, bytes: ByteArray): SongFile = withContext(Dispatchers.Default) {
        val score = SongFileScores.score(song, file, bytes, simplifier)
        val level = ScoreDifficulty.estimate(score)
        val pieceDifficulty = if (file.arrangementLevel == ArrangementLevel.FULL) file.difficulty?.let(DifficultyScale::toPiece) ?: level else level
        val parent = if (file.arrangementLevel == ArrangementLevel.FULL) null else parentPieceId(song, file)
        val piece = Piece(
            id = score.id,
            title = score.title,
            composer = song.artist,
            difficulty = pieceDifficulty,
            arrangementLevel = file.arrangementLevel,
            source = ScoreSource.MIDI,
            parentPieceId = parent,
            tags = listOfNotNull("find-notes", "song:${song.id}", song.spotifyTrackId?.let { "spotify:$it" }, if (parent != null) "arrangement" else null),
        )
        val stored = library.add(piece, score)
        file.copy(pieceId = stored.id, difficulty = file.difficulty ?: DifficultyScale.fromPiece(level))
    }

    /** The FULL version of the same file, else the song's preferred file. */
    private suspend fun parentPieceId(song: LibrarySong, file: SongFile): String? {
        val files = repo.observeFiles(song.id).first()
        return files.firstOrNull { it.arrangementLevel == ArrangementLevel.FULL && it.fileHash == file.fileHash && it.pieceId != null }?.pieceId
            ?: files.firstOrNull { it.id == song.preferredFileId }?.pieceId
            ?: files.firstOrNull { it.arrangementLevel == ArrangementLevel.FULL && it.pieceId != null }?.pieceId
    }
}
