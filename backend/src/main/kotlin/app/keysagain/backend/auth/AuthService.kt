package app.keysagain.backend.auth

import app.keysagain.backend.BackendConfig
import app.keysagain.backend.Db
import app.keysagain.backend.Secrets
import app.keysagain.backend.longOrNull
import app.keysagain.backend.query
import app.keysagain.backend.queryOne
import app.keysagain.backend.update
import com.auth0.jwt.JWT
import com.auth0.jwt.JWTVerifier
import com.auth0.jwt.algorithms.Algorithm
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.net.URI
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

/** A registered OAuth client (Claude app, Hermes, ...). */
data class OAuthClient(
    val clientId: String,
    val clientName: String,
    val redirectUris: List<String>,
    val authMethod: String,
    val hasSecret: Boolean,
    val createdMs: Long,
    val lastUsedMs: Long?,
    val revoked: Boolean,
)

data class Device(val deviceId: String, val name: String, val createdMs: Long, val lastSeenMs: Long?, val revoked: Boolean)

data class TokenSet(val accessToken: String, val expiresIn: Long, val refreshToken: String, val scope: String)

class OAuthException(val error: String, val description: String, val status: Int = 400) : Exception(description)

/**
 * Single-user OAuth 2.1 authorization server state (clients, codes, refresh tokens) plus phone device pairing.
 * The only resource owner is the person who knows the admin password.
 */
