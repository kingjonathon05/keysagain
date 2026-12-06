package app.keysagain.remote

import app.keysagain.model.LlmMessage
import app.keysagain.model.remote.LlmCompleteRequest
import app.keysagain.model.remote.PairRequest
import app.keysagain.remote.api.BackendException
import app.keysagain.remote.api.Endpoint
import app.keysagain.remote.api.OkHttpBackendApi
import app.keysagain.remote.settings.RemoteState
import app.keysagain.remote.settings.normalizeBackendUrl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BackendApiTest {
    private val server = MockWebServer()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private val api = OkHttpBackendApi(OkHttpClient(), json)
    private lateinit var base: String

    @Before fun start() { server.start(); base = server.url("/").toString().trimEnd('/') }
    @After fun stop() = server.close()

    private fun respond(code: Int, body: String) =
        server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

    @Test
    fun `pair posts the code and returns the device token`() = runTest {
        respond(200, """{"deviceId":"dev_1","deviceToken":"kad_x","serverName":"Keys Again backend","extra":"ignored"}""")
        val res = api.pair(base, PairRequest("ABCD-EFGH", "Galaxy S26"))
        assertEquals("kad_x", res.deviceToken)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/pair", req.url.encodedPath)
        assertTrue(req.body!!.utf8().contains("\"code\":\"ABCD-EFGH\""))
        assertNull(req.headers["Authorization"])
    }

    @Test
    fun `llm complete sends the bearer token and parses the reply`() = runTest {
        respond(200, """{"text":"Slow down in bar 9.","model":"claude-sonnet-5-5","inputTokens":10,"outputTokens":5}""")
        val res = api.complete(Endpoint(base, "kad_tok"), LlmCompleteRequest("sys", listOf(LlmMessage("user", "hi")), 300))
        assertEquals("Slow down in bar 9.", res.text)
        val req = server.takeRequest()
        assertEquals("Bearer kad_tok", req.headers["Authorization"])
        assertTrue(req.body!!.utf8().contains("\"maxTokens\":300"))
    }

    @Test
    fun `errors carry the backend code and transient flag`() = runTest {
        respond(429, """{"code":"daily_cap_reached","message":"Today's AI budget is used up"}""")
        val cap = runCatching { api.complete(Endpoint(base, "t"), LlmCompleteRequest("s", listOf(LlmMessage("user", "x")))) }.exceptionOrNull() as BackendException
        assertEquals("daily_cap_reached", cap.code)
        assertFalse(cap.isTransient)

        respond(401, "")
        val unauth = runCatching { api.status(Endpoint(base, "t")) }.exceptionOrNull() as BackendException
        assertTrue(unauth.isUnauthorized)

        respond(503, """{"code":"upstream_error","message":"busy"}""")
        assertTrue((runCatching { api.status(Endpoint(base, "t")) }.exceptionOrNull() as BackendException).isTransient)
    }

    @Test
    fun `network failure is a transient BackendException`() = runTest {
        server.close()
        val e = runCatching { api.status(Endpoint(base, "t")) }.exceptionOrNull() as BackendException
        assertEquals(0, e.httpStatus)
        assertTrue(e.isTransient)
    }

    @Test
    fun `pull passes the cursor`() = runTest {
        respond(200, """{"cursor":42,"serverTimeMs":1}""")
        assertEquals(42, api.pull(Endpoint(base, "t"), 17).cursor)
        assertEquals("17", server.takeRequest().url.queryParameter("since"))
    }

    @Test
    fun `backend url normalisation`() {
        assertEquals("https://keys.example.com", normalizeBackendUrl(" keys.example.com/ "))
        assertEquals("https://keys.example.com", normalizeBackendUrl("https://keys.example.com/mcp"))
        assertEquals("http://localhost:8787", normalizeBackendUrl("http://localhost:8787/admin"))
        assertNull(normalizeBackendUrl("ftp://x"))
        assertNull(normalizeBackendUrl(""))
    }

    @Test
    fun `remote coach llm is configured only when paired`() = runTest {
        val settings = InMemorySettings()
        val llm = RemoteCoachLlm(api, settings, backgroundScope)
        assertFalse(llm.isConfigured.first { !it })
        assertTrue(runCatching { llm.complete("s", listOf(LlmMessage("user", "x"))) }.exceptionOrNull() is BackendException)
        settings.update { RemoteState(backendUrl = base, deviceId = "d", deviceToken = "kad") }
        assertTrue(llm.isConfigured.first { it })
        respond(200, """{"text":"ok","model":"m","inputTokens":1,"outputTokens":1}""")
        assertEquals("ok", llm.complete("s", listOf(LlmMessage("user", "x"))))
    }
}
