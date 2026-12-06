package app.keysagain.backend.mcp

import app.keysagain.backend.ApiException
import app.keysagain.backend.notes.NotesSearchRequest
import app.keysagain.backend.notes.NotesService
import app.keysagain.backend.spotify.SpotifyService
import app.keysagain.backend.sync.Origins
import app.keysagain.model.MatchStatus
import app.keysagain.model.NotesSearchResult
import app.keysagain.model.PickedSong
import app.keysagain.model.remote.FindAllStatus
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Find Notes behind the MCP tools: search and save MIDI files, the library, Spotify picks and find-all. */
class NotesTools(private val notes: NotesService, private val spotify: SpotifyService) {

    suspend fun searchNotes(query: String, artist: String?): JsonObject {
        val q = query.trim().take(200).ifEmpty { bad("query is required") }
        val outcome = notes.engine.searchAll(NotesSearchRequest(q = q, artist = artist?.trim()?.takeIf { it.isNotEmpty() }))
        return buildJsonObject {
            put("query", q)
            artist?.let { put("artist", it) }
            put("count", outcome.results.size)
            putJsonArray("results") { outcome.results.take(10).forEach { add(brief(it)) } }
            if (outcome.sourceErrors.isNotEmpty()) putJsonObject("sourceErrors") { outcome.sourceErrors.forEach { (s, e) -> put(s.label, e) } }
            put("museScoreSearchUrl", app.keysagain.backend.notes.MuseScore.searchUrl(listOfNotNull(q, artist).joinToString(" ")))
            put("hint", "Use save_notes with a result_id to add one to the library.")
        }
    }

    fun saveNotes(resultId: String, clientName: String): JsonObject {
        val (result, _) = notes.store.result(resultId.trim()) ?: notFound("No result '$resultId' (results expire after 30 days); run search_notes again")
        val saved = notes.library.save(result, origin = Origins.mcp(clientName))
        return buildJsonObject {
            put("saved", saved.created)
            put("librarySongId", saved.song.id)
            put("fileId", saved.file.id)
            put("title", saved.song.title)
            saved.song.artist?.let { put("artist", it) }
            put("source", result.source.label)
            put("difficulty", result.difficulty.name)
            put("note", "The phone downloads it on its next sync.")
        }
    }

    fun listLibrary(): JsonObject {
        val files = notes.library.files().groupBy { it.librarySongId }
        val songs = notes.library.songs().sortedByDescending { it.addedAtMs }
        return buildJsonObject {
            put("count", songs.size)
            putJsonArray("songs") {
                songs.forEach { s ->
                    addJsonObject {
                        put("id", s.id); put("title", s.title); s.artist?.let { put("artist", it) }
                        s.difficulty?.let { put("difficulty", it.name) }
                        put("favourite", s.favourite)
                        s.spotifyTrackId?.let { put("spotifyTrackId", it) }
                        putJsonArray("versions") {
                            files[s.id].orEmpty().forEach { f ->
                                addJsonObject {
                                    put("fileId", f.id); put("source", f.source.label); put("preferred", f.id == s.preferredFileId)
                                    f.matchScore?.let { put("matchScore", it) }
                                    f.difficulty?.let { put("difficulty", it.name) }
                                    put("arrangement", f.arrangementLevel.name)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun listSpotifyPicks(status: String?): JsonObject {
        val wanted = status?.trim()?.takeIf { it.isNotEmpty() }?.let { s ->
            runCatching { MatchStatus.valueOf(s.uppercase()) }.getOrNull() ?: bad("status must be one of ${MatchStatus.entries.joinToString()}")
        }
        val songs = notes.picked.all().sortedWith(PickedSong.ORDER).filter { wanted == null || it.match.status == wanted }
        return buildJsonObject {
            put("count", songs.size)
            putJsonArray("songs") {
                songs.forEach { p ->
                    addJsonObject {
                        put("spotifyTrackId", p.spotifyTrackId); put("title", p.title); put("artist", p.artist)
                        put("status", p.match.status.name)
                        p.topRank?.let { put("topRank", it) }
                        p.match.bestResult?.let { put("bestMatch", brief(it)) }
                        p.match.librarySongId?.let { put("librarySongId", it) }
                    }
                }
            }
        }
    }

    suspend fun findNotesForPlaylist(name: String): JsonObject {
        val wanted = name.trim().ifEmpty { bad("playlist_name is required") }
        val playlists = spotify.playlists()
        val pl = playlists.firstOrNull { it.name.equals(wanted, ignoreCase = true) }
            ?: playlists.filter { it.name.contains(wanted, ignoreCase = true) }.let { if (it.size == 1) it.single() else null }
            ?: notFound("No single playlist matches '$wanted'. Playlists: ${playlists.joinToString { it.name }.take(1500)}")
        val wasFollowed = pl.followed
        if (!wasFollowed) spotify.follow(pl.id)
        val ids = withContext(Dispatchers.IO) { notes.picked.all().filter { pl.id in it.fromPlaylists }.map { it.spotifyTrackId } }
        val status = withContext(Dispatchers.IO) { notes.findAll.start(notes.findAll.lastRequest().copy(spotifyTrackIds = ids)) }
        return buildJsonObject {
            put("playlist", pl.name)
            put("followedNow", !wasFollowed)
            put("songs", ids.size)
            put("findAll", status(status))
            put("note", "Searching in the background, a few songs at a time. Check progress with find_all_status.")
        }
    }

    fun findAllStatus(): JsonObject = buildJsonObject { put("findAll", status(notes.findAll.status())) }

    private fun status(s: FindAllStatus) = buildJsonObject {
        put("running", s.running); put("total", s.total); put("done", s.done)
        put("saved", s.saved); put("review", s.review); put("notFound", s.notFound)
        s.currentTitle?.let { put("current", it) }
    }

    private fun brief(r: NotesSearchResult) = buildJsonObject {
        put("result_id", r.id); put("title", r.title); r.artist?.let { put("artist", it) }
        put("source", r.source.label); put("matchScore", r.matchScore); put("difficulty", r.difficulty.name)
        put("durationSec", r.durationSec); put("tracks", r.trackCount)
        put("pianoPart", r.tracks.any { it.isPianoLike && !it.isDrums })
        if (r.alsoOn.isNotEmpty()) putJsonArray("alsoOn") { r.alsoOn.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.label)) } }
        r.licence?.let { put("licence", it) }
    }

    private fun bad(msg: String): Nothing = throw ApiException(HttpStatusCode.BadRequest, "bad_request", msg)
    private fun notFound(msg: String): Nothing = throw ApiException(HttpStatusCode.NotFound, "not_found", msg)
}
