package app.keysagain.model.remote

import app.keysagain.model.Difficulty
import app.keysagain.model.LibrarySong
import app.keysagain.model.MatchStatus
import app.keysagain.model.NotesSearchResult
import app.keysagain.model.NotesSource
import app.keysagain.model.PickedSong
import app.keysagain.model.SongFile
import app.keysagain.model.SpotifyMatch
import app.keysagain.model.TopRange
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * FROZEN CONTRACT — Find Notes wire API between :core:remote and :backend. All under /api/notes and
 * /api/spotify, device-token auth like the rest of /api. Document in docs/BACKEND_API.md.
 *
 *   GET  /api/notes/search?q=&artist=&durationMs=&sources=BITMIDI,MUTOPIA&low=36&high=96&pianoOnly=false&difficulty=EASY
 *        -> 200 application/x-ndjson, one [NotesSearchEvent] JSON object per line, flushed as each source answers.
 *   GET  /api/notes/file/{resultId}         -> the MIDI bytes (audio/midi), fetched once from the source and cached.
 *   GET  /api/notes/sources                 -> List<NotesSourceStatus>
 *   PUT  /api/notes/sources                 <- List<NotesSourceToggle>  -> List<NotesSourceStatus>
 *   PUT  /api/notes/library/file/{fileHash} <- MIDI bytes (backup of a user's file) ; GET same path -> bytes
 *   POST /api/notes/find-all                <- FindAllRequest -> FindAllStatus   (background, a few at a time)
 *   GET  /api/notes/find-all                -> FindAllStatus
 *   POST /api/notes/matches/{spotifyTrackId} <- MatchAction -> SpotifyMatch
 *
 *   GET  /api/spotify/playlists             -> List<SpotifyPlaylist>  (the user's playlists, with followed flag)
 *   PUT  /api/spotify/follows               <- FollowRequest -> List<SpotifyPlaylist>
 *   GET  /api/spotify/search?q=             -> List<SpotifyTrack>     (to pick single songs)
 *   POST /api/spotify/picks                 <- PickRequest -> List<PickedSong>
 *   DELETE /api/spotify/picks/{trackId}     -> 204 (un-pick; songs from followed playlists come back on refresh unless hidden)
 *   GET  /api/spotify/picked?range=MEDIUM   -> List<PickedSong> sorted by PickedSong.ORDER
 *
 * Library sync rides on /api/sync: [FindNotesSyncPush] / [FindNotesSyncPull] are sent as the optional
 * `findNotes` member of SyncPushRequest / SyncPullResponse (see BackendApi.kt). The backend writes
 * LibrarySong + SongFile records itself when find-all auto-saves a match (score >= threshold); the phone pulls
 * them and downloads the bytes via GET /api/notes/library/file/{fileHash}.
 */

@Serializable
sealed interface NotesSearchEvent {
    @Serializable @SerialName("result")
    data class Result(val result: NotesSearchResult) : NotesSearchEvent

    /** A source finished; [error] set when it failed (layout change, timeout, robots disallow, disabled). */
    @Serializable @SerialName("source_done")
    data class SourceDone(val source: NotesSource, val count: Int, val error: String? = null) : NotesSearchEvent

    /** A result already sent was merged into another (identical file found on a second source). */
    @Serializable @SerialName("merged")
    data class Merged(val removedId: String, val intoId: String, val source: NotesSource) : NotesSearchEvent

    @Serializable @SerialName("done")
    data class Done(val total: Int, val fromCache: Boolean, val museScoreSearchUrl: String) : NotesSearchEvent
}

@Serializable
data class NotesSourceStatus(
    val source: NotesSource,
    val enabled: Boolean,
    /** robots.txt allows the paths this connector uses (checked daily). */
    val robotsAllowed: Boolean,
    val lastOkMs: Long? = null,
    val lastError: String? = null,
    /** Source-quality weight 0..10 used in the match score. */
    val weight: Int,
)

@Serializable
data class NotesSourceToggle(val source: NotesSource, val enabled: Boolean, val weight: Int? = null)

@Serializable
data class FindAllRequest(
    /** Empty = every picked song that isn't hidden, found-and-saved, or searched in the last 7 days. */
    val spotifyTrackIds: List<String> = emptyList(),
    val autoSaveThreshold: Int = 85,
    val lowestNote: Int = 36,
    val highestNote: Int = 96,
    val force: Boolean = false,
)

@Serializable
data class FindAllStatus(
    val running: Boolean,
    val total: Int = 0,
    val done: Int = 0,
    val saved: Int = 0,
    val review: Int = 0,
    val notFound: Int = 0,
    val startedAtMs: Long? = null,
    val finishedAtMs: Long? = null,
    val currentTitle: String? = null,
)

@Serializable
data class MatchAction(
    val action: Action,
    /** For CONFIRM: which result (best or an alternative) to save. */
    val resultId: String? = null,
) {
    @Serializable enum class Action { CONFIRM, REJECT, HIDE, UNHIDE, SEARCH_AGAIN }
}

@Serializable
data class SpotifyPlaylist(
    val id: String,
    val name: String,
    val owner: String? = null,
    val trackCount: Int,
    val imageUrl: String? = null,
    val followed: Boolean,
)

@Serializable
data class FollowRequest(val playlistIds: List<String>)

@Serializable
data class SpotifyTrack(
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val albumArtUrl: String? = null,
)

@Serializable
data class PickRequest(val trackIds: List<String>)

@Serializable
data class FindNotesSyncPush(
    val songs: List<Stamped<LibrarySong>> = emptyList(),
    val files: List<Stamped<SongFile>> = emptyList(),
    /** Phone-side status edits (hide, confirm) — backend is otherwise the owner of matches. */
    val matches: List<Stamped<SpotifyMatch>> = emptyList(),
)

@Serializable
data class FindNotesSyncPull(
    val songs: List<Stamped<LibrarySong>> = emptyList(),
    val files: List<Stamped<SongFile>> = emptyList(),
    val picked: List<Stamped<PickedSong>> = emptyList(),
    val findAll: FindAllStatus? = null,
)
