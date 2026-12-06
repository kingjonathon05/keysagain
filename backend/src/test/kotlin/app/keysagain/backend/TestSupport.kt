package app.keysagain.backend

import app.keysagain.backend.notes.NotesConnector
import app.keysagain.model.remote.PairRequest
import app.keysagain.model.remote.PairResponse
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.forms.submitForm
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
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.security.MessageDigest
import java.time.ZoneOffset
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

const val ADMIN_PW = "correct horse battery staple"
const val BASE = "https://keys.example.test"

/** A backend wired with a temp database, a controllable clock and a fake outbound HTTP engine. */
class TestEnv(
    configure: (BackendConfig) -> BackendConfig = { it },
    connectors: List<NotesConnector>? = emptyList(),
    val handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { error("Unexpected outbound call to ${it.url}") },
) {
    val now = AtomicLong(1_765_000_000_000L) // 2025-12-06
    val outbound = mutableListOf<HttpRequestData>()
    val dir = Files.createTempDirectory("ka-backend-test")
    val config = configure(
        BackendConfig(
            publicBaseUrl = BASE,
            dataDir = dir,
            adminPassword = ADMIN_PW,
            oauthSigningKey = "test-signing-key-that-is-long-enough-0123456789",
            timeZone = ZoneOffset.UTC,
            notesPoliteDelayMs = 0,
            notesBackgroundJobs = false,
        ),
    )
    val db = Db(dir.resolve("test.db"))
    val http = HttpClient(MockEngine { req -> outbound += req; handler(req) }) { expectSuccess = false }
    val backend = Backend(config, db, http, clock = { now.get() }, notesConnectors = connectors).also {
        // BitMidi is off by default in production (robots.txt blocks its files); tests exercise it switched on.
        it.notes.store.setSource(app.keysagain.model.NotesSource.BITMIDI, true, null)
    }

    fun run(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { keysAgainModule(backend) }
        block()
    }
}

fun ApplicationTestBuilder.noRedirectClient() = createClient { followRedirects = false }

suspend fun ApplicationTestBuilder.pairDevice(env: TestEnv, name: String = "Test phone"): PairResponse {
    val code = env.backend.auth.newPairCode()
    val res = client.post("/api/pair") {
        contentType(ContentType.Application.Json)
        setBody(McpJson.encodeToString(PairRequest.serializer(), PairRequest(code, name)))
    }
    check(res.status == HttpStatusCode.OK) { "pair failed: ${res.status} ${res.bodyAsText()}" }
    return McpJson.decodeFromString(PairResponse.serializer(), res.bodyAsText())
}

fun pkce(): Pair<String, String> {
    val verifier = Secrets.token(48)
    val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
    return verifier to challenge
}

data class OAuthTokens(val clientId: String, val access: String, val refresh: String)

/** Runs register -> authorize (owner login) -> token, as an MCP client would. */
suspend fun ApplicationTestBuilder.oauthLogin(clientName: String = "Claude", redirect: String = "https://claude.ai/api/mcp/auth_callback"): OAuthTokens {
    val reg = client.post("/oauth/register") {
        contentType(ContentType.Application.Json)
        setBody("""{"client_name":"$clientName","redirect_uris":["$redirect"],"token_endpoint_auth_method":"none","grant_types":["authorization_code","refresh_token"]}""")
    }
    check(reg.status == HttpStatusCode.Created) { reg.bodyAsText() }
    val clientId = McpJson.parseToJsonElement(reg.bodyAsText()).jsonObject["client_id"]!!.jsonPrimitive.content
    val (verifier, challenge) = pkce()
    val nr = noRedirectClient()
    val auth = nr.submitForm(
        "/oauth/authorize",
        parameters {
            append("client_id", clientId); append("redirect_uri", redirect); append("response_type", "code")
            append("code_challenge", challenge); append("code_challenge_method", "S256"); append("state", "xyz")
            append("password", ADMIN_PW); append("action", "allow"); append("resource", "$BASE/mcp")
        },
    )
    check(auth.status == HttpStatusCode.Found) { "authorize: ${auth.status} ${auth.bodyAsText()}" }
    val code = Url(auth.headers[HttpHeaders.Location]!!).parameters["code"]!!
    val tok = client.submitForm(
        "/oauth/token",
        parameters {
            append("grant_type", "authorization_code"); append("code", code); append("redirect_uri", redirect)
            append("client_id", clientId); append("code_verifier", verifier)
        },
    )
    check(tok.status == HttpStatusCode.OK) { tok.bodyAsText() }
    val o = McpJson.parseToJsonElement(tok.bodyAsText()).jsonObject
    return OAuthTokens(clientId, o["access_token"]!!.jsonPrimitive.content, o["refresh_token"]!!.jsonPrimitive.content)
}

/** One JSON-RPC call to /mcp. */
suspend fun ApplicationTestBuilder.mcp(token: String?, method: String, params: String = "{}", id: Int = 1): Pair<HttpStatusCode, String> {
    val res = client.post("/mcp") {
        token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
        header(HttpHeaders.Accept, "application/json, text/event-stream")
        header("MCP-Protocol-Version", "2025-11-25")
        contentType(ContentType.Application.Json)
        setBody("""{"jsonrpc":"2.0","id":$id,"method":"$method","params":$params}""")
    }
    return res.status to res.bodyAsText()
}

suspend fun ApplicationTestBuilder.callTool(token: String, name: String, args: String): JsonObject {
    val (status, body) = mcp(token, "tools/call", """{"name":"$name","arguments":$args}""")
    check(status == HttpStatusCode.OK) { "$status $body" }
    return McpJson.parseToJsonElement(body).jsonObject["result"]!!.jsonObject
}

suspend fun ApplicationTestBuilder.getAuthed(path: String, token: String) = client.get(path) { header(HttpHeaders.Authorization, "Bearer $token") }
