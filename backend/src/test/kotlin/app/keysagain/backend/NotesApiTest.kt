package app.keysagain.backend

import app.keysagain.backend.FakeConnector.Companion.cand
import app.keysagain.backend.notes.NotesStore
import app.keysagain.backend.sync.RecordType
import app.keysagain.model.Difficulty
import app.keysagain.model.LibrarySong
import app.keysagain.model.NotesSource
import app.keysagain.model.SongFile
import app.keysagain.model.remote.NotesSearchEvent
import app.keysagain.model.remote.NotesSourceStatus
import app.keysagain.model.remote.NotesSourceToggle
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.utils.io.readUTF8Line
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotesApiTest {
    private val clocks = TestMidi.song(variant = 0)
    private val clocksOther = TestMidi.song(variant = 1)
    private val drumsOnly = TestMidi.song(program = 0).let { bytes ->
        // Re-channel everything to 9.
        val smf = app.keysagain.model.midi.SmfFile.parse(bytes)
        smf.copy(events = smf.events.map { it.copy(status = (it.status and 0xF0) or 9) }).toBytes()
    }

    private fun connectors(): List<FakeConnector> = listOf(
        FakeConnector(
            NotesSource.MUTOPIA,
            listings = mapOf("clocks" to listOf(cand(NotesSource.MUTOPIA, "Clocks", "Coldplay", "https://m/clocks.mid"))),
            files = mapOf("https://m/clocks.mid" to clocks),
        ),
        FakeConnector(
            NotesSource.BITMIDI,
            listings = mapOf(
                "clocks" to listOf(
                    cand(NotesSource.BITMIDI, "coldplay-clocks", null, "https://b/1.mid", 0),
                    cand(NotesSource.BITMIDI, "Clocks drums", null, "https://b/2.mid", 1),
                    cand(NotesSource.BITMIDI, "Clocks v2", "Coldplay", "https://b/3.mid", 2),
                ),
            ),
            files = mapOf("https://b/1.mid" to clocks, "https://b/2.mid" to drumsOnly, "https://b/3.mid" to clocksOther),
        ),
        FakeConnector(NotesSource.FREEMIDI, fail = "FreeMidi's search page layout changed"),
    )

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.search(token: String, query: String): List<NotesSearchEvent> {
        val res = getAuthed("/api/notes/search?$query", token)
        assertEquals(res.bodyAsText(), HttpStatusCode.OK, res.status)
        assertTrue(res.headers[HttpHeaders.ContentType]!!.startsWith("application/x-ndjson"))
        return parseEvents(res.bodyAsText())
    }

    @Test
    fun `search streams results, merges identical files and fails only the broken source`() {
        val cs = connectors()
        val e = TestEnv(connectors = cs)
        e.run {
            val dev = pairDevice(e)
            val events = search(dev.deviceToken, "q=Clocks&artist=Coldplay&durationMs=200000")
            val done = events.last() as NotesSearchEvent.Done
            assertTrue(done.museScoreSearchUrl.startsWith("https://musescore.com/sheetmusic?text=Clocks"))
            assertFalse(done.fromCache)
            // Identical bytes on Mutopia and BitMidi merge into one result; the drums-only file fails the quality checks.
            assertEquals(2, done.total)
            val merged = events.filterIsInstance<NotesSearchEvent.Merged>().single()
            val results = events.filterIsInstance<NotesSearchEvent.Result>().map { it.result }
            assertTrue(results.any { it.id == merged.intoId })
            val winner = results.last { it.id == merged.intoId }
            assertEquals(NotesSearchEvent.Merged(merged.removedId, winner.id, merged.source), merged)
            // The stored copy of the surviving result knows the other source.
            assertTrue(merged.source in e.backend.notes.store.result(winner.id)!!.first.alsoOn + winner.alsoOn)
            val freemidi = events.filterIsInstance<NotesSearchEvent.SourceDone>().single { it.source == NotesSource.FREEMIDI }
            assertEquals("FreeMidi's search page layout changed", freemidi.error)
            val others = events.filterIsInstance<NotesSearchEvent.SourceDone>().filter { it.source != NotesSource.FREEMIDI }
            assertTrue(others.all { it.error == null })
            // The best result is a near-perfect match.
            val best = results.maxBy { it.matchScore }
            assertTrue("${best.breakdown}", best.matchScore >= 85)
            assertEquals(Difficulty.MEDIUM, best.difficulty) // chords of four notes every other beat
            assertEquals(NotesStore.sha256(clocks), best.fileHash)
            // Every SourceDone comes before Done.
            assertTrue(events.indexOfLast { it is NotesSearchEvent.SourceDone } < events.indexOf(done))

            // Second search: listing and files come from the 30-day cache.
            val again = search(dev.deviceToken, "q=Clocks&artist=Coldplay&durationMs=200000")
            assertTrue((again.last() as NotesSearchEvent.Done).fromCache)
            assertEquals(1, cs[0].searches.get()); assertEquals(1, cs[1].searches.get())
            assertEquals(1, cs[0].downloads.get()); assertEquals(3, cs[1].downloads.get())

            // The file endpoint serves the cached bytes.
            val file = getAuthed("/api/notes/file/${best.id}", dev.deviceToken)
            assertEquals(HttpStatusCode.OK, file.status)
            assertEquals("audio/midi", file.headers[HttpHeaders.ContentType])
            assertArrayEquals(clocks, file.readRawBytes())
            assertEquals(HttpStatusCode.NotFound, getAuthed("/api/notes/file/nope", dev.deviceToken).status)
        }
    }

    @Test
    fun `results stream as each source answers`() {
        val cs = connectors()
        val slow = CompletableDeferred<Unit>()
        cs[1].gate = slow
        val e = TestEnv(connectors = cs)
        e.run {
            val dev = pairDevice(e)
            client.prepareGet("/api/notes/search?q=Clocks&artist=Coldplay&sources=MUTOPIA,BITMIDI") {
                header(HttpHeaders.Authorization, "Bearer ${dev.deviceToken}")
            }.execute { res ->
                val ch = res.bodyAsChannel()
                val first = withTimeout(10_000) { ch.readUTF8Line() }!!
                val second = withTimeout(10_000) { ch.readUTF8Line() }!!
                // Mutopia answered while BitMidi is still held back.
                assertTrue(first, notesJson.decodeFromString(NotesSearchEvent.serializer(), first) is NotesSearchEvent.Result)
                assertEquals(NotesSearchEvent.SourceDone(NotesSource.MUTOPIA, 1, null), notesJson.decodeFromString(NotesSearchEvent.serializer(), second))
                slow.complete(Unit)
                val rest = buildList { while (true) add(withTimeout(10_000) { ch.readUTF8Line() } ?: break) }
                val events = parseEvents(rest.joinToString("\n"))
                assertTrue(events.last() is NotesSearchEvent.Done)
                assertTrue(events.any { it is NotesSearchEvent.SourceDone && it.source == NotesSource.BITMIDI })
                assertTrue(events.none { it is NotesSearchEvent.SourceDone && it.source == NotesSource.FREEMIDI })
            }
        }
    }

    @Test
    fun `filters and switched-off sources`() {
        val e = TestEnv(connectors = connectors()) { req ->
            // robots.txt for the fake sources: everything allowed.
            respond("User-agent: *\nDisallow:\n", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/plain"))
        }
        e.run {
            val dev = pairDevice(e)
            val put = client.put("/api/notes/sources") {
                header(HttpHeaders.Authorization, "Bearer ${dev.deviceToken}")
                contentType(ContentType.Application.Json)
                setBody(McpJson.encodeToString(ListSerializer(NotesSourceToggle.serializer()), listOf(NotesSourceToggle(NotesSource.BITMIDI, false, 3))))
            }
            assertEquals(HttpStatusCode.OK, put.status)
            val statuses = McpJson.decodeFromString(ListSerializer(NotesSourceStatus.serializer()), getAuthed("/api/notes/sources", dev.deviceToken).bodyAsText())
            assertEquals(6, statuses.size)
            val bit = statuses.single { it.source == NotesSource.BITMIDI }
            assertFalse(bit.enabled); assertEquals(3, bit.weight)
            // Sources with a connector here read their (allow-all) robots.txt; the others have no connector in this test.
            assertTrue(statuses.filter { it.source in setOf(NotesSource.MUTOPIA, NotesSource.BITMIDI, NotesSource.FREEMIDI) }.all { it.robotsAllowed })
            assertFalse(statuses.single { it.source == NotesSource.VGMUSIC }.robotsAllowed)
            assertEquals(10, statuses.single { it.source == NotesSource.MUTOPIA }.weight)

            val events = search(dev.deviceToken, "q=Clocks&artist=Coldplay")
            assertEquals("Switched off in settings", events.filterIsInstance<NotesSearchEvent.SourceDone>().single { it.source == NotesSource.BITMIDI }.error)
            assertEquals(1, (events.last() as NotesSearchEvent.Done).total)

            assertEquals(0, (search(dev.deviceToken, "q=Clocks&difficulty=HARD").last() as NotesSearchEvent.Done).total)
            assertEquals(1, (search(dev.deviceToken, "q=Clocks&pianoOnly=true").last() as NotesSearchEvent.Done).total)
            // A keyboard too small for the file hides it.
            assertEquals(0, (search(dev.deviceToken, "q=Clocks&low=60&high=66").last() as NotesSearchEvent.Done).total)

            assertEquals(HttpStatusCode.BadRequest, getAuthed("/api/notes/search?q=", dev.deviceToken).status)
            assertEquals(HttpStatusCode.BadRequest, getAuthed("/api/notes/search?q=x&sources=NAPSTER", dev.deviceToken).status)
            assertEquals(HttpStatusCode.BadRequest, getAuthed("/api/notes/search?q=x&low=90&high=40", dev.deviceToken).status)
            // MuseScore is link-out only and can't be switched on.
            val ms = client.put("/api/notes/sources") {
                header(HttpHeaders.Authorization, "Bearer ${dev.deviceToken}")
                contentType(ContentType.Application.Json)
                setBody("""[{"source":"MUSESCORE","enabled":true}]""")
            }
            assertEquals(HttpStatusCode.BadRequest, ms.status)
        }
    }

    @Test
    fun `library file backup verifies the hash`() {
        val e = TestEnv()
        e.run {
            val dev = pairDevice(e)
            val hash = NotesStore.sha256(clocks)
            val wrong = client.put("/api/notes/library/file/${NotesStore.sha256(clocksOther)}") {
                header(HttpHeaders.Authorization, "Bearer ${dev.deviceToken}"); setBody(clocks)
            }
            assertEquals(HttpStatusCode.BadRequest, wrong.status)
            assertEquals(HttpStatusCode.NotFound, getAuthed("/api/notes/library/file/$hash", dev.deviceToken).status)
            val ok = client.put("/api/notes/library/file/$hash") { header(HttpHeaders.Authorization, "Bearer ${dev.deviceToken}"); setBody(clocks) }
            assertEquals(HttpStatusCode.NoContent, ok.status)
            assertTrue(e.backend.notes.store.isPinned(hash))
            assertArrayEquals(clocks, getAuthed("/api/notes/library/file/$hash", dev.deviceToken).readRawBytes())
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/notes/library/file/$hash").status)
        }
    }

    @Test
    fun `cache purge keeps pinned library files`() {
        val e = TestEnv()
        val store = e.backend.notes.store
        val cached = store.putBlob(clocks, pinned = false)
        val pinned = store.putBlob(clocksOther, pinned = true)
        e.now.addAndGet(NotesStore.TTL_MS + 1)
        assertEquals(1, store.purgeExpired())
        assertEquals(null, store.blob(cached))
        assertNotNull(store.blob(pinned))
    }

    @Test
    fun `saving a result writes library records`() {
        val e = TestEnv(connectors = connectors())
        e.run {
            val dev = pairDevice(e)
            val best = search(dev.deviceToken, "q=Clocks&artist=Coldplay").filterIsInstance<NotesSearchEvent.Result>().first().result
            val saved = e.backend.notes.library.save(best, "Clocks", "Coldplay", "track000001")
            val again = e.backend.notes.library.save(best, "Clocks", "Coldplay", "track000001")
            assertFalse(again.created)
            assertEquals(saved.file.id, again.file.id)
            val songs = e.backend.records.all(RecordType.LIBRARY_SONG, LibrarySong.serializer()).map { it.stamped.value }
            val files = e.backend.records.all(RecordType.SONG_FILE, SongFile.serializer()).map { it.stamped.value }
            assertEquals(1, songs.size); assertEquals(1, files.size)
            assertEquals(files.single().id, songs.single().preferredFileId)
            assertEquals(listOf(1), files.single().pianoTracks)
            assertTrue(e.backend.notes.store.isPinned(best.fileHash))
        }
    }
}
