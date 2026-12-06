package app.keysagain.remote

import app.keysagain.model.Difficulty
import app.keysagain.model.MatchBreakdown
import app.keysagain.model.NotesSearchResult
import app.keysagain.model.NotesSource
import app.keysagain.model.TopRange
import app.keysagain.model.remote.NotesSearchEvent
import app.keysagain.remote.api.BackendException
import app.keysagain.remote.notes.NotesClient
import app.keysagain.remote.notes.NotesQuery
import app.keysagain.remote.notes.OkHttpNotesClient
import app.keysagain.remote.notes.parseEventLine
import app.keysagain.remote.settings.RemoteState
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class NotesClientTest {
    private val server = MockWebServer()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private lateinit var settings: InMemorySettings
    private lateinit var client: OkHttpNotesClient

    @Before fun start() {
        server.start()
        settings = InMemorySettings(RemoteState(server.url("/").toString().trimEnd('/'), "dev", "tok"))
        client = OkHttpNotesClient(OkHttpClient(), json, settings)
    }
    @After fun stop() = server.close()

    private fun result(id: String, score: Int) = NotesSearchResult(
        id = id, query = "clocks", source = NotesSource.BITMIDI, title = "Clocks", artist = "Coldplay", fileUrl = "https://bitmidi.com/$id.mid",
        durationSec = 240, trackCount = 5, matchScore = score, breakdown = MatchBreakdown(40, 20, 10, 15, 10), difficulty = Difficulty.MEDIUM, fileHash = "h$id",
    )

    private fun line(e: NotesSearchEvent) = json.encodeToString(NotesSearchEvent.serializer(), e)

    @Test fun `streams ndjson events, tolerating split lines, blanks and unknown types`() = runBlocking {
        val body = buildString {
            append(line(NotesSearchEvent.Result(result("a", 92)))).append('\n')
            append('\n')
            append("""{"type":"something_new","x":1}""").append('\n')
            append("not json at all\n")
            append(line(NotesSearchEvent.SourceDone(NotesSource.BITMIDI, 1))).append('\n')
            append(line(NotesSearchEvent.SourceDone(NotesSource.MIDIWORLD, 0, error = "timeout"))).append('\n')
            append(line(NotesSearchEvent.Merged("b", "a", NotesSource.FREEMIDI))).append('\n')
            // Last line has no trailing newline.
            append(line(NotesSearchEvent.Done(1, false, "https://musescore.com/sheetmusic?text=clocks")))
        }
        // 7 bytes per 5 ms: every JSON line arrives in many partial chunks.
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "application/x-ndjson").body(body).throttleBody(7, 5, TimeUnit.MILLISECONDS).build())

        val events = withTimeout(20_000) {
            client.search(NotesQuery("clocks", artist = "Coldplay", sources = setOf(NotesSource.BITMIDI, NotesSource.MIDIWORLD), difficulty = Difficulty.EASY)).toList()
        }
        assertEquals(5, events.size)
        assertEquals("a", (events[0] as NotesSearchEvent.Result).result.id)
        assertEquals("timeout", (events[2] as NotesSearchEvent.SourceDone).error)
        assertTrue(events.last() is NotesSearchEvent.Done)

        val req = server.takeRequest()
        assertEquals("/api/notes/search", req.url.encodedPath)
        assertEquals("clocks", req.url.queryParameter("q"))
        assertEquals("Coldplay", req.url.queryParameter("artist"))
        assertEquals("BITMIDI,MIDIWORLD", req.url.queryParameter("sources"))
        assertEquals("EASY", req.url.queryParameter("difficulty"))
        assertEquals("Bearer tok", req.headers["Authorization"])
    }

    @Test fun `cancelling the collector closes the call without waiting for the stream`() = runBlocking {
        val body = (1..40).joinToString("\n") { line(NotesSearchEvent.Result(result("r$it", 50))) }
        // ~40 lines at 64 bytes per 250 ms would take minutes to finish.
        server.enqueue(MockResponse.Builder().code(200).body(body).throttleBody(64, 250, TimeUnit.MILLISECONDS).build())
        val started = System.nanoTime()
        val first = withTimeout(15_000) { client.search(NotesQuery("x")).take(1).toList() }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals("r1", (first.single() as NotesSearchEvent.Result).result.id)
        assertTrue("took $elapsedMs ms", elapsedMs < 10_000)
    }

    @Test fun `http errors surface as BackendException with the api code`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(401).body("""{"code":"unauthorized","message":"Pair again"}""").build())
        val e = runCatching { client.search(NotesQuery("x")).toList() }.exceptionOrNull()
        assertTrue(e is BackendException)
        assertEquals(401, (e as BackendException).httpStatus)
        assertEquals("Pair again", e.message)
    }

    @Test fun `not paired fails fast`() = runBlocking {
        settings.update { RemoteState() }
        val e = runCatching { client.findAllStatus() }.exceptionOrNull() as BackendException
        assertEquals(NotesClient.NOT_PAIRED, e.code)
        val e2 = runCatching { client.search(NotesQuery("x")).toList() }.exceptionOrNull() as BackendException
        assertEquals(NotesClient.NOT_PAIRED, e2.code)
    }

    @Test fun `file download, upload and json endpoints`() = runBlocking {
        val bytes = byteArrayOf(0x4D, 0x54, 0x68, 0x64, 1, 2, 3)
        server.enqueue(MockResponse.Builder().code(200).body(okio.Buffer().write(bytes)).build())
        assertArrayEquals(bytes, client.libraryFile("abc123"))
        assertEquals("/api/notes/library/file/abc123", server.takeRequest().url.encodedPath)

        server.enqueue(MockResponse.Builder().code(204).build())
        client.uploadLibraryFile("abc123", bytes)
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertArrayEquals(bytes, put.body!!.toByteArray())

        server.enqueue(MockResponse.Builder().code(200).body("""{"running":true,"total":10,"done":3,"currentTitle":"Clocks"}""").build())
        val st = client.findAllStatus()
        assertEquals(3, st.done)
        assertNull(st.finishedAtMs)

        server.enqueue(MockResponse.Builder().code(200).body("[]").build())
        client.picked(TopRange.SHORT)
        assertEquals("SHORT", server.takeRequest().let { server.takeRequest() }.url.queryParameter("range"))
    }

    @Test fun `parseEventLine skips garbage`() {
        assertNull(parseEventLine(json, "   "))
        assertNull(parseEventLine(json, "{\"type\":\"result\"}"))
        assertTrue(parseEventLine(json, line(NotesSearchEvent.Done(0, true, "u"))) is NotesSearchEvent.Done)
    }
}
