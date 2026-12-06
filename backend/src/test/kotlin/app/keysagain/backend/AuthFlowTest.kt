package app.keysagain.backend

import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.parameters
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthFlowTest {

    @Test
    fun `metadata documents point at this server`() = TestEnv().run {
        val pr = McpJson.parseToJsonElement(client.get("/.well-known/oauth-protected-resource/mcp").bodyAsText()).jsonObject
        assertEquals("$BASE/mcp", pr["resource"]!!.jsonPrimitive.content)
        val asm = McpJson.parseToJsonElement(client.get("/.well-known/oauth-authorization-server").bodyAsText()).jsonObject
        assertEquals(BASE, asm["issuer"]!!.jsonPrimitive.content)
        assertEquals("$BASE/oauth/token", asm["token_endpoint"]!!.jsonPrimitive.content)
        assertEquals("$BASE/oauth/register", asm["registration_endpoint"]!!.jsonPrimitive.content)
        assertTrue(asm["code_challenge_methods_supported"].toString().contains("S256"))
    }

    @Test
    fun `mcp without a token gets 401 pointing at resource metadata`() = TestEnv().run {
        val (status, _) = mcp(null, "tools/list")
        assertEquals(HttpStatusCode.Unauthorized, status)
        val res = client.post("/mcp") { contentType(ContentType.Application.Json); setBody("{}") }
        assertTrue(res.headers[HttpHeaders.WWWAuthenticate]!!.contains("resource_metadata=\"$BASE/.well-known/oauth-protected-resource/mcp\""))
    }

    @Test
    fun `full authorization code + PKCE flow yields a token that works on mcp`() = TestEnv().run {
        val t = oauthLogin()
        val (status, body) = mcp(t.access, "tools/list")
        assertEquals(body, HttpStatusCode.OK, status)
        assertTrue(body.contains("get_practice_summary"))
    }

    @Test
    fun `refresh rotates and a reused refresh token revokes the client's tokens`() = TestEnv().run {
        val t = oauthLogin()
        val r1 = client.submitForm("/oauth/token", parameters { append("grant_type", "refresh_token"); append("refresh_token", t.refresh); append("client_id", t.clientId) })
        assertEquals(HttpStatusCode.OK, r1.status)
        val newRefresh = McpJson.parseToJsonElement(r1.bodyAsText()).jsonObject["refresh_token"]!!.jsonPrimitive.content
        assertNotEquals(t.refresh, newRefresh)
        // Replay the old one: rejected, and the rotated one dies with it.
        val replay = client.submitForm("/oauth/token", parameters { append("grant_type", "refresh_token"); append("refresh_token", t.refresh); append("client_id", t.clientId) })
        assertEquals(HttpStatusCode.BadRequest, replay.status)
        val after = client.submitForm("/oauth/token", parameters { append("grant_type", "refresh_token"); append("refresh_token", newRefresh); append("client_id", t.clientId) })
        assertEquals(HttpStatusCode.BadRequest, after.status)
    }

    @Test
    fun `wrong verifier, wrong password and unregistered redirect are refused`() = TestEnv().run {
        val reg = client.post("/oauth/register") {
            contentType(ContentType.Application.Json)
            setBody("""{"client_name":"Hermes","redirect_uris":["http://localhost:9999/cb"]}""")
        }
        val clientId = McpJson.parseToJsonElement(reg.bodyAsText()).jsonObject["client_id"]!!.jsonPrimitive.content
        val (_, challenge) = pkce()
        val nr = noRedirectClient()
        val base = parameters {
            append("client_id", clientId); append("redirect_uri", "http://localhost:9999/cb"); append("response_type", "code")
            append("code_challenge", challenge); append("code_challenge_method", "S256")
        }
        val wrongPw = nr.submitForm("/oauth/authorize", parameters { appendAll(base); append("password", "nope") })
        assertEquals(HttpStatusCode.Unauthorized, wrongPw.status)

        val badRedirect = nr.get("/oauth/authorize?client_id=$clientId&redirect_uri=https://evil.example/cb&response_type=code&code_challenge=$challenge&code_challenge_method=S256")
        assertEquals(HttpStatusCode.BadRequest, badRedirect.status)

        val ok = nr.submitForm("/oauth/authorize", parameters { appendAll(base); append("password", ADMIN_PW) })
        assertEquals(HttpStatusCode.Found, ok.status)
        val code = Url(ok.headers[HttpHeaders.Location]!!).parameters["code"]!!
        val (otherVerifier, _) = pkce()
        val tok = client.submitForm("/oauth/token", parameters {
            append("grant_type", "authorization_code"); append("code", code); append("client_id", clientId); append("code_verifier", otherVerifier)
        })
        assertEquals(HttpStatusCode.BadRequest, tok.status)
        assertTrue(tok.bodyAsText().contains("invalid_grant"))
    }

    @Test
    fun `login locks out after repeated failures`() {
        val auth = TestEnv().backend.auth
        repeat(5) { assertFalse(auth.checkPassword("wrong", "1.2.3.4")) }
        try {
            auth.checkPassword(ADMIN_PW, "1.2.3.4")
            error("expected lockout")
        } catch (e: app.keysagain.backend.auth.OAuthException) {
            assertEquals(429, e.status)
        }
    }

    @Test
    fun `revoked client's access token stops working`() {
        val env = TestEnv()
        env.run {
            val t = oauthLogin()
            env.backend.auth.revokeClient(t.clientId)
            assertEquals(HttpStatusCode.Unauthorized, mcp(t.access, "tools/list").first)
        }
    }

    @Test
    fun `access tokens expire`() {
        val env = TestEnv()
        env.run {
            val t = oauthLogin()
            env.now.addAndGet(2 * 3600_000L)
            assertEquals(HttpStatusCode.Unauthorized, mcp(t.access, "tools/list").first)
        }
    }

    @Test
    fun `redirect uri rules`() {
        val ok = listOf("https://claude.ai/api/mcp/auth_callback", "http://localhost:3000/cb", "http://127.0.0.1:8080/x", "com.example.app:/oauth")
        ok.forEach { app.keysagain.backend.auth.AuthService.validateRedirectUri(it) }
        listOf("http://evil.example/cb", "javascript:alert(1)", "https://a.example/cb#frag").forEach {
            try {
                app.keysagain.backend.auth.AuthService.validateRedirectUri(it); error("accepted $it")
            } catch (_: app.keysagain.backend.auth.OAuthException) {
            }
        }
    }
}
