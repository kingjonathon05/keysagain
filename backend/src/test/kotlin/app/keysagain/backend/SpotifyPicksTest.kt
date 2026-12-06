package app.keysagain.backend

import app.keysagain.backend.spotify.SpotifyService
import app.keysagain.backend.sync.RecordType
import app.keysagain.model.MatchStatus
import app.keysagain.model.PickedSong
import app.keysagain.model.Song
import app.keysagain.model.remote.SpotifyPlaylist
import app.keysagain.model.remote.SpotifyStatus
import app.keysagain.model.remote.SpotifyTrack
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.delete
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.server.testing.ApplicationTestBuilder
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

class SpotifyPicksTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val names = mapOf("trackaaaaa1" to "Clocks", "trackbbbbb2" to "Yellow", "trackccccc3" to "Fix You", "trackddddd9" to "Viva la Vida")

    private fun t(id: String) =
        """{"type":"track","id":"$id","name":"${names[id]}","duration_ms":240000,"is_local":false,"artists":[{"name":"Coldplay"}],"album":{"images":[{"url":"https://i/300","width":300}]}}"""

    private fun env(topAllowed: AtomicBoolean = AtomicBoolean(true), scope: String = "user-top-read user-read-recently-played playlist-read-private") =
        TestEnv({ it.copy(spotifyClientId = "cid") }) { req ->
            val p = req.url.encodedPath
            when {
                p.endsWith("/me/playlists") -> respond(
                    """{"items":[{"id":"playlistAAA1","name":"Chill","owner":{"display_name":"me"},"items":{"total":2}},{"id":"playlistBBB2","name":"Piano","tracks":{"total":2}}],"next":null}""",
                    HttpStatusCode.OK, json,
                )
                p.endsWith("/playlists/playlistAAA1/items") -> respond("""{"items":[{"item":${t("trackaaaaa1")}},{"item":${t("trackbbbbb2")}}],"next":null}""", HttpStatusCode.OK, json)
                p.endsWith("/playlists/playlistBBB2/items") -> respond("""{"items":[{"item":${t("trackbbbbb2")}},{"item":${t("trackccccc3")}}],"next":null}""", HttpStatusCode.OK, json)
                p.contains("/tracks/") -> respond(t(p.substringAfterLast('/')), HttpStatusCode.OK, json)
                p.endsWith("/search") -> respond("""{"tracks":{"items":[${t("trackddddd9")}]}}""", HttpStatusCode.OK, json)
                p.endsWith("/me/top/tracks") ->
                    if (topAllowed.get()) respond("""{"items":[${t("trackbbbbb2")},${t("trackaaaaa1")}]}""", HttpStatusCode.OK, json)
                    else respond("""{"error":{"status":403,"message":"Forbidden"}}""", HttpStatusCode.Forbidden, json)
                p.endsWith("/me/player/recently-played") ->
                    if (topAllowed.get()) respond("""{"items":[{"track":${t("trackddddd9")},"played_at":"2025-12-05T10:00:00Z"}]}""", HttpStatusCode.OK, json)
                    else respond("""{"error":{"status":404}}""", HttpStatusCode.NotFound, json)
                else -> error("unexpected ${req.url}")
            }
        }.also { e ->
            e.db.tx {
                kvPut("spotify.refresh_token", "rt"); kvPut("spotify.access_token", "at")
                kvPut("spotify.access_expires_ms", (e.now.get() + 3_600_000).toString()); kvPut("spotify.scope", scope)
            }
        }

    private suspend inline fun <reified T> ApplicationTestBuilder.call(token: String, method: String, path: String, body: String? = null, ser: kotlinx.serialization.KSerializer<T>): T {
        val res = when (method) {
            "PUT" -> client.put(path) { header(HttpHeaders.Authorization, "Bearer $token"); contentType(ContentType.Application.Json); setBody(body!!) }
            "POST" -> client.post(path) { header(HttpHeaders.Authorization, "Bearer $token"); contentType(ContentType.Application.Json); setBody(body!!) }
            else -> getAuthed(path, token)
        }
        assertEquals(res.bodyAsText(), HttpStatusCode.OK, res.status)
        return McpJson.decodeFromString(ser, res.bodyAsText())
    }

    private val playlists = ListSerializer(SpotifyPlaylist.serializer())
    private val pickedList = ListSerializer(PickedSong.serializer())

    @Test
    fun `follow playlists, pick songs, rank by listening and unpick`() {
        val e = env()
        e.run {
            val tok = pairDevice(e).deviceToken
            val pls = call(tok, "GET", "/api/spotify/playlists", ser = playlists)
            assertEquals(listOf("Chill" to false, "Piano" to false), pls.map { it.name to it.followed })
            assertEquals(2, pls[0].trackCount)

            val after = call(tok, "PUT", "/api/spotify/follows", """{"playlistIds":["playlistAAA1"]}""", playlists)
            assertTrue(after.single { it.id == "playlistAAA1" }.followed)
            assertEquals(setOf("trackaaaaa1", "trackbbbbb2"), e.backend.notes.picked.all().map { it.spotifyTrackId }.toSet())
            // Picked songs are wishlist songs too.
            assertEquals(setOf("trackaaaaa1", "trackbbbbb2"), e.backend.records.all(RecordType.SONG, Song.serializer()).map { it.id }.toSet())

            val found = call(tok, "GET", "/api/spotify/search?q=viva", ser = ListSerializer(SpotifyTrack.serializer()))
            assertEquals("Viva la Vida", found.single().title)
            e.now.addAndGet(1000)
            call(tok, "POST", "/api/spotify/picks", """{"trackIds":["trackddddd9"]}""", pickedList)

            val ranked = call(tok, "GET", "/api/spotify/picked?range=SHORT", ser = pickedList)
            assertEquals(listOf("trackbbbbb2", "trackaaaaa1", "trackddddd9"), ranked.map { it.spotifyTrackId })
            assertEquals(1, ranked[0].topRank)
            assertEquals(Instant.parse("2025-12-05T10:00:00Z").toEpochMilli(), ranked[2].lastPlayedMs)
            assertEquals(listOf("playlistAAA1"), ranked[0].fromPlaylists)
            assertTrue(ranked[2].fromPlaylists.isEmpty())

            // Switch to the other playlist: Clocks goes, Yellow stays, Fix You arrives; the single pick stays.
            call(tok, "PUT", "/api/spotify/follows", """{"playlistIds":["playlistBBB2"]}""", playlists)
            assertEquals(setOf("trackbbbbb2", "trackccccc3", "trackddddd9"), e.backend.notes.picked.all().map { it.spotifyTrackId }.toSet())

            assertEquals(HttpStatusCode.NoContent, client.delete("/api/spotify/picks/trackddddd9") { header(HttpHeaders.Authorization, "Bearer $tok") }.status)
            // Hidden + un-picked stays away; un-picked but not hidden comes back with the playlist.
            e.backend.notes.findAll.awaitIdleBlocking()
            e.backend.notes.picked.updateMatch("trackccccc3") { it.copy(status = MatchStatus.HIDDEN) }
            client.delete("/api/spotify/picks/trackccccc3") { header(HttpHeaders.Authorization, "Bearer $tok") }
            client.delete("/api/spotify/picks/trackbbbbb2") { header(HttpHeaders.Authorization, "Bearer $tok") }
            runBlocking { e.backend.spotify.refreshFollowed() }
            assertEquals(setOf("trackbbbbb2"), e.backend.notes.picked.all().map { it.spotifyTrackId }.toSet())
            assertEquals(HttpStatusCode.BadRequest, client.delete("/api/spotify/picks/bad!") { header(HttpHeaders.Authorization, "Bearer $tok") }.status)
            e.backend.notes.findAll.awaitIdleBlocking()
        }
    }

    @Test
    fun `without top tracks the order is newest first and the status says so`() {
        val allowed = AtomicBoolean(false)
        val e = env(allowed)
        e.run {
            val tok = pairDevice(e).deviceToken
            call(tok, "POST", "/api/spotify/picks", """{"trackIds":["trackaaaaa1"]}""", pickedList)
            e.now.addAndGet(5000)
            call(tok, "POST", "/api/spotify/picks", """{"trackIds":["trackccccc3"]}""", pickedList)
            val ranked = call(tok, "GET", "/api/spotify/picked", ser = pickedList)
            assertEquals(listOf("trackccccc3", "trackaaaaa1"), ranked.map { it.spotifyTrackId })
            assertTrue(ranked.all { it.topRank == null })
            val st = call(tok, "GET", "/api/spotify/status", ser = SpotifyStatus.serializer())
            assertEquals(SpotifyService.RANKING_UNAVAILABLE, st.lastError)
            assertEquals(2, st.importedSongs)
            assertEquals(HttpStatusCode.BadRequest, getAuthed("/api/spotify/picked?range=FOREVER", tok).status)
            e.backend.notes.findAll.awaitIdleBlocking()
        }
    }

    @Test
    fun `a token without the ranking scopes asks to reconnect`() {
        val e = env(scope = "user-library-read playlist-read-private")
        e.run {
            val st = call(pairDevice(e).deviceToken, "GET", "/api/spotify/status", ser = SpotifyStatus.serializer())
            assertEquals(SpotifyService.RECONNECT_MESSAGE, st.lastError)
            assertFalse(st.importing)
        }
    }

    @Test
    fun `picks need spotify connected`() {
        val e = TestEnv({ it.copy(spotifyClientId = "cid") })
        e.run {
            val tok = pairDevice(e).deviceToken
            assertEquals(HttpStatusCode.Conflict, getAuthed("/api/spotify/playlists", tok).status)
            assertEquals(HttpStatusCode.OK, getAuthed("/api/spotify/picked", tok).status)
        }
    }
}

fun app.keysagain.backend.notes.FindAllService.awaitIdleBlocking() = runBlocking { awaitIdle() }
