package app.keysagain.importer.findnotes

import app.keysagain.model.Difficulty
import app.keysagain.model.MatchBreakdown
import app.keysagain.model.NotesSearchResult
import app.keysagain.model.NotesSource
import app.keysagain.model.PickedSong
import app.keysagain.model.SpotifyMatch
import app.keysagain.model.TopRange
import app.keysagain.model.TrackInfo
import app.keysagain.model.midi.SmfEvent
import app.keysagain.model.midi.SmfFile
import app.keysagain.model.midi.SmfMeta
import app.keysagain.model.remote.FindAllRequest
import app.keysagain.model.remote.FindAllStatus
import app.keysagain.model.remote.MatchAction
import app.keysagain.model.remote.NotesSearchEvent
import app.keysagain.model.remote.NotesSourceStatus
import app.keysagain.model.remote.NotesSourceToggle
import app.keysagain.model.remote.SpotifyPlaylist
import app.keysagain.model.remote.SpotifyTrack
import app.keysagain.remote.api.BackendException
import app.keysagain.remote.notes.NotesClient
import app.keysagain.remote.notes.NotesQuery
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

object Fixtures {
    /**
     * 4-track file at 120 BPM (480 tpq): 0 = conductor (tempo), 1 = piano melody C4.., 2 = bass (program 33), 3 = drums.
     * [beats] quarter notes per track.
     */
    fun midi(beats: Int = 80): SmfFile {
        val us = 500_000
        val tempo = SmfMeta(0, 0, 0x51, byteArrayOf((us shr 16).toByte(), (us shr 8).toByte(), us.toByte()))
        val ev = ArrayList<SmfEvent>()
        ev += SmfEvent(0, 1, 0xC0, 0, 0)
        ev += SmfEvent(0, 2, 0xC1, 33, 0)
        for (i in 0 until beats) {
            val t = i * 480L
            ev += SmfEvent(t, 1, 0x90, 60 + i % 12, 90); ev += SmfEvent(t + 400, 1, 0x80, 60 + i % 12, 0)
            ev += SmfEvent(t, 2, 0x91, 36 + i % 5, 80); ev += SmfEvent(t + 400, 2, 0x81, 36 + i % 5, 0)
            ev += SmfEvent(t, 3, 0x99, 36, 100); ev += SmfEvent(t + 100, 3, 0x89, 36, 0)
        }
        return SmfFile(1, 480, ev, listOf(tempo), mapOf(1 to "Piano", 2 to "Bass", 3 to "Drums"))
    }

    fun result(id: String, score: Int, source: NotesSource = NotesSource.BITMIDI, difficulty: Difficulty = Difficulty.MEDIUM, tracks: List<TrackInfo> = emptyList()) =
        NotesSearchResult(
            id = id, query = "q", source = source, title = "Song $id", artist = "Artist", fileUrl = "https://x/$id.mid", durationSec = 120,
            trackCount = tracks.size.coerceAtLeast(1), tracks = tracks, matchScore = score, breakdown = MatchBreakdown(30, 20, 10, 10, 5),
            difficulty = difficulty, fileHash = "h$id",
        )

    fun picked(id: String, rank: Int?, status: app.keysagain.model.MatchStatus = app.keysagain.model.MatchStatus.NOT_SEARCHED, best: NotesSearchResult? = null, added: Long = 1) =
        PickedSong(id, "Title $id", "Artist", topRank = rank, addedAtMs = added, match = SpotifyMatch(id, status, bestResult = best))
}

class FakeNotesClient : NotesClient {
    var events: (NotesQuery) -> Flow<NotesSearchEvent> = { emptyFlow() }
    val queries = mutableListOf<NotesQuery>()
    val files = HashMap<String, ByteArray>()
    val actions = mutableListOf<Pair<String, MatchAction>>()
    var picked: List<PickedSong> = emptyList()
    var failAll: BackendException? = null
    override fun search(query: NotesQuery): Flow<NotesSearchEvent> { queries += query; failAll?.let { throw it }; return events(query) }
    override suspend fun resultFile(resultId: String) = files[resultId] ?: throw BackendException(404, "not_found", "gone")
    override suspend fun libraryFile(fileHash: String) = files[fileHash] ?: throw BackendException(404, "not_found", "gone")
    override suspend fun uploadLibraryFile(fileHash: String, bytes: ByteArray) { files[fileHash] = bytes }
    override suspend fun sources() = emptyList<NotesSourceStatus>()
    override suspend fun setSources(toggles: List<NotesSourceToggle>) = emptyList<NotesSourceStatus>()
    override suspend fun startFindAll(request: FindAllRequest) = FindAllStatus(running = true, total = 3)
    override suspend fun findAllStatus() = FindAllStatus(running = false)
    override suspend fun matchAction(spotifyTrackId: String, action: MatchAction): SpotifyMatch {
        failAll?.let { throw it }
        actions += spotifyTrackId to action
        return SpotifyMatch(spotifyTrackId, app.keysagain.model.MatchStatus.HIDDEN)
    }
    override suspend fun playlists() = emptyList<SpotifyPlaylist>()
    override suspend fun follow(playlistIds: List<String>) = emptyList<SpotifyPlaylist>()
    override suspend fun searchSpotify(q: String) = emptyList<SpotifyTrack>()
    override suspend fun pick(trackIds: List<String>) = emptyList<PickedSong>()
    override suspend fun unpick(trackId: String) = Unit
    override suspend fun picked(range: TopRange) = picked
}