class AuthService(
    private val config: BackendConfig,
    private val db: Db,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val algorithm = Algorithm.HMAC256(requireNotNull(config.oauthSigningKey) { "OAuth signing key missing" })
    private val json = Json { ignoreUnknownKeys = true }
    private val listSer = ListSerializer(String.serializer())

    val jwtVerifier: JWTVerifier = (JWT.require(algorithm).withIssuer(config.issuer).withAudience(config.mcpResource) as JWTVerifier.BaseVerification)
        .build(object : java.time.Clock() {
            override fun getZone(): java.time.ZoneId = java.time.ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?): java.time.Clock = this
            override fun instant(): java.time.Instant = java.time.Instant.ofEpochMilli(clock())
        })

    // ---------- Dynamic client registration (RFC 7591) ----------

    data class Registration(val client: OAuthClient, val clientSecret: String?)

    fun register(clientName: String?, redirectUris: List<String>, authMethod: String?): Registration {
        if (redirectUris.isEmpty()) throw OAuthException("invalid_redirect_uri", "redirect_uris is required")
        redirectUris.forEach { validateRedirectUri(it) }
        val method = authMethod ?: "none"
        if (method !in SUPPORTED_AUTH_METHODS) throw OAuthException("invalid_client_metadata", "Unsupported token_endpoint_auth_method $method")
        val name = clientName?.trim()?.take(100)?.takeIf { it.isNotEmpty() } ?: "MCP client"
        val clientId = "kac_" + Secrets.token(16)
        val secret = if (method == "none") null else Secrets.token(32)
        val now = clock()
        db.tx {
            update(
                "INSERT INTO oauth_clients(client_id,client_secret_hash,client_name,redirect_uris,auth_method,created_ms) VALUES(?,?,?,?,?,?)",
                clientId, secret?.let(Secrets::sha256), name, json.encodeToString(listSer, redirectUris), method, now,
            )
        }
        return Registration(OAuthClient(clientId, name, redirectUris, method, secret != null, now, null, false), secret)
    }

    fun client(clientId: String): OAuthClient? = db.tx {
        queryOne("SELECT * FROM oauth_clients WHERE client_id=?", clientId) { rs ->
            OAuthClient(
                rs.getString("client_id"), rs.getString("client_name"),
                json.decodeFromString(listSer, rs.getString("redirect_uris")), rs.getString("auth_method"),
                rs.getString("client_secret_hash") != null, rs.getLong("created_ms"), rs.longOrNull("last_used_ms"), rs.getInt("revoked") != 0,
            )
        }
    }

    fun clients(): List<OAuthClient> = db.tx {
        query("SELECT client_id FROM oauth_clients ORDER BY created_ms DESC") { it.getString(1) }
    }.mapNotNull(::client)

    fun revokeClient(clientId: String) = db.tx {
        update("UPDATE oauth_clients SET revoked=1 WHERE client_id=?", clientId)
        update("UPDATE refresh_tokens SET revoked=1 WHERE client_id=?", clientId)
    }

    /** Checks a client for the authorize step; returns it or throws (never redirect to an unvalidated URI). */
    fun validateAuthorizeRequest(clientId: String?, redirectUri: String?, responseType: String?, challenge: String?, method: String?): OAuthClient {
        val client = clientId?.let(::client)?.takeUnless { it.revoked } ?: throw OAuthException("invalid_client", "Unknown client_id")
        if (redirectUri == null || redirectUri !in client.redirectUris) throw OAuthException("invalid_request", "redirect_uri does not match a registered URI")
        if (responseType != "code") throw OAuthException("unsupported_response_type", "Only response_type=code is supported")
        if (challenge.isNullOrBlank() || challenge.length !in 43..128) throw OAuthException("invalid_request", "code_challenge (PKCE) is required")
        if (method != "S256") throw OAuthException("invalid_request", "code_challenge_method must be S256")
        return client
    }

    // ---------- Owner login (rate limited) ----------

    private val failures = ConcurrentHashMap<String, MutableList<Long>>()

    /** True when [password] is the admin password. Locks a source out after 5 failures in 15 minutes. */
    fun checkPassword(password: String, source: String): Boolean {
        val now = clock()
        val recent = failures.compute(source) { _, l -> (l ?: mutableListOf()).apply { removeAll { now - it > LOCKOUT_WINDOW_MS } } }!!
        if (recent.size >= MAX_FAILURES) throw OAuthException("too_many_attempts", "Too many failed attempts. Try again in 15 minutes.", 429)
        val ok = Secrets.constantTimeEquals(Secrets.sha256(password), Secrets.sha256(config.adminPassword ?: return false))
        if (!ok) synchronized(recent) { recent.add(now) } else failures.remove(source)
        return ok
    }

    // ---------- Authorization codes ----------

    fun issueCode(client: OAuthClient, redirectUri: String, challenge: String, scope: String, resource: String): String {
        val code = Secrets.token(32)
        db.tx {
            update(
                "INSERT INTO auth_codes(code_hash,client_id,redirect_uri,code_challenge,scope,resource,expires_ms) VALUES(?,?,?,?,?,?,?)",
                Secrets.sha256(code), client.clientId, redirectUri, challenge, scope, resource, clock() + CODE_TTL_MS,
            )
            update("DELETE FROM auth_codes WHERE expires_ms < ?", clock() - CODE_TTL_MS)
        }
        return code
    }

    fun authenticateClient(clientId: String?, clientSecret: String?): OAuthClient {
        val client = clientId?.let(::client)?.takeUnless { it.revoked } ?: throw OAuthException("invalid_client", "Unknown client", 401)
        if (client.hasSecret) {
            val stored = db.tx { queryOne("SELECT client_secret_hash FROM oauth_clients WHERE client_id=?", client.clientId) { it.getString(1) } }
            if (clientSecret == null || stored == null || !Secrets.constantTimeEquals(Secrets.sha256(clientSecret), stored))
                throw OAuthException("invalid_client", "Client authentication failed", 401)
        }
        return client
    }

    fun exchangeCode(client: OAuthClient, code: String, redirectUri: String?, verifier: String?): TokenSet {
        if (verifier.isNullOrBlank() || verifier.length !in 43..128) throw OAuthException("invalid_grant", "code_verifier is required")
        val row = db.tx {
            val r = queryOne("SELECT * FROM auth_codes WHERE code_hash=?", Secrets.sha256(code)) { rs ->
                CodeRow(rs.getString("client_id"), rs.getString("redirect_uri"), rs.getString("code_challenge"), rs.getString("scope"),
                    rs.getString("resource"), rs.getLong("expires_ms"), rs.getInt("used") != 0)
            }
            if (r != null) update("UPDATE auth_codes SET used=1 WHERE code_hash=?", Secrets.sha256(code))
            r
        } ?: throw OAuthException("invalid_grant", "Unknown authorization code")
        if (row.used) {
            // Code replay: revoke everything issued to this client, per OAuth 2.1 §4.1.3.
            db.tx { update("UPDATE refresh_tokens SET revoked=1 WHERE client_id=?", row.clientId) }
            throw OAuthException("invalid_grant", "Authorization code already used")
        }
        if (row.clientId != client.clientId) throw OAuthException("invalid_grant", "Code was issued to another client")
        if (row.expiresMs < clock()) throw OAuthException("invalid_grant", "Authorization code expired")
        if (redirectUri != null && redirectUri != row.redirectUri) throw OAuthException("invalid_grant", "redirect_uri mismatch")
        if (!Secrets.constantTimeEquals(Secrets.sha256B64Url(verifier), row.challenge)) throw OAuthException("invalid_grant", "PKCE verification failed")
        return issueTokens(client, row.scope, row.resource)
    }

    fun refresh(client: OAuthClient, refreshToken: String): TokenSet {
        val hash = Secrets.sha256(refreshToken)
        val row = db.tx {
            queryOne("SELECT client_id, scope, resource, expires_ms, revoked FROM refresh_tokens WHERE token_hash=?", hash) { rs ->
                listOf(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getInt(5))
            }?.also { update("UPDATE refresh_tokens SET revoked=1 WHERE token_hash=?", hash) }
        } ?: throw OAuthException("invalid_grant", "Unknown refresh token")
        val (clientId, scope, resource, expires, revoked) = row
        if (clientId != client.clientId) throw OAuthException("invalid_grant", "Refresh token was issued to another client")
        if (revoked as Int != 0) {
            // Rotated token reused: assume theft and cut the client off until it signs in again.
            db.tx { update("UPDATE refresh_tokens SET revoked=1 WHERE client_id=?", client.clientId) }
            throw OAuthException("invalid_grant", "Refresh token already used")
        }
        if ((expires as Long) < clock()) throw OAuthException("invalid_grant", "Refresh token expired")
        return issueTokens(client, scope as String, resource as String)
    }

    fun revokeToken(token: String) = db.tx { update("UPDATE refresh_tokens SET revoked=1 WHERE token_hash=?", Secrets.sha256(token)) }

    private fun issueTokens(client: OAuthClient, scope: String, resource: String): TokenSet {
        val now = clock()
        val access = JWT.create()
            .withIssuer(config.issuer)
            .withAudience(resource)
            .withSubject("owner")
            .withClaim("client_id", client.clientId)
            .withClaim("client_name", client.clientName)
            .withClaim("scope", scope)
            .withJWTId(Secrets.token(12))
            .withIssuedAt(Date(now))
            .withExpiresAt(Date(now + config.accessTokenTtlSeconds * 1000))
            .sign(algorithm)
        val refresh = Secrets.token(32)
        db.tx {
            update(
                "INSERT INTO refresh_tokens(token_hash,client_id,scope,resource,created_ms,expires_ms) VALUES(?,?,?,?,?,?)",
                Secrets.sha256(refresh), client.clientId, scope, resource, now, now + config.refreshTokenTtlDays * 86_400_000L,
            )
            update("UPDATE oauth_clients SET last_used_ms=? WHERE client_id=?", now, client.clientId)
            update("DELETE FROM refresh_tokens WHERE expires_ms < ?", now)
        }
        return TokenSet(access, config.accessTokenTtlSeconds, refresh, scope)
    }

    /** True if the client named in a verified access token is still allowed (not revoked). */
    fun isClientActive(clientId: String): Boolean = client(clientId)?.revoked == false

    // ---------- Device pairing (phone) ----------

    /** Creates a one-time pair code valid for [BackendConfig.pairCodeTtlMinutes]. Returns the code as shown (XXXX-XXXX). */
    fun newPairCode(): String {
        val code = Secrets.pairCode()
        db.tx {
            update("DELETE FROM pair_codes WHERE expires_ms < ? OR used=1", clock())
            update("INSERT INTO pair_codes(code_hash,expires_ms) VALUES(?,?)", Secrets.sha256(Secrets.normalizePairCode(code)), clock() + config.pairCodeTtlMinutes * 60_000)
        }
        return code
    }

    data class Paired(val deviceId: String, val token: String)

    fun pair(code: String, deviceName: String, source: String): Paired {
        val now = clock()
        val recent = failures.compute("pair:$source") { _, l -> (l ?: mutableListOf()).apply { removeAll { now - it > LOCKOUT_WINDOW_MS } } }!!
        if (recent.size >= MAX_FAILURES) throw OAuthException("too_many_attempts", "Too many failed attempts. Try again in 15 minutes.", 429)
        val hash = Secrets.sha256(Secrets.normalizePairCode(code))
        return db.tx {
            val ok = update("UPDATE pair_codes SET used=1 WHERE code_hash=? AND used=0 AND expires_ms>=?", hash, now) == 1
            if (!ok) {
                synchronized(recent) { recent.add(now) }
                return@tx null
            }
            val deviceId = "dev_" + Secrets.token(9)
            val token = "kad_" + Secrets.token(32)
            update(
                "INSERT INTO devices(device_id,name,token_hash,created_ms,last_seen_ms) VALUES(?,?,?,?,?)",
                deviceId, deviceName.trim().take(80).ifEmpty { "Phone" }, Secrets.sha256(token), now, now,
            )
            Paired(deviceId, token)
        } ?: throw OAuthException("invalid_pair_code", "That pair code is wrong or has expired", 401)
    }

    /** Resolves a device bearer token to its device id, or null. Updates last-seen at most once a minute. */
    fun deviceForToken(token: String): String? {
        val hash = Secrets.sha256(token)
        return db.tx {
            val row = queryOne("SELECT device_id, last_seen_ms FROM devices WHERE token_hash=? AND revoked=0", hash) { it.getString(1) to it.longOrNull("last_seen_ms") }
            if (row != null && (row.second ?: 0) < clock() - 60_000) update("UPDATE devices SET last_seen_ms=? WHERE device_id=?", clock(), row.first)
            row?.first
        }
    }

    fun devices(): List<Device> = db.tx {
        query("SELECT * FROM devices ORDER BY created_ms DESC") { rs ->
            Device(rs.getString("device_id"), rs.getString("name"), rs.getLong("created_ms"), rs.longOrNull("last_seen_ms"), rs.getInt("revoked") != 0)
        }
    }

    fun revokeDevice(deviceId: String) = db.tx { update("UPDATE devices SET revoked=1 WHERE device_id=?", deviceId) }

    private data class CodeRow(val clientId: String, val redirectUri: String, val challenge: String, val scope: String, val resource: String, val expiresMs: Long, val used: Boolean)

    companion object {
        const val SCOPE = "mcp"
        val SUPPORTED_AUTH_METHODS = listOf("none", "client_secret_post", "client_secret_basic")
        private const val CODE_TTL_MS = 5 * 60_000L
        private const val MAX_FAILURES = 5
        private const val LOCKOUT_WINDOW_MS = 15 * 60_000L

        /** https anywhere, http only for loopback (RFC 8252), or a private-use scheme for native apps. No fragments. */
        fun validateRedirectUri(uri: String) {
            val u = runCatching { URI(uri) }.getOrNull() ?: throw OAuthException("invalid_redirect_uri", "Malformed redirect URI: $uri")
            if (u.fragment != null) throw OAuthException("invalid_redirect_uri", "Redirect URI must not contain a fragment")
            val scheme = u.scheme?.lowercase() ?: throw OAuthException("invalid_redirect_uri", "Redirect URI needs a scheme")
            val ok = when (scheme) {
                "https" -> u.host != null
                "http" -> u.host in setOf("localhost", "127.0.0.1", "[::1]", "::1")
                "javascript", "data", "file", "vbscript" -> false
                else -> scheme.contains('.') || scheme.matches(Regex("[a-z][a-z0-9+.-]*"))
            }
            if (!ok) throw OAuthException("invalid_redirect_uri", "Redirect URI not allowed: $uri")
        }
    }
}
