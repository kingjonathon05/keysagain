package app.keysagain.importer.findnotes

import app.keysagain.data.findnotes.NotesFileStore
import app.keysagain.data.findnotes.SongFileConverter
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.FindNotesRepository
import app.keysagain.model.LibrarySong
import app.keysagain.model.NotesSearchResult
import app.keysagain.model.NotesSource
import app.keysagain.model.Piece
import app.keysagain.model.Score
import app.keysagain.model.ScoreSource
import app.keysagain.model.SongFile
import app.keysagain.notation.ScoreExport
import app.keysagain.remote.notes.NotesClient
import kotlinx.coroutines.flow.first
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Where a save came from, to attach it to the right library song. */
data class SongRef(val title: String, val artist: String?, val spotifyTrackId: String? = null, val librarySongId: String? = null)

/**
 * Every Find Notes write the screens make: save a search result (download via the backend, store under notes/,
 * create LibrarySong + SongFile, convert to a piece), edit/re-convert, arrange, import the user's own files, delete.
 */
@Singleton
class FindNotesService @Inject constructor(
    private val repo: FindNotesRepository,
    private val store: NotesFileStore,
    private val client: NotesClient,
    private val converter: SongFileConverter,
) {
    var clock: () -> Long = System::currentTimeMillis
    var newId: () -> String = { UUID.randomUUID().toString() }

    /** Existing library song for [ref] (by id, Spotify id, or same title + artist), or a new one (not yet stored). */
    suspend fun songFor(ref: SongRef): LibrarySong {
        ref.librarySongId?.let { id -> repo.song(id)?.let { return it } }
        val all = repo.observeLibrary().first()
        ref.spotifyTrackId?.let { t -> all.firstOrNull { it.spotifyTrackId == t }?.let { return it } }
        val key = LibraryLogic.songKey(ref.title, ref.artist)
        all.firstOrNull { LibraryLogic.songKey(it.title, it.artist) == key }?.let { return if (it.spotifyTrackId == null && ref.spotifyTrackId != null) it.copy(spotifyTrackId = ref.spotifyTrackId) else it }
        val now = clock()
        return LibrarySong(newId(), ref.title.trim().ifBlank { "Untitled" }, ref.artist?.trim()?.ifBlank { null }, spotifyTrackId = ref.spotifyTrackId, addedAtMs = now, updatedAtMs = now)
    }

    /** Downloads a search result through the backend and saves it as a new version. Returns the converted file. */
    suspend fun saveResult(result: NotesSearchResult, pianoTracks: List<Int>, ref: SongRef, bytes: ByteArray? = null): SongFile {
        val data = bytes ?: client.resultFile(result.id)
        val (hash, path) = store.write(data)
        val song = songFor(ref)
        // Same bytes already saved for this song: reuse that version.
        repo.observeFiles(song.id).first().firstOrNull { it.fileHash == hash && it.arrangementLevel == ArrangementLevel.FULL }?.let { existing ->
            return if (existing.pianoTracks != pianoTracks) edit(existing.copy(pianoTracks = pianoTracks)) else existing
        }
        val file = SongFile(
            id = newId(), librarySongId = song.id, source = result.source, originalUrl = result.fileUrl, pageUrl = result.pageUrl,
            localPath = path, fileHash = hash, pianoTracks = pianoTracks, matchScore = result.matchScore, difficulty = result.difficulty,
            durationSec = result.durationSec, addedAtMs = clock(),
        )
        return add(song, file, data)
    }

    /**
     * Wraps a piece the user imported with the existing flows (MIDI/MusicXML file, audio transcription, chords) as a
     * Find Notes version. The bytes stored are the piece exported as MIDI, so every version is a MIDI file.
     */
    suspend fun saveImportedPiece(piece: Piece, score: Score, ref: SongRef): SongFile {
        val bytes = ScoreExport.toMidi(score).toBytes()
        val (hash, path) = store.write(bytes)
        val song = songFor(ref)
        val source = if (piece.source == ScoreSource.AUDIO_TRANSCRIPTION) NotesSource.AUDIO_TRANSCRIPTION else NotesSource.USER_IMPORT
        val file = SongFile(
            id = newId(), librarySongId = song.id, source = source, localPath = path, fileHash = hash, pieceId = piece.id,
            difficulty = DifficultyScale.fromPiece(piece.difficulty), displayName = piece.title.takeIf { it != song.title }, addedAtMs = clock(),
        )
        repo.upsertSong(song.copy(preferredFileId = song.preferredFileId ?: file.id, difficulty = song.difficulty ?: file.difficulty, updatedAtMs = clock()))
        repo.upsertFile(file)
        return file
    }

    private suspend fun add(song: LibrarySong, file: SongFile, bytes: ByteArray): SongFile {
        repo.upsertSong(song.copy(preferredFileId = song.preferredFileId ?: file.id, difficulty = song.difficulty ?: file.difficulty, updatedAtMs = clock()))
        repo.upsertFile(file)
        val converted = converter.convert(repo.song(song.id)!!, file, bytes)
        repo.upsertFile(converted)
        return converted
    }

    /** Stores edits (rename, piano track, key, tempo, trim) and re-converts when they change the notes. */
    suspend fun edit(file: SongFile): SongFile {
        val old = repo.file(file.id)
        repo.upsertFile(file)
        val notesChanged = old == null || SongFileConverter.conversionKey(old) != SongFileConverter.conversionKey(file) ||
            old.displayName != file.displayName || file.pieceId == null
        return if (notesChanged) reconvert(file) else file
    }

    suspend fun reconvert(file: SongFile): SongFile {
        val song = repo.song(file.librarySongId) ?: error("This song is no longer in your library")
        val bytes = store.read(file) ?: error("The file isn't on this phone yet; it downloads on the next sync")
        val converted = converter.convert(song, file, bytes)
        repo.upsertFile(converted)
        return converted
    }

    /** New easy/medium/full version of [file] made by the arrangement simplifier. */
    suspend fun arrange(file: SongFile, level: ArrangementLevel): SongFile {
        repo.observeFiles(file.librarySongId).first().firstOrNull { it.fileHash == file.fileHash && it.arrangementLevel == level && sameEdits(it, file) }?.let { return it }
        val copy = file.copy(id = newId(), arrangementLevel = level, pieceId = null, addedAtMs = clock())
        repo.upsertFile(copy)
        return reconvert(copy)
    }

    private fun sameEdits(a: SongFile, b: SongFile) =
        a.pianoTracks == b.pianoTracks && a.transposeSemitones == b.transposeSemitones && a.tempoPercent == b.tempoPercent && a.trimStartMs == b.trimStartMs && a.trimEndMs == b.trimEndMs

    suspend fun setPreferred(file: SongFile) {
        val song = repo.song(file.librarySongId) ?: return
        repo.upsertSong(song.copy(preferredFileId = file.id, difficulty = file.difficulty ?: song.difficulty, updatedAtMs = clock()))
    }

    suspend fun toggleFavourite(songId: String) {
        val song = repo.song(songId) ?: return
        repo.upsertSong(song.copy(favourite = !song.favourite, updatedAtMs = clock()))
    }

    suspend fun renameSong(songId: String, title: String, artist: String?) {
        val song = repo.song(songId) ?: return
        repo.upsertSong(song.copy(title = title.trim().ifBlank { song.title }, artist = artist?.trim()?.ifBlank { null }, updatedAtMs = clock()))
    }

    suspend fun deleteFile(file: SongFile) = repo.deleteFile(file.id)
    suspend fun deleteSong(songId: String) = repo.deleteSong(songId)
}
