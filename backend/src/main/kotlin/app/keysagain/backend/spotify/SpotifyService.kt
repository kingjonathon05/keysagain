package app.keysagain.backend.spotify

import app.keysagain.backend.ApiException
import app.keysagain.backend.BackendConfig
import app.keysagain.backend.Db
import app.keysagain.backend.Secrets
import app.keysagain.backend.kvGet
import app.keysagain.backend.kvPut
import app.keysagain.backend.notes.PickedStore
import app.keysagain.backend.queryOne
import app.keysagain.backend.update
import app.keysagain.model.MatchStatus
import app.keysagain.model.PickedSong
import app.keysagain.model.SpotifyMatch
import app.keysagain.model.TopRange
import app.keysagain.model.remote.ApiErrorCodes
import app.keysagain.model.remote.SpotifyLoginUrl
import app.keysagain.model.remote.SpotifyPlaylist
import app.keysagain.model.remote.SpotifyStatus
import app.keysagain.model.remote.SpotifyTrack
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
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** A Spotify Web API error with its HTTP status (403/404 mean "not available to this app"). */
class SpotifyHttpException(val status: Int, message: String) : Exception(message)

/**
 * Spotify sign-in (authorization code + PKCE, run by the backend so the client secret and refresh token stay on the
 * Mac) and the user's *picks*: playlists they chose to follow plus single songs. Nothing else from their library is
 * imported. Followed playlists are re-read daily ([refreshIfStale]); new songs are handed to [onNewPicks] (find-all).
 * Every picked song is also a wishlist `Song` record (inserted only if absent) so the rest of the app still sees it.
 */
