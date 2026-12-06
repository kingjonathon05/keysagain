package app.keysagain.remote.notes

import android.util.Log
import app.keysagain.data.findnotes.NotesFileStore
import app.keysagain.data.findnotes.SongFileConverter
import app.keysagain.model.FindNotesRepository
import app.keysagain.model.LibrarySong
import app.keysagain.model.NotesSource
import app.keysagain.model.SongFile
import app.keysagain.model.SpotifyMatch
import app.keysagain.model.remote.FindNotesSyncPull
import app.keysagain.model.remote.FindNotesSyncPush
import app.keysagain.model.remote.Stamped
import app.keysagain.remote.api.BackendException
import app.keysagain.remote.sync.LedgerEntry
import app.keysagain.remote.sync.contentHash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/**
 * Find Notes part of [app.keysagain.remote.sync.SyncEngine]: library songs, song files and Spotify match edits go up
 * (last write wins through the sync ledger, deletions as tombstones); songs, files, picked Spotify songs and the
 * find-all status come down. After a pull, [transfer] downloads bytes the phone doesn't have yet (verifying sha-256),
 * converts new files into practice pieces, and backs up the bytes of the user's own imports.
 *
 * Ledger keys: `fn-song:<id>`, `fn-file:<id>`, `fn-match:<spotifyTrackId>`, `fn-bytes:<fileHash>` (uploaded).
 */
