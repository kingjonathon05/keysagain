package app.keysagain.backend.auth

import app.keysagain.backend.BackendConfig
import app.keysagain.backend.web.clientIp
import app.keysagain.backend.web.esc
import app.keysagain.backend.web.page
import app.keysagain.backend.web.respondHtml
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.URLBuilder
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.http.ContentType
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Base64

/** OAuth 2.1 metadata, dynamic client registration, authorize (owner login), token and revoke endpoints. */
fun Route.oauthRoutes(config: BackendConfig, auth: AuthService) {
    val base = config.publicBaseUrl

    val protectedResource = buildJsonObject {
        put("resource", config.mcpResource)
        put("authorization_servers", buildJsonArray { add(JsonPrimitive(config.issuer)) })
        put("scopes_supported", buildJsonArray { add(JsonPrimitive(AuthService.SCOPE)) })
        put("bearer_methods_supported", buildJsonArray { add(JsonPrimitive("header")) })
        put("resource_name", "Keys Again practice data")
    }
    get("/.well-known/oauth-protected-resource") { call.respondJson(protectedResource) }
    get("/.well-known/oauth-protected-resource/mcp") { call.respondJson(protectedResource) }

    val asMetadata = buildJsonObject {
        put("issuer", config.issuer)
        put("authorization_endpoint", "$base/oauth/authorize")
        put("token_endpoint", "$base/oauth/token")
        put("registration_endpoint", "$base/oauth/register")
        put("revocation_endpoint", "$base/oauth/revoke")
        put("response_types_supported", strings("code"))
        put("response_modes_supported", strings("query"))
        put("grant_types_supported", strings("authorization_code", "refresh_token"))
        put("code_challenge_methods_supported", strings("S256"))
        put("token_endpoint_auth_methods_supported", strings(*AuthService.SUPPORTED_AUTH_METHODS.toTypedArray()))
        put("revocation_endpoint_auth_methods_supported", strings(*AuthService.SUPPORTED_AUTH_METHODS.toTypedArray()))
        put("scopes_supported", strings(AuthService.SCOPE))
        put("authorization_response_iss_parameter_supported", true)
    }
    get("/.well-known/oauth-authorization-server") { call.respondJson(asMetadata) }
    get("/.well-known/oauth-authorization-server/mcp") { call.respondJson(asMetadata) }
    get("/.well-known/openid-configuration") { call.respondJson(asMetadata) }

    post("/oauth/register") {
        val body = runCatching { Json.parseToJsonElement(call.receiveText()).jsonObject }.getOrNull()
            ?: return@post call.oauthError(OAuthException("invalid_client_metadata", "Body must be a JSON object"))
        try {
            val uris = (body["redirect_uris"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
            val method = body["token_endpoint_auth_method"]?.jsonPrimitive?.contentOrNull
            val grants = (body["grant_types"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }
            if (grants != null && grants.any { it !in setOf("authorization_code", "refresh_token") })
                throw OAuthException("invalid_client_metadata", "Only authorization_code and refresh_token grants are supported")
            val reg = withContext(Dispatchers.IO) { auth.register(body["client_name"]?.jsonPrimitive?.contentOrNull, uris, method) }
            call.respondJson(
                buildJsonObject {
                    put("client_id", reg.client.clientId)
                    reg.clientSecret?.let { put("client_secret", it); put("client_secret_expires_at", 0) }
                    put("client_id_issued_at", reg.client.createdMs / 1000)
                    put("client_name", reg.client.clientName)
                    put("redirect_uris", strings(*reg.client.redirectUris.toTypedArray()))
                    put("token_endpoint_auth_method", reg.client.authMethod)
                    put("grant_types", strings("authorization_code", "refresh_token"))
                    put("response_types", strings("code"))
                    put("scope", AuthService.SCOPE)
                },
                HttpStatusCode.Created,
            )
        } catch (e: OAuthException) {
            call.oauthError(e)
        }
    }

    get("/oauth/authorize") {
        val p = call.request.queryParameters
        val client = try {
            withContext(Dispatchers.IO) {
                auth.validateAuthorizeRequest(p["client_id"], p["redirect_uri"], p["response_type"], p["code_challenge"], p["code_challenge_method"])
            }
        } catch (e: OAuthException) {
            return@get call.respondHtml(errorPage(e), HttpStatusCode.BadRequest)
        }
        call.respondHtml(loginPage(client, p, null))
    }

    post("/oauth/authorize") {
        val p = call.receiveParameters()
        val client = try {
            withContext(Dispatchers.IO) {
                auth.validateAuthorizeRequest(p["client_id"], p["redirect_uri"], p["response_type"], p["code_challenge"], p["code_challenge_method"])
            }
        } catch (e: OAuthException) {
            return@post call.respondHtml(errorPage(e), HttpStatusCode.BadRequest)
        }
        val redirectUri = p["redirect_uri"]!!
        if (p["action"] == "deny") {
            return@post call.respondRedirect(redirect(redirectUri, config, p["state"], "error" to "access_denied"))
        }
        val ok = try {
            auth.checkPassword(p["password"].orEmpty(), "login:" + call.clientIp())
        } catch (e: OAuthException) {
            return@post call.respondHtml(loginPage(client, p, e.description), HttpStatusCode.TooManyRequests)
        }
        if (!ok) return@post call.respondHtml(loginPage(client, p, "Wrong password."), HttpStatusCode.Unauthorized)
        val resource = p["resource"]?.takeIf { it.isNotBlank() } ?: config.mcpResource
        if (resource.trimEnd('/') != config.mcpResource && resource.trimEnd('/') != config.publicBaseUrl) {
            return@post call.respondRedirect(redirect(redirectUri, config, p["state"], "error" to "invalid_target"))
        }
        val code = withContext(Dispatchers.IO) { auth.issueCode(client, redirectUri, p["code_challenge"]!!, AuthService.SCOPE, config.mcpResource) }
        call.respondRedirect(redirect(redirectUri, config, p["state"], "code" to code))
    }

    post("/oauth/token") {
        call.response.header(HttpHeaders.CacheControl, "no-store")
        val p = call.receiveParameters()
        try {
            val (clientId, secret) = clientCredentials(call, p)
            val tokens = withContext(Dispatchers.IO) {
                val client = auth.authenticateClient(clientId, secret)
                when (p["grant_type"]) {
                    "authorization_code" -> auth.exchangeCode(client, p["code"] ?: throw OAuthException("invalid_request", "code is required"), p["redirect_uri"], p["code_verifier"])
                    "refresh_token" -> auth.refresh(client, p["refresh_token"] ?: throw OAuthException("invalid_request", "refresh_token is required"))
                    else -> throw OAuthException("unsupported_grant_type", "Unsupported grant_type")
                }
            }
            call.respondJson(
                buildJsonObject {
                    put("access_token", tokens.accessToken)
                    put("token_type", "Bearer")
                    put("expires_in", tokens.expiresIn)
                    put("refresh_token", tokens.refreshToken)
                    put("scope", tokens.scope)
                },
            )
        } catch (e: OAuthException) {
            call.oauthError(e)
        }
    }

    post("/oauth/revoke") {
        val p = call.receiveParameters()
        try {
            val (clientId, secret) = clientCredentials(call, p)
            withContext(Dispatchers.IO) {
                auth.authenticateClient(clientId, secret)
                p["token"]?.let(auth::revokeToken)
            }
            call.respond(HttpStatusCode.OK)
        } catch (e: OAuthException) {
            call.oauthError(e)
        }
    }
}

private fun strings(vararg s: String) = buildJsonArray { s.forEach { add(JsonPrimitive(it)) } }

private suspend fun ApplicationCall.respondJson(obj: JsonObject, status: HttpStatusCode = HttpStatusCode.OK) =
    respondTextJson(obj.toString(), status)

private suspend fun ApplicationCall.respondTextJson(text: String, status: HttpStatusCode) =
    respondText(text, ContentType.Application.Json, status)

private suspend fun ApplicationCall.oauthError(e: OAuthException) {
    if (e.status == 401) response.header(HttpHeaders.WWWAuthenticate, "Basic realm=\"oauth\"")
    respondTextJson(
        buildJsonObject { put("error", e.error); put("error_description", e.description) }.toString(),
        HttpStatusCode.fromValue(e.status),
    )
}

/** client_secret_basic (Authorization header) or client_secret_post / public client (form fields). */
private fun clientCredentials(call: ApplicationCall, p: Parameters): Pair<String?, String?> {
    val header = call.request.headers[HttpHeaders.Authorization]?.trim()
    if (header != null && header.startsWith("Basic ", ignoreCase = true)) {
        val decoded = runCatching { String(Base64.getDecoder().decode(header.substring(6).trim())) }.getOrNull()
            ?: throw OAuthException("invalid_client", "Malformed Basic credentials", 401)
        val id = java.net.URLDecoder.decode(decoded.substringBefore(':'), "UTF-8")
        val secret = java.net.URLDecoder.decode(decoded.substringAfter(':', ""), "UTF-8")
        return id to secret
    }
    return p["client_id"] to p["client_secret"]
}

private fun redirect(redirectUri: String, config: BackendConfig, state: String?, vararg params: Pair<String, String>): String =
    URLBuilder(redirectUri).apply {
        params.forEach { (k, v) -> parameters.append(k, v) }
        state?.let { parameters.append("state", it) }
        parameters.append("iss", config.issuer)
    }.buildString()

private val FORWARDED = listOf("client_id", "redirect_uri", "response_type", "code_challenge", "code_challenge_method", "state", "scope", "resource")

private fun loginPage(client: OAuthClient, p: Parameters, error: String?): String {
    val hidden = FORWARDED.joinToString("") { k -> p[k]?.let { """<input type="hidden" name="$k" value="${esc(it)}">""" }.orEmpty() }
    val host = runCatching { java.net.URI(p["redirect_uri"]).host }.getOrNull() ?: p["redirect_uri"]
    return page(
        "Sign in to Keys Again",
        """<h1>Keys Again</h1>
<div class="card"><h2>Allow ${esc(client.clientName)}?</h2>
<p class="muted">It will be able to read your practice history, skills and plans, set daily plans, add songs to your wishlist and log practice.
After you sign in you'll be sent back to <code>${esc(host)}</code>.</p>
${if (error != null) """<p class="warn">${esc(error)}</p>""" else ""}
<form method="post" action="/oauth/authorize">$hidden
<p><label for="pw">Owner password</label><br><input id="pw" type="password" name="password" autocomplete="current-password" autofocus required></p>
<p><button type="submit" name="action" value="allow">Sign in and allow</button>
<button type="submit" class="secondary" name="action" value="deny" formnovalidate>Deny</button></p>
</form></div>""",
    )
}

private fun errorPage(e: OAuthException) = page(
    "Sign-in error",
    """<h1>Can't sign in</h1><div class="card"><p class="warn">${esc(e.description)}</p>
<p class="muted">Remove the connector in your MCP client and add it again so it can register afresh.</p></div>""",
)
