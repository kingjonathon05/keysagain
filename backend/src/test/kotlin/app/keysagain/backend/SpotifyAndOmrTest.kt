package app.keysagain.backend

import app.keysagain.backend.sync.RecordType
import app.keysagain.model.Song
import app.keysagain.model.remote.SpotifyLoginUrl
import app.keysagain.model.remote.SpotifyStatus
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SpotifyAndOmrTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun track(id: String, name: String, artist: String) =
        """{"track":{"type":"track","id":"$id","name":"$name","is_local":false,"artists":[{"name":"$artist"}],"album":{"images":[{"url":"https://i/640","width":640},{"url":"https://i/64","width":64}]}}}"""

    private fun spotifyEnv() = TestEnv({ it.copy(spotifyClientId = "cid", spotifyClientSecret = "secret") }) { req ->
        val path = req.url.encodedPath
        when {
            path == "/api/token" -> respond("""{"access_token":"at","token_type":"Bearer","expires_in":3600,"refresh_token":"rt"}""", HttpStatusCode.OK, json)
            path.endsWith("/me") -> respond("""{"id":"jk","display_name":"Jonathon"}""", HttpStatusCode.OK, json)
            path.endsWith("/me/tracks") && req.url.parameters["offset"] == null ->
                respond("""{"items":[${track("t1", "Clocks", "Coldplay")}],"next":"https://api.spotify.com/v1/me/tracks?offset=1&limit=50"}""", HttpStatusCode.OK, json)
            path.endsWith("/me/tracks") -> respond("""{"items":[${track("t2", "River Flows in You", "Yiruma")}],"next":null}""", HttpStatusCode.OK, json)
            path.endsWith("/me/playlists") -> respond("""{"items":[{"id":"p1","name":"Piano"}],"next":null}""", HttpStatusCode.OK, json)
            path.endsWith("/playlists/p1/items") -> respond("""{"error":{"status":404}}""", HttpStatusCode.NotFound, json)
            path.endsWith("/playlists/p1/tracks") ->
                respond("""{"items":[${track("t1", "Clocks", "Coldplay")},${track("t3", "Gymnopedie No.1", "Satie")},{"track":{"type":"episode","id":"e1","name":"Pod"}}],"next":null}""", HttpStatusCode.OK, json)
            else -> error("unexpected ${req.url}")
        }
    }

    @Test
    fun `sign-in with PKCE then import liked songs and playlists`() {
        val e = spotifyEnv()
        e.run {
            val dev = pairDevice(e)
            val res = client.post("/api/spotify/login-url") { header(HttpHeaders.Authorization, "Bearer ${dev.deviceToken}") }
            val login = McpJson.decodeFromString(SpotifyLoginUrl.serializer(), res.bodyAsText())
            assertTrue(login.url.startsWith("$BASE/api/spotify/login?state="))

            val nr = noRedirectClient()
            val redirect = nr.get(Url(login.url).encodedPathAndQuery)
            assertEquals(HttpStatusCode.Found, redirect.status)
            val authorize = Url(redirect.headers[HttpHeaders.Location]!!)
            assertEquals("accounts.spotify.com", authorize.host)
            assertEquals("S256", authorize.parameters["code_challenge_method"])
            assertEquals("$BASE/api/spotify/callback", authorize.parameters["redirect_uri"])
            val state = authorize.parameters["state"]!!

            val cb = nr.get("/api/spotify/callback?code=abc&state=$state")
            assertTrue(cb.bodyAsText().contains("Spotify connected"))
            // The import runs in the background; run one synchronously to make the test deterministic.
            runBlocking { e.backend.spotify.importNow() }
            val songs = e.backend.records.all(RecordType.SONG, Song.serializer()).map { it.stamped.value }
            assertEquals(setOf("t1", "t2", "t3"), songs.map { it.spotifyTrackId }.toSet())
            assertEquals("https://i/64", songs.first { it.spotifyTrackId == "t1" }.albumArtUrl)

            val tokenCall = e.outbound.first { it.url.encodedPath == "/api/token" }
            assertTrue(tokenCall.headers[HttpHeaders.Authorization]!!.startsWith("Basic "))

            val status = McpJson.decodeFromString(SpotifyStatus.serializer(), getAuthed("/api/spotify/status", dev.deviceToken).bodyAsText())
            assertTrue(status.connected)
            assertEquals("Jonathon", status.displayName)
            assertEquals(3, status.importedSongs)

            // A reused state is refused.
            assertTrue(nr.get("/api/spotify/callback?code=abc&state=$state").bodyAsText().contains("Couldn't connect"))
        }
    }

    @Test
    fun `spotify not configured is a clear 503`() {
        val e = TestEnv()
        e.run {
            val dev = pairDevice(e)
            assertEquals(HttpStatusCode.ServiceUnavailable, client.post("/api/spotify/login-url") { header(HttpHeaders.Authorization, "Bearer ${dev.deviceToken}") }.status)
        }
    }

    @Test
    fun `omr without audiveris explains how to set it up`() {
        val e = TestEnv()
        e.run {
            val dev = pairDevice(e)
            val res = client.post("/api/omr") {
                header(HttpHeaders.Authorization, "Bearer ${dev.deviceToken}")
                contentType(ContentType.Image.PNG)
                setBody(byteArrayOf(1, 2, 3))
            }
            assertEquals(HttpStatusCode.ServiceUnavailable, res.status)
            assertTrue(res.bodyAsText().contains("AUDIVERIS_PATH"))
        }
    }

    @Test
    fun `omr runs the audiveris CLI and returns its MusicXML`() {
        val script = File.createTempFile("fake-audiveris", ".sh").apply {
            writeText(
                """#!/bin/sh
                |# args: -batch -export -output <dir> <input>
                |out="${'$'}4"
                |printf '<score-partwise version="4.0"><part-list/></score-partwise>' > "${'$'}out/page.xml"
                |""".trimMargin(),
            )
            setExecutable(true)
        }
        val e = TestEnv({ it.copy(audiverisPath = script.absolutePath) })
        e.run {
            val dev = pairDevice(e)
            val res = client.post("/api/omr") {
                header(HttpHeaders.Authorization, "Bearer ${dev.deviceToken}")
                contentType(ContentType.Application.Pdf)
                setBody(byteArrayOf(37, 80, 68, 70))
            }
            assertEquals(res.bodyAsText(), HttpStatusCode.OK, res.status)
            assertTrue(res.bodyAsText().startsWith("<score-partwise"))
        }
    }

    @Test
    fun `mxl archives are unpacked via container xml`() {
        val bytes = ByteArrayOutputStream().also { bos ->
            ZipOutputStream(bos).use { z ->
                z.putNextEntry(ZipEntry("META-INF/container.xml"))
                z.write("""<container><rootfiles><rootfile full-path="score/main.xml"/></rootfiles></container>""".toByteArray())
                z.putNextEntry(ZipEntry("score/main.xml"))
                z.write("<score-partwise/>".toByteArray())
            }
        }.toByteArray()
        assertEquals("<score-partwise/>", app.keysagain.backend.omr.OmrService.unzipMxl(bytes))
    }

    @Test
    fun `config parses env files and validates secrets`() {
        val m = BackendConfig.parseEnvFile(
            """
            # comment
            export PUBLIC_BASE_URL="https://keys.example.com"
            ANTHROPIC_MODEL=claude-sonnet-5-5 # trailing comment
            KEYSAGAIN_ADMIN_PASSWORD='with spaces and # hash'
            """.trimIndent(),
        )
        val c = BackendConfig.fromMap(m)
        assertEquals("https://keys.example.com", c.publicBaseUrl)
        assertEquals("claude-sonnet-5-5", c.anthropicModel)
        assertEquals("with spaces and # hash", c.adminPassword)
        assertNotNull(c.validate().find { it.contains("SIGNING_KEY") })
    }
}