class FindNotesSync(
    private val repo: FindNotesRepository,
    private val store: NotesFileStore,
    private val client: NotesClient,
    private val json: Json,
    private val converter: SongFileConverter? = null,
    private val listener: FindAllListener? = null,
) {
    class PendingPush(val request: FindNotesSyncPush, val ledger: Map<String, LedgerEntry>) {
        val isEmpty get() = request.songs.isEmpty() && request.files.isEmpty() && request.matches.isEmpty()
    }

    private fun <T> hash(ser: KSerializer<T>, v: T) = contentHash(json.encodeToJsonElement(ser, v))

    /** Device-specific fields are not synced: the local path, and the piece id (each device converts for itself). */
    private fun SongFile.portable() = copy(localPath = null, pieceId = null)

    suspend fun collectPush(book: Map<String, LedgerEntry>, now: Long): PendingPush {
        val ledger = HashMap<String, LedgerEntry>()
        val songs = mutableListOf<Stamped<LibrarySong>>()
        val files = mutableListOf<Stamped<SongFile>>()
        val matches = mutableListOf<Stamped<SpotifyMatch>>()

        val localSongs = repo.observeLibrary().first()
        for (s in localSongs) {
            val key = "$SONG${s.id}"
            val h = hash(LibrarySong.serializer(), s)
            if (book[key]?.hash != h) { songs += Stamped(s, now); ledger[key] = LedgerEntry(h, now) }
        }
        val localFiles = repo.allFiles()
        for (f in localFiles) {
            val key = "$FILE${f.id}"
            val p = f.portable()
            val h = hash(SongFile.serializer(), p)
            if (book[key]?.hash != h) { files += Stamped(p, now); ledger[key] = LedgerEntry(h, now) }
        }
        // Tombstones for records the ledger knows about that are gone locally.
        val songIds = localSongs.mapTo(HashSet()) { it.id }
        val fileIds = localFiles.mapTo(HashSet()) { it.id }
        for ((key, entry) in book) {
            if (entry.hash == DELETED) continue
            if (key.startsWith(SONG) && key.removePrefix(SONG) !in songIds) {
                songs += Stamped(LibrarySong(key.removePrefix(SONG), "", addedAtMs = 0), now, deleted = true)
                ledger[key] = LedgerEntry(DELETED, now)
            } else if (key.startsWith(FILE) && key.removePrefix(FILE) !in fileIds) {
                files += Stamped(SongFile(key.removePrefix(FILE), "", NotesSource.USER_IMPORT, fileHash = "", addedAtMs = 0), now, deleted = true)
                ledger[key] = LedgerEntry(DELETED, now)
            }
        }
        // Match edits made on the phone (hide, confirm while offline). Pulled matches are recorded in the ledger on apply.
        for (p in repo.observePicked().first()) {
            val key = "$MATCH${p.spotifyTrackId}"
            val h = hash(SpotifyMatch.serializer(), p.match)
            val known = book[key]
            if (known != null && known.hash != h) { matches += Stamped(p.match, now); ledger[key] = LedgerEntry(h, now) }
        }
        return PendingPush(FindNotesSyncPush(songs, files, matches), ledger)
    }

    /** Applies a pull. Returns the number of records applied. */
    suspend fun apply(pull: FindNotesSyncPull, book: MutableMap<String, LedgerEntry>): Int {
        var applied = 0
        fun newer(key: String, stamp: Long) = (book[key]?.updatedAtMs ?: Long.MIN_VALUE) < stamp

        for (s in pull.songs) {
            val key = "$SONG${s.value.id}"
            if (!newer(key, s.updatedAtMs)) continue
            if (s.deleted) {
                repo.deleteSong(s.value.id)
                book[key] = LedgerEntry(DELETED, s.updatedAtMs)
            } else {
                repo.upsertSong(s.value)
                book[key] = LedgerEntry(hash(LibrarySong.serializer(), s.value), s.updatedAtMs)
            }
            applied++
        }
        for (f in pull.files) {
            val key = "$FILE${f.value.id}"
            if (!newer(key, f.updatedAtMs)) continue
            if (f.deleted) {
                repo.deleteFile(f.value.id)
                book[key] = LedgerEntry(DELETED, f.updatedAtMs)
            } else {
                val incoming = f.value.portable()
                val local = repo.file(incoming.id)
                val sameNotes = local != null && SongFileConverter.conversionKey(local) == SongFileConverter.conversionKey(incoming)
                repo.upsertFile(
                    incoming.copy(
                        localPath = local?.localPath?.takeIf { local.fileHash == incoming.fileHash },
                        // Keep the converted piece unless the edits that shape the notes changed (then [transfer] re-converts).
                        pieceId = local?.pieceId?.takeIf { sameNotes },
                    ),
                )
                book[key] = LedgerEntry(hash(SongFile.serializer(), incoming), f.updatedAtMs)
            }
            applied++
        }
        val gone = pull.picked.filter { it.deleted }.mapTo(HashSet()) { it.value.spotifyTrackId }
        if (gone.isNotEmpty()) repo.removePicked(gone)
        val picked = pull.picked.filter { !it.deleted }.map { it.value }
        if (picked.isNotEmpty()) {
            repo.upsertPicked(picked)
            picked.forEach { p ->
                book["$MATCH${p.spotifyTrackId}"] = LedgerEntry(hash(SpotifyMatch.serializer(), p.match), pull.picked.first { it.value.spotifyTrackId == p.spotifyTrackId }.updatedAtMs)
            }
        }
        applied += gone.size + picked.size
        pull.findAll?.let { status -> runCatching { listener?.onStatus(status) } }
        return applied
    }

    /**
     * Downloads missing bytes, converts files without a piece, and uploads the user's own files. Never throws for a
     * single file; returns what happened for logging.
     */
    suspend fun transfer(book: MutableMap<String, LedgerEntry>): TransferResult {
        var downloaded = 0; var converted = 0; var uploaded = 0; var failed = 0
        for (file0 in repo.allFiles()) {
            var file = file0
            try {
                var bytes = store.read(file)
                if (bytes == null) {
                    val remote = client.libraryFile(file.fileHash)
                    val (_, path) = store.write(remote, expectedHash = file.fileHash)
                    file = file.copy(localPath = path)
                    repo.upsertFile(file)
                    bytes = remote
                    downloaded++
                } else if (file.localPath == null || !java.io.File(file.localPath!!).isFile) {
                    file = file.copy(localPath = store.fileFor(file.fileHash).takeIf { it.isFile }?.absolutePath ?: file.localPath)
                    repo.upsertFile(file)
                }
                if (file.pieceId == null && converter != null) {
                    val song = repo.song(file.librarySongId)
                    if (song != null) {
                        repo.upsertFile(converter.convert(song, file, bytes))
                        converted++
                    }
                }
                if (file.source in USER_SOURCES && book["$BYTES${file.fileHash}"] == null) {
                    client.uploadLibraryFile(file.fileHash, bytes)
                    book["$BYTES${file.fileHash}"] = LedgerEntry("uploaded", System.currentTimeMillis())
                    uploaded++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed++
                Log.w(TAG, "Find Notes file ${file.id} (${file.fileHash.take(12)}): ${e.message}")
                if (e is BackendException && e.isUnauthorized) throw e
            }
        }
        return TransferResult(downloaded, converted, uploaded, failed)
    }

    data class TransferResult(val downloaded: Int, val converted: Int, val uploaded: Int, val failed: Int)

    companion object {
        const val TAG = "KeysAgainFindNotes"
        const val SONG = "fn-song:"
        const val FILE = "fn-file:"
        const val MATCH = "fn-match:"
        const val BYTES = "fn-bytes:"
        const val DELETED = "deleted"
        val USER_SOURCES = setOf(NotesSource.USER_IMPORT, NotesSource.AUDIO_TRANSCRIPTION)
    }
}
