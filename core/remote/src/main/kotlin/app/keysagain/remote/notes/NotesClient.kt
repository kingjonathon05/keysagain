package app.keysagain.remote.notes

import app.keysagain.model.Difficulty
import app.keysagain.model.NotesSource
import app.keysagain.model.PickedSong
import app.keysagain.model.SpotifyMatch
import app.keysagain.model.TopRange
import app.keysagain.model.remote.ApiError
import app.keysagain.model.remote.FindAllRequest
import app.keysagain.model.remote.FindAllStatus
import app.keysagain.model.remote.FollowRequest
import app.keysagain.model.remote.MatchAction
import app.keysagain.model.remote.NotesSearchEvent
import app.keysagain.model.remote.NotesSourceStatus
import app.keysagain.model.remote.NotesSourceToggle
import app.keysagain.model.remote.PickRequest
import app.keysagain.model.remote.SpotifyPlaylist
import app.keysagain.model.remote.SpotifyTrack
import app.keysagain.remote.api.BackendException
import app.keysagain.remote.api.Endpoint
import app.keysagain.remote.api.await
import app.keysagain.remote.settings.RemoteSettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException

/** What to search for (GET /api/notes/search). */
data class NotesQuery(
    val q: String,
    val artist: String? = null,
    val durationMs: Long? = null,
    /** Empty = the backend's enabled sources. */
    val sources: Set<NotesSource> = emptySet(),
    val lowestNote: Int = 36,
    val highestNote: Int = 96,
    val pianoOnly: Boolean = false,
    val difficulty: Difficulty? = null,
)

/**
 * Phone side of the Find Notes wire API (core/model/.../remote/FindNotesApi.kt). Every call uses the paired backend
 * from [RemoteSettingsStore]; when the phone isn't paired calls throw [BackendException] with code [NOT_PAIRED].
 */
interface NotesClient {
    /** Streams search events as each source answers. Cancelling the collector closes the HTTP call. */
    fun search(query: NotesQuery): Flow<NotesSearchEvent>
    suspend fun resultFile(resultId: String): ByteArray
    suspend fun libraryFile(fileHash: String): ByteArray
    suspend fun uploadLibraryFile(fileHash: String, bytes: ByteArray)
    suspend fun sources(): List<NotesSourceStatus>
    suspend fun setSources(toggles: List<NotesSourceToggle>): List<NotesSourceStatus>
    suspend fun startFindAll(request: FindAllRequest): FindAllStatus
    suspend fun findAllStatus(): FindAllStatus
    suspend fun matchAction(spotifyTrackId: String, action: MatchAction): SpotifyMatch
    suspend fun playlists(): List<SpotifyPlaylist>
    suspend fun follow(playlistIds: List<String>): List<SpotifyPlaylist>
    suspend fun searchSpotify(q: String): List<SpotifyTrack>
    suspend fun pick(trackIds: List<String>): List<PickedSong>
    suspend fun unpick(trackId: String)
    suspend fun picked(range: TopRange): List<PickedSong>

    companion object {
        const val NOT_PAIRED = "not_paired"
    }
}

