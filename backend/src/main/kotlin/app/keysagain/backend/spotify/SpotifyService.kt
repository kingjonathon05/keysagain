package app.keysagain.backend.spotify

import app.keysagain.backend.ApiException
import app.keysagain.backend.BackendConfig
import app.keysagain.backend.Db
import app.keysagain.backend.Secrets
import app.keysagain.backend.kvGet
import app.keysagain.backend.kvPut
import app.keysagain.backend.queryOne
import app.keysagain.backend.sync.Origins
import app.keysagain.backend.sync.RecordStore
import app.keysagain.backend.sync.RecordType
import app.keysagain.model.Song
import app.keysagain.model.WishlistStatus
import app.keysagain.model.remote.ApiErrorCodes
import app.keysagain.model.remote.SpotifyLoginUrl
import app.keysagain.model.remote.SpotifyStatus
import app.keysagain.model.remote.Stamped
import app.keysagain.backend.update
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.parameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.slf4j.LoggerFactory
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Spotify sign-in (authorization code + PKCE, run by the backend so the client secret and refresh token stay on the
 * Mac) and the liked-songs / playlists import into the wishlist. Imported songs are inserted only if absent, so
 * status changes made on the phone are never overwritten.
 */
class SpotifyService(
    private val config: BackendConfig,
    private val db: Db,
    private val store: RecordStore,
    private val http: HttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val log = LoggerFactory.getLogger("spotify")
    private val json = Json { ignoreUnknownKeys = true }
    private val importing = AtomicBoolean(false)

    private fun requireConfigured() {
        if (!config.spotifyConfigured) throw ApiException(HttpStatusCode.ServiceUnavailable, ApiErrorCodes.NOT_CONFIGURED, "SPOTIFY_CLIENT_ID is not set on the backend")
    }

    /** A one-time URL the phone opens in a browser tab to start sign-in. */
    fun loginUrl(): SpotifyLoginUrl {
        requireConfigured()
        val state = Secrets.token(24)
        val verifier = Secrets.token(48)
        val expires = clock() + STATE_TTL_MS
        db.tx {
            update("DELETE FROM login_states WHERE expires_ms < ?", clock())
            update("INSERT INTO login_states(state,kind,verifier,expires_ms) VALUES(?,?,?,?)", state, "spotify", verifier, expires)
        }
        return SpotifyLoginUrl("${config.publicBaseUrl}/api/spotify/login?state=$state", expires)
    }

    /** The Spotify authorize URL for a ticket from [loginUrl], or null if the ticket is unknown or expired. */
    fun authorizeRedirect(state: String): String? {
        requireConfigured()
        val verifier = db.tx {
            queryOne("SELECT verifier FROM login_states WHERE state=? AND kind='spotify' AND expires_ms>=?", state, clock()) { it.getString(1) }
        } ?: return null
        return URLBuilder("${config.spotifyAccountsBaseUrl}/authorize").apply {
            parameters.append("client_id", config.spotifyClientId!!)
            parameters.append("response_type", "code")
            parameters.append("redirect_uri", config.spotifyRedirectUri)
            parameters.append("code_challenge_method", "S256")
            parameters.append("code_challenge", Secrets.sha256B64Url(verifier))
            parameters.append("state", state)
            parameters.append("scope", SCOPES)
        }.buildString()
    }

    /** Completes sign-in from Spotify's redirect. Starts a library import in the background. */
    suspend fun handleCallback(code: String, state: String) {
        requireConfigured()
        val verifier = withContext(Dispatchers.IO) {
            db.tx {
                val v = queryOne("SELECT verifier FROM login_states WHERE state=? AND kind='spotify' AND expires_ms>=?", state, clock()) { it.getString(1) }
                update("DELETE FROM login_states WHERE state=?", state)
                v
            }
        } ?: throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.BAD_REQUEST, "This sign-in link has expired. Start again from the app.")
        val token = tokenRequest(
            "grant_type" to "authorization_code", "code" to code,
            "redirect_uri" to config.spotifyRedirectUri, "code_verifier" to verifier,
        )
        saveTokens(token)
        val me = apiGet("/me")
        withContext(Dispatchers.IO) {
            db.tx {
                kvPut(K_NAME, me["display_name"]?.jsonPrimitive?.contentOrNull ?: me["id"]?.jsonPrimitive?.contentOrNull)
                kvPut(K_ERROR, null)
            }
        }
        startImport()
    }

    fun status(): SpotifyStatus = db.tx {
        SpotifyStatus(
            configured = config.spotifyConfigured,
            connected = kvGet(K_REFRESH) != null,
            displayName = kvGet(K_NAME),
            lastImportMs = kvGet(K_LAST_IMPORT)?.toLongOrNull(),
            importedSongs = kvGet(K_IMPORTED)?.toIntOrNull() ?: 0,
            lastError = kvGet(K_ERROR),
            importing = importing.get(),
        )
    }

    fun disconnect() = db.tx { listOf(K_REFRESH, K_ACCESS, K_ACCESS_EXP, K_NAME, K_ERROR).forEach { kvPut(it, null) } }

    /** Starts an import unless one is running. Returns false if already importing or not connected. */
    fun startImport(): Boolean {
        if (!config.spotifyConfigured || db.tx { kvGet(K_REFRESH) } == null) return false
        if (!importing.compareAndSet(false, true)) return false
        scope.launch {
            try {
                importNow()
            } finally {
                importing.set(false)
            }
        }
        return true
    }

    /** Re-imports when the last import is older than [maxAgeMs]. Called on phone pulls. */
    fun importIfStale(maxAgeMs: Long = 6 * 3_600_000L) {
        val last = db.tx { kvGet(K_LAST_IMPORT)?.toLongOrNull() } ?: 0
        if (clock() - last > maxAgeMs) startImport()
    }

    /** Fetches liked songs and the user's playlists and inserts new songs. Returns how many were new. */
    suspend fun importNow(): Int = try {
        val seen = LinkedHashMap<String, Song>()
        collectTracks("/me/tracks?limit=50", MAX_LIKED, seen)
        var playlistsUrl: String? = "/me/playlists?limit=50"
        var playlists = 0
        while (playlistsUrl != null && playlists < MAX_PLAYLISTS) {
            val page = apiGet(playlistsUrl)
            page["items"]?.jsonArray.orEmpty().mapNotNull { it as? JsonObject }.forEach { pl ->
                if (playlists++ >= MAX_PLAYLISTS) return@forEach
                val id = pl["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                runCatching { collectTracks("/playlists/$id/items?limit=100", MAX_PER_PLAYLIST, seen) }
                    .recoverCatching { collectTracks("/playlists/$id/tracks?limit=100", MAX_PER_PLAYLIST, seen) }
                    .onFailure { log.warn("Skipping playlist {}: {}", id, it.message) }
            }
            playlistsUrl = page["next"]?.jsonPrimitive?.contentOrNull
        }
        val now = clock()
        val added = withContext(Dispatchers.IO) {
            seen.values.count { store.putIfAbsent(RecordType.SONG, it.spotifyTrackId, Stamped(it, now), Song.serializer(), Origins.SPOTIFY) }
        }
        withContext(Dispatchers.IO) {
            db.tx {
                kvPut(K_LAST_IMPORT, now.toString())
                kvPut(K_IMPORTED, seen.size.toString())
                kvPut(K_ERROR, null)
            }
        }
        log.info("Spotify import: {} songs found, {} new", seen.size, added)
        added
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        log.warn("Spotify import failed: {}", e.message)
        withContext(Dispatchers.IO) { db.tx { kvPut(K_ERROR, e.message ?: e.toString()); kvPut(K_LAST_IMPORT, clock().toString()) } }
        throw e
    }

    private suspend fun collectTracks(firstUrl: String, max: Int, into: MutableMap<String, Song>) {
        var url: String? = firstUrl
        var n = 0
        while (url != null && n < max) {
            val page = apiGet(url)
            for (el in page["items"]?.jsonArray.orEmpty()) {
                val item = el as? JsonObject ?: continue
                val track = (item["track"] as? JsonObject) ?: (item["item"] as? JsonObject) ?: continue
                if (track["type"]?.jsonPrimitive?.contentOrNull.let { it != null && it != "track" }) continue
                if (track["is_local"]?.jsonPrimitive?.booleanOrNull == true) continue
                val id = track["id"]?.jsonPrimitive?.contentOrNull ?: continue
                val title = track["name"]?.jsonPrimitive?.contentOrNull ?: continue
                val artist = track["artists"]?.jsonArray.orEmpty().mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull }.joinToString(", ")
                val art = (track["album"] as? JsonObject)?.get("images")?.jsonArray.orEmpty().mapNotNull { it as? JsonObject }
                    .sortedBy { it["width"]?.jsonPrimitive?.intOrNull ?: Int.MAX_VALUE }
                    .firstOrNull { (it["width"]?.jsonPrimitive?.intOrNull ?: 0) >= 64 }?.get("url")?.jsonPrimitive?.contentOrNull
                into.putIfAbsent(id, Song(id, title, artist.ifEmpty { "Unknown artist" }, WishlistStatus.WANT, albumArtUrl = art))
                n++
            }
            url = page["next"]?.jsonPrimitive?.contentOrNull
        }
    }

    private suspend fun apiGet(pathOrUrl: String): JsonObject {
        val url = if (pathOrUrl.startsWith("http")) pathOrUrl else config.spotifyApiBaseUrl + pathOrUrl
        repeat(4) { attempt ->
            val res = http.get(url) { header(HttpHeaders.Authorization, "Bearer ${accessToken()}") }
            when {
                res.status == HttpStatusCode.TooManyRequests -> {
                    val wait = res.headers[HttpHeaders.RetryAfter]?.toLongOrNull()?.coerceIn(1, 30) ?: (2L shl attempt)
                    delay(wait * 1000)
                }
                res.status == HttpStatusCode.Unauthorized && attempt == 0 -> db.tx { kvPut(K_ACCESS_EXP, "0") }
                res.status.value in 200..299 -> return json.parseToJsonElement(res.bodyAsText()).jsonObject
                else -> throw IllegalStateException("Spotify ${res.status.value} for ${url.substringBefore('?')}: ${res.bodyAsText().take(200)}")
            }
        }
        throw IllegalStateException("Spotify kept rate-limiting ${url.substringBefore('?')}")
    }

    private suspend fun accessToken(): String {
        val (access, exp, refresh) = withContext(Dispatchers.IO) { db.tx { Triple(kvGet(K_ACCESS), kvGet(K_ACCESS_EXP)?.toLongOrNull() ?: 0, kvGet(K_REFRESH)) } }
        if (access != null && exp > clock() + 60_000) return access
        refresh ?: throw IllegalStateException("Spotify is not connected")
        val token = tokenRequest("grant_type" to "refresh_token", "refresh_token" to refresh)
        saveTokens(token)
        return token["access_token"]!!.jsonPrimitive.content
    }

    private suspend fun tokenRequest(vararg form: Pair<String, String>): JsonObject {
        val res: HttpResponse = http.submitForm(
            "${config.spotifyAccountsBaseUrl}/api/token",
            parameters {
                form.forEach { (k, v) -> append(k, v) }
                if (config.spotifyClientSecret.isNullOrBlank()) append("client_id", config.spotifyClientId!!)
            },
        ) {
            config.spotifyClientSecret?.takeIf { it.isNotBlank() }?.let { secret ->
                header(HttpHeaders.Authorization, "Basic " + Base64.getEncoder().encodeToString("${config.spotifyClientId}:$secret".toByteArray()))
            }
        }
        val text = res.bodyAsText()
        if (res.status.value !in 200..299) {
            if (form.first().second == "refresh_token" && text.contains("invalid_grant")) {
                withContext(Dispatchers.IO) { db.tx { kvPut(K_REFRESH, null); kvPut(K_ERROR, "Spotify access was revoked. Connect again.") } }
            }
            throw ApiException(HttpStatusCode.BadGateway, ApiErrorCodes.UPSTREAM_ERROR, "Spotify token request failed (${res.status.value})")
        }
        return json.parseToJsonElement(text).jsonObject
    }

    private suspend fun saveTokens(token: JsonObject) = withContext(Dispatchers.IO) {
        val access = token["access_token"]?.jsonPrimitive?.contentOrNull ?: throw IllegalStateException("No access_token from Spotify")
        val expiresIn = token["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600
        db.tx {
            kvPut(K_ACCESS, access)
            kvPut(K_ACCESS_EXP, (clock() + expiresIn * 1000).toString())
            token["refresh_token"]?.jsonPrimitive?.contentOrNull?.let { kvPut(K_REFRESH, it) }
        }
    }

    companion object {
        const val SCOPES = "user-library-read playlist-read-private playlist-read-collaborative user-read-private"
        private const val STATE_TTL_MS = 10 * 60_000L
        private const val MAX_LIKED = 2000
        private const val MAX_PLAYLISTS = 100
        private const val MAX_PER_PLAYLIST = 500
        private const val K_REFRESH = "spotify.refresh_token"
        private const val K_ACCESS = "spotify.access_token"
        private const val K_ACCESS_EXP = "spotify.access_expires_ms"
        private const val K_NAME = "spotify.display_name"
        private const val K_LAST_IMPORT = "spotify.last_import_ms"
        private const val K_IMPORTED = "spotify.imported_songs"
        private const val K_ERROR = "spotify.last_error"
    }
}