class SpotifyService(
    private val config: BackendConfig,
    private val db: Db,
    private val picked: PickedStore,
    private val http: HttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val log = LoggerFactory.getLogger("spotify")
    private val json = Json { ignoreUnknownKeys = true }
    private val refreshing = AtomicBoolean(false)
    private val rankCache = ConcurrentHashMap<TopRange, Pair<Long, Ranking>>()

    /** Called with newly picked track ids after a refresh or pick (wired to find-all). */
    @Volatile var onNewPicks: (List<String>) -> Unit = {}

    data class Ranking(val topRank: Map<String, Int>, val lastPlayed: Map<String, Long>, val available: Boolean)

    private fun requireConfigured() {
        if (!config.spotifyConfigured) throw ApiException(HttpStatusCode.ServiceUnavailable, ApiErrorCodes.NOT_CONFIGURED, "SPOTIFY_CLIENT_ID is not set on the backend")
    }

    private fun requireConnected() {
        requireConfigured()
        if (db.tx { kvGet(K_REFRESH) } == null) throw ApiException(HttpStatusCode.Conflict, ApiErrorCodes.NOT_CONFIGURED, "Spotify is not connected. Connect it from Connections in the app.")
    }

    // ---------- Sign-in ----------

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

    /** Completes sign-in from Spotify's redirect, then refreshes followed playlists in the background. */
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
        saveTokens(token, fromAuthorization = true)
        val me = apiGet("/me")
        withContext(Dispatchers.IO) {
            db.tx {
                kvPut(K_NAME, me["display_name"]?.jsonPrimitive?.contentOrNull ?: me["id"]?.jsonPrimitive?.contentOrNull)
                kvPut(K_ERROR, null)
                kvPut(K_RANK_NOTE, null)
            }
        }
        rankCache.clear()
        startRefresh()
    }

    fun status(): SpotifyStatus {
        val count = picked.all().size
        return db.tx {
            val connected = kvGet(K_REFRESH) != null
            val scopes = kvGet(K_SCOPE)?.split(' ')?.toSet()
            val missingScopes = connected && (scopes == null || !scopes.containsAll(RANKING_SCOPES))
            SpotifyStatus(
                configured = config.spotifyConfigured,
                connected = connected,
                displayName = kvGet(K_NAME),
                lastImportMs = kvGet(K_LAST_IMPORT)?.toLongOrNull(),
                importedSongs = count,
                lastError = kvGet(K_ERROR) ?: (if (missingScopes) RECONNECT_MESSAGE else null) ?: kvGet(K_RANK_NOTE),
                importing = refreshing.get(),
            )
        }
    }

    fun disconnect() = db.tx { listOf(K_REFRESH, K_ACCESS, K_ACCESS_EXP, K_NAME, K_ERROR, K_SCOPE, K_RANK_NOTE).forEach { kvPut(it, null) } }

    // ---------- Playlists and picks ----------

    fun followedIds(): Set<String> = readSet(K_FOLLOWED)

    private fun singleIds(): Set<String> = readSet(K_SINGLES)

    private fun readSet(key: String): Set<String> =
        db.tx { kvGet(key) }?.let { json.decodeFromString(ListSerializer(String.serializer()), it).toSet() } ?: emptySet()

    private fun saveSet(key: String, ids: Set<String>) = db.tx { kvPut(key, json.encodeToString(ListSerializer(String.serializer()), ids.sorted())) }

    /** The user's playlists (own and saved), with whether each is followed for Find Notes. */
    suspend fun playlists(): List<SpotifyPlaylist> {
        requireConnected()
        val followed = withContext(Dispatchers.IO) { followedIds() }
        val out = ArrayList<SpotifyPlaylist>()
        var url: String? = "/me/playlists?limit=50"
        while (url != null && out.size < MAX_PLAYLISTS) {
            val page = apiGet(url)
            for (pl in page["items"]?.jsonArray.orEmpty().mapNotNull { it as? JsonObject }) {
                val id = pl["id"]?.jsonPrimitive?.contentOrNull ?: continue
                val count = ((pl["tracks"] as? JsonObject) ?: (pl["items"] as? JsonObject))?.get("total")?.jsonPrimitive?.intOrNull ?: 0
                out += SpotifyPlaylist(
                    id = id,
                    name = pl["name"]?.jsonPrimitive?.contentOrNull ?: "Playlist",
                    owner = (pl["owner"] as? JsonObject)?.get("display_name")?.jsonPrimitive?.contentOrNull,
                    trackCount = count,
                    imageUrl = image(pl["images"]),
                    followed = id in followed,
                )
            }
            url = page["next"]?.jsonPrimitive?.contentOrNull
        }
        return out
    }

    /** Replaces the followed set, then re-reads followed playlists (new songs picked, dropped playlists' songs removed). */
    suspend fun setFollows(ids: List<String>): List<SpotifyPlaylist> {
        requireConnected()
        ids.forEach { checkId(it, "playlist id") }
        withContext(Dispatchers.IO) { saveSet(K_FOLLOWED, ids.toSet()) }
        refreshFollowed()
        return playlists()
    }

    /** Follows one more playlist (MCP), keeping the others. Returns the newly picked track ids. */
    suspend fun follow(id: String): List<String> {
        requireConnected()
        val cur = withContext(Dispatchers.IO) { followedIds() }
        if (id in cur) return emptyList()
        withContext(Dispatchers.IO) { saveSet(K_FOLLOWED, cur + id) }
        return refreshFollowed()
    }

    suspend fun searchTracks(q: String): List<SpotifyTrack> {
        requireConnected()
        val query = q.trim().take(200)
        if (query.isEmpty()) throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.BAD_REQUEST, "q is required")
        val res = apiGet(
            URLBuilder("${config.spotifyApiBaseUrl}/search").apply {
                parameters.append("q", query); parameters.append("type", "track"); parameters.append("limit", "20")
            }.buildString(),
        )
        return (res["tracks"] as? JsonObject)?.get("items")?.jsonArray.orEmpty().mapNotNull { (it as? JsonObject)?.let(::parseTrack) }
    }

    /** Picks single songs. Picking a hidden song un-hides it. Returns every picked song, ordered. */
    suspend fun pick(trackIds: List<String>): List<PickedSong> {
        requireConnected()
        if (trackIds.isEmpty() || trackIds.size > 50) throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.BAD_REQUEST, "trackIds must have 1 to 50 ids")
        trackIds.forEach { checkId(it, "track id") }
        val tracks = trackIds.distinct().map { id ->
            parseTrack(apiGet("/tracks/$id")) ?: throw ApiException(HttpStatusCode.BadGateway, ApiErrorCodes.UPSTREAM_ERROR, "Spotify has no track $id")
        }
        val fresh = withContext(Dispatchers.IO) {
            saveSet(K_SINGLES, singleIds() + tracks.map { it.id })
            tracks.mapNotNull { t ->
                val cur = picked.getAny(t.id)
                val alive = cur?.takeIf { !it.deleted }?.value
                val match = cur?.value?.match?.let {
                    if (it.status == MatchStatus.HIDDEN) it.copy(status = if (it.librarySongId != null) MatchStatus.FOUND_SAVED else MatchStatus.NOT_SEARCHED) else it
                } ?: SpotifyMatch(t.id)
                val song = (alive ?: PickedSong(t.id, t.title, t.artist, t.durationMs, t.albumArtUrl, addedAtMs = clock()))
                    .copy(title = t.title, artist = t.artist, durationMs = t.durationMs, albumArtUrl = t.albumArtUrl, match = match)
                if (song != alive) picked.put(song)
                picked.ensureSong(song)
                t.id.takeIf { alive == null }
            }
        }
        if (fresh.isNotEmpty()) onNewPicks(fresh)
        return withContext(Dispatchers.IO) { picked.all().sortedWith(PickedSong.ORDER) }
    }

    /** Un-picks a song. Songs still in a followed playlist come back on the next refresh unless hidden. */
    fun unpick(trackId: String) {
        checkId(trackId, "track id")
        saveSet(K_SINGLES, singleIds() - trackId)
        picked.delete(trackId)
    }

    /** Picked songs ordered by [PickedSong.ORDER] after refreshing listening ranks for [range]. */
    suspend fun pickedSongs(range: TopRange): List<PickedSong> {
        val songs = withContext(Dispatchers.IO) { picked.all() }
        val connected = withContext(Dispatchers.IO) { db.tx { kvGet(K_REFRESH) } != null }
        if (!connected || !config.spotifyConfigured || songs.isEmpty()) return songs.sortedWith(PickedSong.ORDER)
        val r = ranking(range)
        val updated = songs.map { s -> s.copy(topRank = r.topRank[s.spotifyTrackId], lastPlayedMs = r.lastPlayed[s.spotifyTrackId] ?: s.lastPlayedMs) }
        withContext(Dispatchers.IO) {
            updated.zip(songs).filter { (n, o) -> n.topRank != o.topRank || n.lastPlayedMs != o.lastPlayedMs }.forEach { (n, _) ->
                // Re-read so a concurrent match update isn't overwritten.
                picked.get(n.spotifyTrackId)?.let { cur -> picked.put(cur.copy(topRank = n.topRank, lastPlayedMs = n.lastPlayedMs)) }
            }
        }
        return updated.sortedWith(PickedSong.ORDER)
    }

    /**
     * Top tracks (up to 100) for [range] and the last 50 plays. Spotify may refuse these for development-mode apps
     * (403/404): then nothing is ranked (picks fall back to newest first) and the status says so. Cached for an hour.
     */
    suspend fun ranking(range: TopRange): Ranking {
        rankCache[range]?.let { (at, r) -> if (clock() - at < RANK_TTL_MS) return r }
        val top = HashMap<String, Int>()
        val played = HashMap<String, Long>()
        var available = true
        try {
            for (offset in listOf(0, 50)) {
                val page = apiGet("/me/top/tracks?time_range=${range.spotifyParam}&limit=50&offset=$offset")
                val items = page["items"]?.jsonArray.orEmpty()
                items.forEachIndexed { i, el -> (el as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull?.let { top.putIfAbsent(it, offset + i + 1) } }
                if (items.size < 50) break
            }
        } catch (e: SpotifyHttpException) {
            if (e.status != 403 && e.status != 404) throw e
            available = false
        }
        try {
            val page = apiGet("/me/player/recently-played?limit=50")
            for (el in page["items"]?.jsonArray.orEmpty()) {
                val o = el as? JsonObject ?: continue
                val id = (o["track"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull ?: continue
                val at = o["played_at"]?.jsonPrimitive?.contentOrNull?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: continue
                played.merge(id, at, ::maxOf)
            }
        } catch (e: SpotifyHttpException) {
            if (e.status != 403 && e.status != 404) throw e
        }
        withContext(Dispatchers.IO) { db.tx { kvPut(K_RANK_NOTE, if (available) null else RANKING_UNAVAILABLE) } }
        if (!available) log.info("Spotify top tracks unavailable for this app; picks are ordered newest first")
        return Ranking(top, played, available).also { rankCache[range] = clock() to it }
    }

    // ---------- Daily refresh of followed playlists ----------

    /** Starts a refresh unless one is running. Returns false if already running or not connected. */
    fun startRefresh(): Boolean {
        if (!config.spotifyConfigured || db.tx { kvGet(K_REFRESH) } == null) return false
        if (refreshing.get()) return false
        scope.launch { runCatching { refreshFollowed() } }
        return true
    }

    /** Refreshes when the last refresh is older than [maxAgeMs] (daily job and phone pulls). */
    fun refreshIfStale(maxAgeMs: Long = DAY_MS) {
        val last = db.tx { kvGet(K_LAST_IMPORT)?.toLongOrNull() } ?: 0
        if (clock() - last > maxAgeMs) startRefresh()
    }

    /** Re-reads every followed playlist. Returns the newly picked track ids (also passed to [onNewPicks]). */
    suspend fun refreshFollowed(): List<String> {
        if (!refreshing.compareAndSet(false, true)) return emptyList()
        try {
            val followed = withContext(Dispatchers.IO) { followedIds() }
            val membership = LinkedHashMap<String, Pair<SpotifyTrack, MutableSet<String>>>()
            val failed = HashSet<String>()
            for (pid in followed) {
                try {
                    playlistTracks(pid).forEach { t -> membership.getOrPut(t.id) { t to LinkedHashSet() }.second += pid }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    failed += pid
                    log.warn("Couldn't read playlist {}: {}", pid, e.message)
                }
            }
            val fresh = withContext(Dispatchers.IO) { applyMembership(membership, followed, failed) }
            withContext(Dispatchers.IO) {
                db.tx {
                    kvPut(K_LAST_IMPORT, clock().toString())
                    kvPut(K_ERROR, if (failed.isEmpty()) null else "Couldn't read ${failed.size} followed playlist(s); will try again tomorrow")
                }
            }
            log.info("Spotify refresh: {} followed playlists, {} songs, {} new", followed.size, membership.size, fresh.size)
            if (fresh.isNotEmpty()) onNewPicks(fresh)
            return fresh
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            log.warn("Spotify refresh failed: {}", e.message)
            withContext(Dispatchers.IO) { db.tx { kvPut(K_ERROR, e.message ?: e.toString()); kvPut(K_LAST_IMPORT, clock().toString()) } }
            throw e
        } finally {
            refreshing.set(false)
        }
    }

    private fun applyMembership(membership: Map<String, Pair<SpotifyTrack, Set<String>>>, followed: Set<String>, failed: Set<String>): List<String> {
        val singles = singleIds()
        val fresh = ArrayList<String>()
        val now = clock()
        for ((id, entry) in membership) {
            val (t, lists) = entry
            val cur = picked.getAny(id)
            if (cur != null && cur.deleted && cur.value.match.status == MatchStatus.HIDDEN) continue // un-picked and hidden: stays away
            val alive = cur?.takeIf { !it.deleted }?.value
            val from = (lists + alive?.fromPlaylists.orEmpty().filter { it in failed }).toSortedSet().toList()
            val song = alive?.copy(fromPlaylists = from, title = t.title, artist = t.artist, durationMs = t.durationMs, albumArtUrl = t.albumArtUrl ?: alive.albumArtUrl)
                ?: PickedSong(t.id, t.title, t.artist, t.durationMs, t.albumArtUrl, addedAtMs = now, fromPlaylists = from, match = cur?.value?.match ?: SpotifyMatch(t.id))
            if (song != alive) picked.put(song)
            picked.ensureSong(song)
            if (alive == null) fresh += id
        }
        // Songs whose playlists were dropped (or that left them) and that weren't also picked on their own.
        for (p in picked.all()) {
            if (p.spotifyTrackId in membership || p.fromPlaylists.isEmpty()) continue
            val keep = p.fromPlaylists.filter { it in failed && it in followed }
            when {
                keep.isNotEmpty() -> if (keep != p.fromPlaylists) picked.put(p.copy(fromPlaylists = keep))
                p.spotifyTrackId in singles -> picked.put(p.copy(fromPlaylists = emptyList()))
                else -> picked.delete(p.spotifyTrackId)
            }
        }
        return fresh
    }

    private suspend fun playlistTracks(id: String): List<SpotifyTrack> {
        val out = ArrayList<SpotifyTrack>()
        suspend fun collect(first: String) {
            var url: String? = first
            while (url != null && out.size < MAX_PER_PLAYLIST) {
                val page = apiGet(url)
                for (el in page["items"]?.jsonArray.orEmpty()) {
                    val item = el as? JsonObject ?: continue
                    val track = (item["track"] as? JsonObject) ?: (item["item"] as? JsonObject) ?: continue
                    parseTrack(track)?.let { out += it }
                }
                url = page["next"]?.jsonPrimitive?.contentOrNull
            }
        }
        try {
            collect("/playlists/$id/items?limit=100")
        } catch (e: SpotifyHttpException) {
            if (e.status != 404 && e.status != 403) throw e
            out.clear()
            collect("/playlists/$id/tracks?limit=100")
        }
        return out.distinctBy { it.id }
    }

    private fun parseTrack(track: JsonObject): SpotifyTrack? {
        if (track["type"]?.jsonPrimitive?.contentOrNull.let { it != null && it != "track" }) return null
        if (track["is_local"]?.jsonPrimitive?.booleanOrNull == true) return null
        val id = track["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val title = track["name"]?.jsonPrimitive?.contentOrNull ?: return null
        val artist = track["artists"]?.jsonArray.orEmpty().mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull }.joinToString(", ")
        return SpotifyTrack(
            id = id, title = title, artist = artist.ifEmpty { "Unknown artist" },
            durationMs = track["duration_ms"]?.jsonPrimitive?.longOrNull ?: 0,
            albumArtUrl = image((track["album"] as? JsonObject)?.get("images")),
        )
    }

    /** Smallest image at least 64 px wide (or the only one). */
    private fun image(images: JsonElement?): String? =
        (images as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .sortedBy { it["width"]?.jsonPrimitive?.intOrNull ?: Int.MAX_VALUE }
            .let { l -> l.firstOrNull { (it["width"]?.jsonPrimitive?.intOrNull ?: 0) >= 64 } ?: l.lastOrNull() }
            ?.get("url")?.jsonPrimitive?.contentOrNull

    private fun checkId(id: String, what: String) {
        if (!id.matches(Regex("[A-Za-z0-9]{10,40}"))) throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.BAD_REQUEST, "Bad $what '$id'")
    }

    // ---------- HTTP ----------

    private suspend fun apiGet(pathOrUrl: String): JsonObject {
        val url = if (pathOrUrl.startsWith("http")) pathOrUrl else config.spotifyApiBaseUrl + pathOrUrl
        repeat(4) { attempt ->
            val res = http.get(url) { header(HttpHeaders.Authorization, "Bearer ${accessToken()}") }
            when {
                res.status == HttpStatusCode.TooManyRequests -> {
                    val wait = res.headers[HttpHeaders.RetryAfter]?.toLongOrNull()?.coerceIn(1, 30) ?: (2L shl attempt)
                    delay(wait * 1000)
                }
                res.status == HttpStatusCode.Unauthorized && attempt == 0 -> withContext(Dispatchers.IO) { db.tx { kvPut(K_ACCESS_EXP, "0") } }
                res.status.value in 200..299 -> return json.parseToJsonElement(res.bodyAsText()).jsonObject
                else -> throw SpotifyHttpException(
                    res.status.value,
                    "Spotify ${res.status.value} for ${url.substringBefore('?').removePrefix(config.spotifyApiBaseUrl)}: ${res.bodyAsText().take(200)}",
                )
            }
        }
        throw IllegalStateException("Spotify kept rate-limiting ${url.substringBefore('?')}")
    }

    private suspend fun accessToken(): String {
        val (access, exp, refresh) = withContext(Dispatchers.IO) { db.tx { Triple(kvGet(K_ACCESS), kvGet(K_ACCESS_EXP)?.toLongOrNull() ?: 0, kvGet(K_REFRESH)) } }
        if (access != null && exp > clock() + 60_000) return access
        refresh ?: throw IllegalStateException("Spotify is not connected")
        val token = tokenRequest("grant_type" to "refresh_token", "refresh_token" to refresh)
        saveTokens(token, fromAuthorization = false)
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

    private suspend fun saveTokens(token: JsonObject, fromAuthorization: Boolean) = withContext(Dispatchers.IO) {
        val access = token["access_token"]?.jsonPrimitive?.contentOrNull ?: throw IllegalStateException("No access_token from Spotify")
        val expiresIn = token["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600
        db.tx {
            kvPut(K_ACCESS, access)
            kvPut(K_ACCESS_EXP, (clock() + expiresIn * 1000).toString())
            token["refresh_token"]?.jsonPrimitive?.contentOrNull?.let { kvPut(K_REFRESH, it) }
            // Scopes actually granted. Tokens from before the ranking scopes existed have none stored: ask to reconnect.
            val scope = token["scope"]?.jsonPrimitive?.contentOrNull
            if (scope != null) kvPut(K_SCOPE, scope) else if (fromAuthorization) kvPut(K_SCOPE, SCOPES)
        }
    }

    companion object {
        const val SCOPES = "user-library-read playlist-read-private playlist-read-collaborative user-read-private user-top-read user-read-recently-played"
        val RANKING_SCOPES = setOf("user-top-read", "user-read-recently-played")
        const val RECONNECT_MESSAGE = "Reconnect Spotify: Keys Again now needs permission to read your top tracks and recently played songs to sort your picks."
        const val RANKING_UNAVAILABLE = "Spotify no longer shares top tracks with this app, so your picks are sorted newest first."
        const val DAY_MS = 24 * 3_600_000L
        private const val RANK_TTL_MS = 3_600_000L
        private const val STATE_TTL_MS = 10 * 60_000L
        private const val MAX_PLAYLISTS = 200
        private const val MAX_PER_PLAYLIST = 500
        private const val K_REFRESH = "spotify.refresh_token"
        private const val K_ACCESS = "spotify.access_token"
        private const val K_ACCESS_EXP = "spotify.access_expires_ms"
        private const val K_NAME = "spotify.display_name"
        private const val K_LAST_IMPORT = "spotify.last_import_ms"
        private const val K_ERROR = "spotify.last_error"
        private const val K_SCOPE = "spotify.scope"
        private const val K_RANK_NOTE = "spotify.ranking_note"
        private const val K_FOLLOWED = "spotify.followed_playlists"
        private const val K_SINGLES = "spotify.single_picks"
    }
}