class OkHttpNotesClient(
    private val http: OkHttpClient,
    private val json: Json,
    private val settings: RemoteSettingsStore,
) : NotesClient {
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val midiType = "audio/midi".toMediaType()

    private suspend fun endpoint(): Endpoint {
        val s = settings.current()
        if (!s.isPaired) throw BackendException(0, NotesClient.NOT_PAIRED, "Find Notes searches on your Keys Again server. Pair it in Connections first.")
        return Endpoint(s.backendUrl!!, s.deviceToken)
    }

    override fun search(query: NotesQuery): Flow<NotesSearchEvent> = callbackFlow {
        val ep = endpoint()
        val url = (ep.baseUrl.trimEnd('/') + "/api/notes/search").toHttpUrlOrNull()?.newBuilder()?.apply {
            addQueryParameter("q", query.q)
            query.artist?.takeIf { it.isNotBlank() }?.let { addQueryParameter("artist", it) }
            query.durationMs?.let { addQueryParameter("durationMs", it.toString()) }
            if (query.sources.isNotEmpty()) addQueryParameter("sources", query.sources.joinToString(",") { it.name })
            addQueryParameter("low", query.lowestNote.toString())
            addQueryParameter("high", query.highestNote.toString())
            addQueryParameter("pianoOnly", query.pianoOnly.toString())
            query.difficulty?.let { addQueryParameter("difficulty", it.name) }
        }?.build() ?: throw BackendException(0, "bad_url", "That server address doesn't look right: ${ep.baseUrl}")
        val call = http.newCall(
            Request.Builder().url(url).get().header("Accept", "application/x-ndjson").auth(ep).build(),
        )
        launch(Dispatchers.IO) {
            try {
                call.execute().use { res ->
                    if (!res.isSuccessful) throw res.toError()
                    val source = res.body.source()
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        parseEventLine(json, line)?.let { send(it) }
                    }
                }
                close()
            } catch (e: IOException) {
                if (call.isCanceled()) close() // the collector went away; nothing to report
                else close(e as? BackendException ?: BackendException(0, "network", "Can't reach your Keys Again server. Check the address and your connection.", e))
            } catch (e: Throwable) {
                close(e)
            }
        }
        awaitClose { call.cancel() }
    }

    override suspend fun resultFile(resultId: String) = bytes("GET", "/api/notes/file/${seg(resultId)}", null)
    override suspend fun libraryFile(fileHash: String) = bytes("GET", "/api/notes/library/file/${seg(fileHash)}", null)
    override suspend fun uploadLibraryFile(fileHash: String, bytes: ByteArray) {
        bytes("PUT", "/api/notes/library/file/${seg(fileHash)}", bytes.toRequestBody(midiType))
    }

    override suspend fun sources() = call("GET", "/api/notes/sources", null, ListSerializer(NotesSourceStatus.serializer()))
    override suspend fun setSources(toggles: List<NotesSourceToggle>) =
        call("PUT", "/api/notes/sources", body(ListSerializer(NotesSourceToggle.serializer()), toggles), ListSerializer(NotesSourceStatus.serializer()))

    override suspend fun startFindAll(request: FindAllRequest) =
        call("POST", "/api/notes/find-all", body(FindAllRequest.serializer(), request), FindAllStatus.serializer())
    override suspend fun findAllStatus() = call("GET", "/api/notes/find-all", null, FindAllStatus.serializer())
    override suspend fun matchAction(spotifyTrackId: String, action: MatchAction) =
        call("POST", "/api/notes/matches/${seg(spotifyTrackId)}", body(MatchAction.serializer(), action), SpotifyMatch.serializer())

    override suspend fun playlists() = call("GET", "/api/spotify/playlists", null, ListSerializer(SpotifyPlaylist.serializer()))
    override suspend fun follow(playlistIds: List<String>) =
        call("PUT", "/api/spotify/follows", body(FollowRequest.serializer(), FollowRequest(playlistIds)), ListSerializer(SpotifyPlaylist.serializer()))
    override suspend fun searchSpotify(q: String) =
        call("GET", "/api/spotify/search?q=${java.net.URLEncoder.encode(q, "UTF-8")}", null, ListSerializer(SpotifyTrack.serializer()))
    override suspend fun pick(trackIds: List<String>) =
        call("POST", "/api/spotify/picks", body(PickRequest.serializer(), PickRequest(trackIds)), ListSerializer(PickedSong.serializer()))
    override suspend fun unpick(trackId: String) { bytes("DELETE", "/api/spotify/picks/${seg(trackId)}", null) }
    override suspend fun picked(range: TopRange) = call("GET", "/api/spotify/picked?range=${range.name}", null, ListSerializer(PickedSong.serializer()))

    // ---- plumbing ----

    private fun seg(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun <T> body(ser: KSerializer<T>, v: T): RequestBody = json.encodeToString(ser, v).toRequestBody(jsonType)
    private fun Request.Builder.auth(ep: Endpoint) = apply { ep.token?.let { header("Authorization", "Bearer $it") } }

    private suspend fun execute(method: String, path: String, body: RequestBody?, accept: String): Response {
        val ep = endpoint()
        val request = try {
            Request.Builder().url(ep.baseUrl.trimEnd('/') + path).method(method, body).header("Accept", accept).auth(ep).build()
        } catch (e: IllegalArgumentException) {
            throw BackendException(0, "bad_url", "That server address doesn't look right: ${ep.baseUrl}", e)
        }
        return try {
            http.newCall(request).await()
        } catch (e: IOException) {
            throw BackendException(0, "network", "Can't reach your Keys Again server. Check the address and your connection.", e)
        }
    }

    private suspend fun <T> call(method: String, path: String, body: RequestBody?, ser: KSerializer<T>): T =
        execute(method, path, body, "application/json").use { res ->
            if (!res.isSuccessful) throw res.toError()
            val text = res.body.string()
            try { json.decodeFromString(ser, text) } catch (e: Exception) {
                throw BackendException(res.code, "bad_response", "Your Keys Again server sent an unexpected reply.", e)
            }
        }

    private suspend fun bytes(method: String, path: String, body: RequestBody?): ByteArray =
        execute(method, path, body, "*/*").use { res ->
            if (!res.isSuccessful) throw res.toError()
            try { res.body.bytes() } catch (e: IOException) { throw BackendException(0, "network", "Download interrupted", e) }
        }

    private fun Response.toError(): BackendException {
        val text = runCatching { body.string() }.getOrDefault("")
        val err = runCatching { json.decodeFromString(ApiError.serializer(), text) }.getOrNull()
        return BackendException(
            code, err?.code ?: if (code == 401) "unauthorized" else "http_$code",
            err?.message ?: if (code == 401) "This phone is no longer paired with your Keys Again server. Pair it again in Connections." else "Your Keys Again server had a problem (error $code). Try again later.",
        )
    }
}

/** One NDJSON line to an event; blank lines, unknown event types and malformed JSON are skipped (null). */
fun parseEventLine(json: Json, line: String): NotesSearchEvent? {
    val t = line.trim()
    if (t.isEmpty()) return null
    return try { json.decodeFromString(NotesSearchEvent.serializer(), t) } catch (e: SerializationException) { null } catch (e: IllegalArgumentException) { null }
}
