package app.keysagain.backend.notes

import app.keysagain.backend.ApiException
import app.keysagain.backend.sync.Origins
import app.keysagain.backend.sync.RecordStore
import app.keysagain.backend.sync.RecordType
import app.keysagain.model.LibrarySong
import app.keysagain.model.NotesSearchResult
import app.keysagain.model.PickedSong
import app.keysagain.model.Song
import app.keysagain.model.SongFile
import app.keysagain.model.SpotifyMatch
import app.keysagain.model.WishlistStatus
import app.keysagain.model.remote.ApiErrorCodes
import app.keysagain.model.remote.Stamped
import app.keysagain.songmatch.MidiAnalyzer
import io.ktor.http.HttpStatusCode
import java.util.UUID

/** Picked Spotify songs, kept as `picked` records (id = Spotify track id) so they sync to the phone. */
class PickedStore(private val records: RecordStore, private val clock: () -> Long) {
    fun all(includeDeleted: Boolean = false): List<PickedSong> =
        records.all(RecordType.PICKED, PickedSong.serializer(), includeDeleted).map { it.stamped.value }

    fun get(id: String): PickedSong? = records.get(RecordType.PICKED, id, PickedSong.serializer())?.takeIf { !it.stamped.deleted }?.stamped?.value

    /** Including tombstones (un-picked songs keep their match, e.g. HIDDEN). */
    fun getAny(id: String): Stamped<PickedSong>? = records.get(RecordType.PICKED, id, PickedSong.serializer())?.stamped

    fun put(song: PickedSong, origin: String = Origins.SPOTIFY): Stamped<PickedSong> =
        records.upsert(RecordType.PICKED, song.spotifyTrackId, song, PickedSong.serializer(), origin, clock())

    fun delete(id: String, origin: String = Origins.SPOTIFY) {
        val cur = getAny(id) ?: return
        if (!cur.deleted) records.upsert(RecordType.PICKED, id, cur.value, PickedSong.serializer(), origin, clock(), deleted = true)
    }

    /** Applies [f] to a picked song's match; returns the new match, or null when the song isn't picked. */
    fun updateMatch(id: String, origin: String = Origins.BACKEND, f: (SpotifyMatch) -> SpotifyMatch): SpotifyMatch? {
        val cur = get(id) ?: return null
        val m = f(cur.match)
        if (m != cur.match) put(cur.copy(match = m), origin)
        return m
    }

    /** Also keeps the old wishlist working: every picked song is a `Song` record (inserted only if absent). */
    fun ensureSong(p: PickedSong) {
        records.putIfAbsent(
            RecordType.SONG, p.spotifyTrackId,
            Stamped(Song(p.spotifyTrackId, p.title, p.artist, WishlistStatus.WANT, albumArtUrl = p.albumArtUrl), clock()),
            Song.serializer(), Origins.SPOTIFY,
        )
    }
}

/** Saves search results into the synced Find Notes library (LibrarySong + SongFile records) and backs up the file. */
class NotesLibrary(private val records: RecordStore, private val store: NotesStore, private val clock: () -> Long) {

    data class Saved(val song: LibrarySong, val file: SongFile, val created: Boolean)

    fun songs(): List<LibrarySong> = records.all(RecordType.LIBRARY_SONG, LibrarySong.serializer()).map { it.stamped.value }

    fun files(): List<SongFile> = records.all(RecordType.SONG_FILE, SongFile.serializer()).map { it.stamped.value }

    /**
     * Saves [result] (its bytes must be cached) as a version of the library song for [spotifyTrackId], or a new song.
     * Saving the same file twice returns the existing version.
     */
    fun save(result: NotesSearchResult, title: String = result.title, artist: String? = result.artist, spotifyTrackId: String? = null, origin: String = Origins.BACKEND): Saved {
        val bytes = store.blob(result.fileHash)
            ?: throw ApiException(HttpStatusCode.Conflict, ApiErrorCodes.NOT_FOUND, "The file for this result is no longer cached; search again")
        val analysis = MidiAnalyzer.analyze(bytes)
        store.pin(result.fileHash)
        val now = clock()
        val songs = songs()
        val existing = spotifyTrackId?.let { id -> songs.firstOrNull { it.spotifyTrackId == id } }
            ?: songs.firstOrNull { s -> files().any { it.librarySongId == s.id && it.fileHash == result.fileHash } }
        existing?.let { s ->
            files().firstOrNull { it.librarySongId == s.id && it.fileHash == result.fileHash }?.let { return Saved(s, it, false) }
        }
        val songId = existing?.id ?: UUID.randomUUID().toString()
        val file = SongFile(
            id = UUID.randomUUID().toString(),
            librarySongId = songId,
            source = result.source,
            originalUrl = result.fileUrl,
            pageUrl = result.pageUrl,
            fileHash = result.fileHash,
            pianoTracks = MidiAnalyzer.choosePianoTracks(analysis),
            displayName = "${result.title} (${result.source.label})",
            matchScore = result.matchScore,
            difficulty = result.difficulty,
            durationSec = result.durationSec,
            addedAtMs = now,
        )
        val song = existing?.let { if (it.preferredFileId == null) it.copy(preferredFileId = file.id, updatedAtMs = now) else it }
            ?: LibrarySong(
                id = songId, title = title, artist = artist, preferredFileId = file.id, difficulty = result.difficulty,
                spotifyTrackId = spotifyTrackId, addedAtMs = now,
            )
        records.upsert(RecordType.SONG_FILE, file.id, file, SongFile.serializer(), origin, now)
        if (song != existing) records.upsert(RecordType.LIBRARY_SONG, song.id, song, LibrarySong.serializer(), origin, now)
        // The wishlist song (if any) now has notes.
        spotifyTrackId?.let { id ->
            records.get(RecordType.SONG, id, Song.serializer())?.takeIf { !it.stamped.deleted && it.stamped.value.wishlistStatus == WishlistStatus.WANT }?.let {
                records.upsert(RecordType.SONG, id, it.stamped.value.copy(wishlistStatus = WishlistStatus.HAVE_NOTES), Song.serializer(), origin, now)
            }
        }
        return Saved(song, file, true)
    }
}
