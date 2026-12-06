package app.keysagain.backend

import app.keysagain.backend.FakeConnector.Companion.cand
import app.keysagain.backend.sync.RecordType
import app.keysagain.model.LibrarySong
import app.keysagain.model.MatchStatus
import app.keysagain.model.NotesSource
import app.keysagain.model.PickedSong
import app.keysagain.model.Song
import app.keysagain.model.SongFile
import app.keysagain.model.SpotifyMatch
import app.keysagain.model.WishlistStatus
import app.keysagain.model.remote.FindAllRequest
import app.keysagain.model.remote.FindAllStatus
import app.keysagain.model.remote.FindNotesSyncPush
import app.keysagain.model.remote.MatchAction
import app.keysagain.model.remote.PairResponse
import app.keysagain.model.remote.Stamped
import app.keysagain.model.remote.SyncPullResponse
import app.keysagain.model.remote.SyncPushRequest
import app.keysagain.model.remote.SyncPushResponse
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FindAllSyncMcpTest {
    private val clocks = TestMidi.song(variant = 0)
    private val alt1 = TestMidi.song(variant = 1)
    private val alt2 = TestMidi.song(variant = 2)

    /** "Clocks" has a perfect file; "Yellow" only a poorly named one (review); "Fix You" nothing. */
    private fun connectors() = listOf(
        FakeConnector(
            NotesSource.MUTOPIA,
            listings = mapOf(
                "clocks" to listOf(cand(NotesSource.MUTOPIA, "Clocks", "Coldplay", "https://m/clocks.mid")),
                "yellow" to listOf(
                    cand(NotesSource.MUTOPIA, "Mellow Yellow Medley", "Donovan", "https://m/y1.mid"),
                    cand(NotesSource.MUTOPIA, "Yellow Submarine", "Beatles", "https://m/y2.mid"),
                ),
            ),
            files = mapOf("https://m/clocks.mid" to clocks, "https://m/y1.mid" to alt1, "https://m/y2.mid" to alt2),
        ),
    )

    private fun pick(e: TestEnv, id: String, title: String, artist: String, status: MatchStatus = MatchStatus.NOT_SEARCHED) =
        e.backend.notes.picked.put(PickedSong(id, title, artist, 200_000, addedAtMs = e.now.get(), match = SpotifyMatch(id, status)))

    private suspend fun ApplicationTestBuilder.post(dev: PairResponse, path: String, body: String) = client.post(path) {
        header(HttpHeaders.Authorization, "Bearer ${dev.deviceToken}")
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    @Test
    fun `find-all saves, queues for review or marks not found`() {
        val e = TestEnv(connectors = connectors())
        pick(e, "trackclocks1", "Clocks - Remastered 2008", "Coldplay")
        pick(e, "trackyellow1", "Yellow", "Coldplay")
        pick(e, "trackfixyou1", "Fix You", "Coldplay")
        pick(e, "trackhidden1", "Hidden Song", "Coldplay", MatchStatus.HIDDEN)
        e.backend.notes.picked.ensureSong(e.backend.notes.picked.get("trackclocks1")!!)
        e.run {
            val dev = pairDevice(e)
            val started = McpJson.decodeFromString(FindAllStatus.serializer(), post(dev, "/api/notes/find-all", "{}").bodyAsText())
            assertTrue(started.running)
            assertEquals(3, started.total) // the hidden song is skipped
            runBlocking { e.backend.notes.findAll.awaitIdle() }
            val status = McpJson.decodeFromString(FindAllStatus.serializer(), getAuthed("/api/notes/find-all", dev.deviceToken).bodyAsText())
            assertFalse(status.running)
            assertEquals(FindAllStatus(false, 3, 3, 1, 1, 1, started.startedAtMs, e.now.get(), null), status)

            val picked = e.backend.notes.picked
            val clocksMatch = picked.get("trackclocks1")!!.match
            assertEquals(MatchStatus.FOUND_SAVED, clocksMatch.status)
            assertNotNull(clocksMatch.librarySongId)
            val song = e.backend.records.get(RecordType.LIBRARY_SONG, clocksMatch.librarySongId!!, LibrarySong.serializer())!!.stamped.value
            assertEquals("trackclocks1", song.spotifyTrackId)
            val file = e.backend.records.all(RecordType.SONG_FILE, SongFile.serializer()).single().stamped.value
            assertEquals(song.preferredFileId, file.id)
            assertTrue(file.matchScore!! >= 85)
            // The wishlist song now has notes.
            assertEquals(WishlistStatus.HAVE_NOTES, e.backend.records.get(RecordType.SONG, "trackclocks1", Song.serializer())!!.stamped.value.wishlistStatus)

            val yellow = picked.get("trackyellow1")!!.match
            assertEquals(MatchStatus.REVIEW, yellow.status)
            assertNotNull(yellow.bestResult)
            assertEquals(1, yellow.alternatives.size)
            assertEquals(MatchStatus.NOT_FOUND, picked.get("trackfixyou1")!!.match.status)
            assertEquals(MatchStatus.HIDDEN, picked.get("trackhidden1")!!.match.status)

            // Nothing left to do: a second run without force finds no songs.
            assertEquals(0, McpJson.decodeFromString(FindAllStatus.serializer(), post(dev, "/api/notes/find-all", "{}").bodyAsText()).total)

            // Review queue actions.
            fun act(id: String, body: String) = runBlocking {
                val res = post(dev, "/api/notes/matches/$id", body)
                assertEquals(res.bodyAsText(), HttpStatusCode.OK, res.status)
                McpJson.decodeFromString(SpotifyMatch.serializer(), res.bodyAsText())
            }
            val rejected = act("trackyellow1", """{"action":"REJECT"}""")
            assertEquals(MatchStatus.REVIEW, rejected.status)
            assertEquals(yellow.alternatives.single().id, rejected.bestResult!!.id)
            val confirmed = act("trackyellow1", """{"action":"CONFIRM"}""")
            assertEquals(MatchStatus.FOUND_SAVED, confirmed.status)
            assertEquals(2, e.backend.records.count(RecordType.LIBRARY_SONG))
            assertEquals(MatchStatus.HIDDEN, act("trackfixyou1", """{"action":"HIDE"}""").status)
            assertEquals(MatchStatus.NOT_FOUND, act("trackfixyou1", """{"action":"UNHIDE"}""").status)
            assertEquals(HttpStatusCode.NotFound, post(dev, "/api/notes/matches/unknowntrack1", """{"action":"HIDE"}""").status)
            assertEquals(HttpStatusCode.BadRequest, post(dev, "/api/notes/matches/trackfixyou1", """{"action":"CONFIRM"}""").status)

            // Search again re-runs one song in the background.
            val again = act("trackfixyou1", """{"action":"SEARCH_AGAIN"}""")
            assertEquals(MatchStatus.SEARCHING, again.status)
            runBlocking { e.backend.notes.findAll.awaitIdle() }
            assertEquals(MatchStatus.NOT_FOUND, picked.get("trackfixyou1")!!.match.status)
        }
    }

    @Test
    fun `sync carries the library, picks and find-all status both ways`() {
        val e = TestEnv(connectors = connectors())
        pick(e, "trackclocks1", "Clocks", "Coldplay")
        e.run {
            val dev = pairDevice(e)
            post(dev, "/api/notes/find-all", McpJson.encodeToString(FindAllRequest.serializer(), FindAllRequest(autoSaveThreshold = 80)))
            runBlocking { e.backend.notes.findAll.awaitIdle() }

            val pull = McpJson.decodeFromString(SyncPullResponse.serializer(), getAuthed("/api/sync/pull?since=0", dev.deviceToken).bodyAsText())
            val fn = pull.findNotes!!
            assertEquals(1, fn.songs.size); assertEquals(1, fn.files.size)
            assertEquals(MatchStatus.FOUND_SAVED, fn.picked.single().value.match.status)
            assertEquals(1, fn.findAll!!.saved)

            // Phone: a song of its own, a file, and hiding the picked song.
            val now = e.now.get() + 10_000
            val mine = LibrarySong("phone-song-1", "Für Elise", "Beethoven", addedAtMs = now)
            val myFile = SongFile("phone-file-1", "phone-song-1", NotesSource.USER_IMPORT, fileHash = "a".repeat(64), addedAtMs = now)
            val hide = SpotifyMatch("trackclocks1", MatchStatus.HIDDEN)
            val push = McpJson.decodeFromString(
                SyncPushResponse.serializer(),
                post(
                    dev, "/api/sync/push",
                    McpJson.encodeToString(
                        SyncPushRequest.serializer(),
                        SyncPushRequest(findNotes = FindNotesSyncPush(listOf(Stamped(mine, now)), listOf(Stamped(myFile, now)), listOf(Stamped(hide, now)))),
                    ),
                ).bodyAsText(),
            )
            assertEquals(3, push.accepted)
            val m = e.backend.notes.picked.get("trackclocks1")!!.match
            assertEquals(MatchStatus.HIDDEN, m.status)
            assertNotNull("server keeps its results when the phone sends none", m.bestResult)
            // An older edit loses.
            val stale = McpJson.decodeFromString(
                SyncPushResponse.serializer(),
                post(dev, "/api/sync/push", McpJson.encodeToString(SyncPushRequest.serializer(), SyncPushRequest(findNotes = FindNotesSyncPush(matches = listOf(Stamped(SpotifyMatch("trackclocks1"), now - 1)))))).bodyAsText(),
            )
            assertEquals(1, stale.stale)

            // The device's own writes don't come back; another device sees them.
            val again = McpJson.decodeFromString(SyncPullResponse.serializer(), getAuthed("/api/sync/pull?since=${pull.cursor}", dev.deviceToken).bodyAsText())
            assertTrue(again.findNotes!!.songs.isEmpty())
            val other = pairDevice(e, "Tablet")
            val tablet = McpJson.decodeFromString(SyncPullResponse.serializer(), getAuthed("/api/sync/pull?since=0", other.deviceToken).bodyAsText())
            assertEquals(setOf("phone-song-1", fn.songs.single().value.id), tablet.findNotes!!.songs.map { it.value.id }.toSet())
            assertEquals(MatchStatus.HIDDEN, tablet.findNotes!!.picked.single().value.match.status)
        }
    }

    @Test
    fun `mcp tools search, save and list`() {
        val e = TestEnv(connectors = connectors())
        pick(e, "trackyellow1", "Yellow", "Coldplay", MatchStatus.REVIEW)
        e.run {
            val t = oauthLogin()
            val search = callTool(t.access, "search_notes", """{"query":"Clocks","artist":"Coldplay"}""")["structuredContent"]!!.jsonObject
            val results = search["results"]!!.jsonArray
            assertEquals(1, results.size)
            val id = results[0].jsonObject["result_id"]!!.jsonPrimitive.content
            val saved = callTool(t.access, "save_notes", """{"result_id":"$id"}""")["structuredContent"]!!.jsonObject
            assertEquals("true", saved["saved"]!!.jsonPrimitive.content)
            val lib = callTool(t.access, "list_library", "{}")["structuredContent"]!!.jsonObject
            assertEquals(1, lib["count"]!!.jsonPrimitive.int)
            val picks = callTool(t.access, "list_spotify_picks", """{"status":"review"}""")["structuredContent"]!!.jsonObject
            assertEquals(1, picks["count"]!!.jsonPrimitive.int)
            assertEquals(0, callTool(t.access, "list_spotify_picks", """{"status":"FOUND_SAVED"}""")["structuredContent"]!!.jsonObject["count"]!!.jsonPrimitive.int)
            val st = callTool(t.access, "find_all_status", "{}")["structuredContent"]!!.jsonObject
            assertEquals("false", st["findAll"]!!.jsonObject["running"]!!.jsonPrimitive.content)
            val bad = callTool(t.access, "save_notes", """{"result_id":"nope"}""")
            assertEquals("true", bad["isError"]!!.jsonPrimitive.content)
            // Spotify isn't configured in this test: a clear tool error.
            val pl = callTool(t.access, "find_notes_for_playlist", """{"playlist_name":"Chill"}""")
            assertEquals("true", pl["isError"]!!.jsonPrimitive.content)
            assertNull(pl["structuredContent"])
        }
    }
}
