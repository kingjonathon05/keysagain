package app.keysagain.backend

import app.keysagain.model.LlmMessage
import app.keysagain.model.remote.ApiError
import app.keysagain.model.remote.LlmCompleteRequest
import app.keysagain.model.remote.LlmCompleteResponse
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmProxyTest {
    private val ok = """{"id":"msg_1","type":"message","role":"assistant","model":"claude-sonnet-5-5",
        "content":[{"type":"thinking","thinking":""},{"type":"text","text":"Play the C major scale "},{"type":"text","text":"slowly."}],
        "stop_reason":"end_turn","usage":{"input_tokens":1200,"output_tokens":300}}"""

    private fun env(configure: (BackendConfig) -> BackendConfig = { it.copy(anthropicApiKey = "sk-test") }, status: HttpStatusCode = HttpStatusCode.OK, body: String = ok) =
        TestEnv(configure) { respond(body, status, headersOf(HttpHeaders.ContentType, "application/json")) }

    private val req = LlmCompleteRequest("You are a piano coach.", listOf(LlmMessage("user", "What should I practise?")), maxTokens = 500)

    private suspend fun io.ktor.server.testing.ApplicationTestBuilder.complete(token: String?, r: LlmCompleteRequest = req) =
        client.post("/api/llm/complete") {
            token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
            contentType(ContentType.Application.Json)
            setBody(McpJson.encodeToString(LlmCompleteRequest.serializer(), r))
        }

    @Test
    fun `forwards to the Messages API with the server key and returns the text`() {
        val e = env()
        e.run {
            val dev = pairDevice(e)
            val res = complete(dev.deviceToken)
            assertEquals(res.bodyAsText(), HttpStatusCode.OK, res.status)
            val out = McpJson.decodeFromString(LlmCompleteResponse.serializer(), res.bodyAsText())
            assertEquals("Play the C major scale slowly.", out.text)
            assertEquals(1200, out.inputTokens)

            val sent: HttpRequestData = e.outbound.single()
            assertEquals("https://api.anthropic.com/v1/messages", sent.url.toString())
            assertEquals("sk-test", sent.headers["x-api-key"])
            assertEquals("2026-10-21", sent.headers["anthropic-version"])
            val body = McpJson.parseToJsonElement((sent.body as TextContent).text).jsonObject
            assertEquals("claude-sonnet-5-5", body["model"]!!.jsonPrimitive.content)
            assertEquals(500, body["max_tokens"]!!.jsonPrimitive.content.toInt())
            assertEquals("You are a piano coach.", body["system"]!!.jsonPrimitive.content)
            assertEquals("user", body["messages"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)
            assertTrue("temperature must not be sent on API 2026-10-21", "temperature" !in body)

            val usage = e.backend.llm.usageToday()
            assertEquals(1, usage.requests)
            assertEquals(1500, usage.totalTokens)
            assertEquals(1200 / 1e6 * 2.0 + 300 / 1e6 * 10.0, usage.costUsd, 1e-9)
        }
    }

    @Test
    fun `requires a paired device`() = env().run {
        assertEquals(HttpStatusCode.Unauthorized, complete(null).status)
        assertEquals(HttpStatusCode.Unauthorized, complete("kad_bogus").status)
    }

    @Test
    fun `daily token cap stops further calls`() {
        val e = env({ it.copy(anthropicApiKey = "sk-test", llmDailyTokenCap = 1000) })
        e.run {
            val dev = pairDevice(e)
            assertEquals(HttpStatusCode.OK, complete(dev.deviceToken).status) // 1500 tokens: now over the cap
            val second = complete(dev.deviceToken)
            assertEquals(HttpStatusCode.TooManyRequests, second.status)
            assertEquals("daily_cap_reached", McpJson.decodeFromString(ApiError.serializer(), second.bodyAsText()).code)
            assertEquals(1, e.outbound.size)
            // A new day resets it.
            e.now.addAndGet(86_400_000L)
            assertEquals(HttpStatusCode.OK, complete(dev.deviceToken).status)
        }
    }

    @Test
    fun `not configured, bad input, upstream errors and refusals map to clear errors`() {
        env({ it }).let { e ->
            e.run { assertEquals(HttpStatusCode.ServiceUnavailable, complete(pairDevice(e).deviceToken).status) }
        }
        env().let { e ->
            e.run {
                val t = pairDevice(e).deviceToken
                val prefill = req.copy(messages = req.messages + LlmMessage("assistant", "Sure"))
                assertEquals(HttpStatusCode.BadRequest, complete(t, prefill).status)
                assertEquals(0, e.outbound.size)
            }
        }
        env(status = HttpStatusCode.BadRequest, body = """{"type":"error","error":{"type":"invalid_request_error","message":"bad"}}""").let { e ->
            e.run { assertEquals(HttpStatusCode.BadGateway, complete(pairDevice(e).deviceToken).status) }
        }
        env(body = ok.replace("end_turn", "refusal")).let { e ->
            e.run {
                val res = complete(pairDevice(e).deviceToken)
                assertEquals(HttpStatusCode.UnprocessableEntity, res.status)
                assertEquals("refused", McpJson.decodeFromString(ApiError.serializer(), res.bodyAsText()).code)
            }
        }
    }

    @Test
    fun `overloaded upstream is retried once`() {
        var calls = 0
        val e = TestEnv({ it.copy(anthropicApiKey = "sk-test") }) {
            calls++
            if (calls == 1) respond("""{"type":"error","error":{"type":"overloaded_error","message":"busy"}}""", HttpStatusCode.fromValue(529), headersOf(HttpHeaders.ContentType, "application/json"))
            else respond(ok, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        e.run { assertEquals(HttpStatusCode.OK, complete(pairDevice(e).deviceToken).status) }
        assertEquals(2, calls)
    }
}
