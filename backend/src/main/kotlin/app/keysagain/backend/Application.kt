package app.keysagain.backend

import app.keysagain.backend.admin.adminRoutes
import app.keysagain.backend.auth.AuthService
import app.keysagain.backend.auth.OAuthException
import app.keysagain.backend.auth.oauthRoutes
import app.keysagain.backend.llm.LlmService
import app.keysagain.backend.mcp.McpCaller
import app.keysagain.backend.mcp.NotesTools
import app.keysagain.backend.mcp.PracticeTools
import app.keysagain.backend.notes.NotesConnector
import app.keysagain.backend.notes.NotesService
import app.keysagain.backend.notes.notesRoutes
import app.keysagain.backend.spotify.spotifyPickRoutes
import app.keysagain.model.MatchStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import app.keysagain.backend.mcp.mcpRoutes
import app.keysagain.backend.omr.OmrService
import app.keysagain.backend.spotify.SpotifyService
import app.keysagain.backend.sync.RecordStore
import app.keysagain.backend.sync.SyncService
import app.keysagain.backend.web.clientIp
import app.keysagain.backend.web.esc
import app.keysagain.backend.web.page
import app.keysagain.backend.web.respondHtml
import app.keysagain.model.remote.ApiError
import app.keysagain.model.remote.ApiErrorCodes
import app.keysagain.model.remote.BackendStatus
import app.keysagain.model.remote.LlmCompleteRequest
import app.keysagain.model.remote.PairRequest
import app.keysagain.model.remote.PairResponse
import app.keysagain.model.remote.SyncPushRequest
import io.ktor.client.HttpClient
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.UserIdPrincipal
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.basic
import io.ktor.server.auth.bearer
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.contentType
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.readRemaining
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import org.slf4j.LoggerFactory
import org.slf4j.event.Level

const val BACKEND_VERSION = "0.1.0"

data class DevicePrincipal(val deviceId: String)

/** Everything the server needs, built once in [Main.kt] (or by tests with fakes). */
class Backend(
    val config: BackendConfig,
    val db: Db,
    httpClient: HttpClient,
    val clock: () -> Long = System::currentTimeMillis,
    notesConnectors: List<NotesConnector>? = null,
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    val auth = AuthService(config, db, clock)
    val records = RecordStore(db, McpJson)
    val notes = NotesService(db, records, httpClient, config.dataDir, clock, scope, config.notesPoliteDelayMs, notesConnectors)
    val sync = SyncService(records, clock) { notes.findAll.status() }
    val llm = LlmService(config, db, httpClient, clock)
    val spotify = SpotifyService(config, db, notes.picked, httpClient, clock, scope).also { sp ->
        // New picks (followed playlists, single songs) are searched in the background.
        sp.onNewPicks = { ids -> notes.findAll.start(notes.findAll.lastRequest().copy(spotifyTrackIds = ids, force = false)) }
    }
    val omr = OmrService(config)
    val practice = PracticeTools(records, config.timeZone, clock)
    val notesTools = NotesTools(notes, spotify)

    /** Every 30 minutes: daily playlist refresh + search of unsearched picks + cache purge; one catalogue page warm-up. */
    fun startBackgroundJobs(): Job = scope.launch {
        val log = LoggerFactory.getLogger("keysagain.jobs")
        var lastDaily = 0L
        while (isActive) {
            try {
                if (clock() - lastDaily >= SpotifyService.DAY_MS) {
                    lastDaily = clock()
                    if (spotify.status().connected) runCatching { spotify.refreshFollowed() }.onFailure { log.warn("Playlist refresh: {}", it.message) }
                    val unsearched = notes.picked.all().filter { it.match.status == MatchStatus.NOT_SEARCHED }.map { it.spotifyTrackId }
                    if (unsearched.isNotEmpty()) notes.findAll.start(notes.findAll.lastRequest().copy(spotifyTrackIds = unsearched))
                }
                notes.housekeeping()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                log.warn("Background job failed: {}", e.toString())
            }
            delay(30 * 60_000L)
        }
    }
}

fun Application.keysAgainModule(b: Backend) {
    val log = LoggerFactory.getLogger("keysagain")
    val config = b.config

    install(ContentNegotiation) { json(McpJson) }
    install(CallLogging) {
        level = Level.INFO
        filter { it.request.path() != "/health" }
        // Never log query strings: they can carry OAuth codes and Spotify states.
        format { call -> "${call.response.status()?.value} ${call.request.local.method.value} ${call.request.path()}" }
    }
    install(StatusPages) {
        exception<ApiException> { call, e -> call.respond(e.status, ApiError(e.code, e.message)) }
        exception<OAuthException> { call, e -> call.respond(HttpStatusCode.fromValue(e.status), ApiError(e.error, e.description)) }
        exception<BadRequestException> { call, e ->
            call.respond(HttpStatusCode.BadRequest, ApiError(ApiErrorCodes.BAD_REQUEST, e.message ?: "Bad request"))
        }
        exception<Throwable> { call, e ->
            log.error("Unhandled error on ${call.request.path()}", e)
            call.respond(HttpStatusCode.InternalServerError, ApiError("internal_error", "Internal server error"))
        }
    }
    install(Authentication) {
        bearer("device") {
            realm = "keysagain"
            authenticate { cred -> withContext(Dispatchers.IO) { b.auth.deviceForToken(cred.token) }?.let(::DevicePrincipal) }
        }
        jwt("mcp") {
            realm = "keysagain-mcp"
            verifier(b.auth.jwtVerifier)
            validate { cred ->
                val clientId = cred.payload.getClaim("client_id").asString() ?: return@validate null
                val scope = cred.payload.getClaim("scope").asString().orEmpty()
                if (AuthService.SCOPE !in scope.split(' ')) return@validate null
                if (!withContext(Dispatchers.IO) { b.auth.isClientActive(clientId) }) return@validate null
                McpCaller(clientId, cred.payload.getClaim("client_name").asString() ?: "MCP client")
            }
            challenge { _, _ ->
                call.response.header(
                    HttpHeaders.WWWAuthenticate,
                    "Bearer realm=\"keysagain-mcp\", resource_metadata=\"${config.publicBaseUrl}/.well-known/oauth-protected-resource/mcp\"",
                )
                call.respond(HttpStatusCode.Unauthorized, ApiError(ApiErrorCodes.UNAUTHORIZED, "Sign in with OAuth to use this MCP server"))
            }
        }
        basic("admin") {
            realm = "Keys Again admin"
            validate { cred ->
                val ok = try {
                    b.auth.checkPassword(cred.password, "admin:" + clientIp())
                } catch (_: OAuthException) {
                    false
                }
                if (ok) UserIdPrincipal("owner") else null
            }
        }
    }

    routing {
        get("/health") { call.respondText("ok") }
        get("/") { call.respondRedirect("/admin") }

        oauthRoutes(config, b.auth)
        adminRoutes(b)

        authenticate("mcp") {
            route("/mcp") {
                mcpRoutes({ call.principal<McpCaller>()!! }, b.practice, BACKEND_VERSION, b.notesTools)
            }
        }

        post("/api/pair") {
            val req = call.receive<PairRequest>()
            val paired = withContext(Dispatchers.IO) { b.auth.pair(req.code, req.deviceName, call.clientIp()) }
            log.info("Paired device {} ({})", paired.deviceId, req.deviceName)
            call.respond(PairResponse(paired.deviceId, paired.token))
        }

        // Spotify's browser legs: protected by the one-time state ticket, not by a device token.
        get("/api/spotify/login") {
            val state = call.request.queryParameters["state"].orEmpty()
            val url = withContext(Dispatchers.IO) { b.spotify.authorizeRedirect(state) }
                ?: return@get call.respondHtml(page("Spotify", "<h1>Link expired</h1><div class=card><p>Start again from Connections in the app.</p></div>"), HttpStatusCode.BadRequest)
            call.respondRedirect(url)
        }
        get("/api/spotify/callback") {
            val q = call.request.queryParameters
            val error = q["error"]
            val html = try {
                if (error != null) throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.BAD_REQUEST, "Spotify said: $error")
                b.spotify.handleCallback(q["code"].orEmpty(), q["state"].orEmpty())
                page(
                    "Spotify connected",
                    """<h1>Spotify connected</h1><div class="card"><p class="ok">Pick the playlists and songs you want on the Spotify tab of Find Notes.</p>
<p>Switch back to Keys Again. The Connections screen updates by itself.</p>
<p><a href="keysagain://connections?spotify=connected">Open Keys Again</a></p></div>""",
                )
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                log.warn("Spotify callback failed: {}", e.message)
                page("Spotify", """<h1>Couldn't connect Spotify</h1><div class="card"><p class="warn">${esc(e.message)}</p><p>Go back to the app and try again.</p></div>""")
            }
            call.respondHtml(html)
        }

        authenticate("device") {
            route("/api") {
                get("/status") {
                    val p = call.principal<DevicePrincipal>()!!
                    val usage = withContext(Dispatchers.IO) { b.llm.usageToday() }
                    val sp = withContext(Dispatchers.IO) { b.spotify.status() }
                    call.respond(
                        BackendStatus(
                            serverTimeMs = b.clock(), deviceId = p.deviceId,
                            llmConfigured = config.llmConfigured, llmModel = config.anthropicModel,
                            llmTokensToday = usage.totalTokens, llmTokenCapPerDay = config.llmDailyTokenCap,
                            llmSpendTodayUsd = usage.costUsd, llmSpendCapPerDayUsd = config.llmDailySpendCapUsd,
                            spotifyConfigured = sp.configured, spotifyConnected = sp.connected,
                            omrAvailable = b.omr.available, mcpUrl = config.mcpResource,
                        ),
                    )
                }
                post("/llm/complete") {
                    val p = call.principal<DevicePrincipal>()!!
                    call.respond(b.llm.complete(p.deviceId, call.receive<LlmCompleteRequest>()))
                }
                post("/sync/push") {
                    val p = call.principal<DevicePrincipal>()!!
                    val req = call.receive<SyncPushRequest>()
                    call.respond(withContext(Dispatchers.IO) { b.sync.push(p.deviceId, req) })
                }
                get("/sync/pull") {
                    val p = call.principal<DevicePrincipal>()!!
                    val since = call.request.queryParameters["since"]?.toLongOrNull() ?: 0
                    val res = withContext(Dispatchers.IO) {
                        b.spotify.refreshIfStale()
                        b.sync.pull(p.deviceId, since)
                    }
                    call.respond(res)
                }
                post("/spotify/login-url") { call.respond(withContext(Dispatchers.IO) { b.spotify.loginUrl() }) }
                get("/spotify/status") { call.respond(withContext(Dispatchers.IO) { b.spotify.status() }) }
                post("/spotify/import") {
                    withContext(Dispatchers.IO) { b.spotify.startRefresh() }
                    call.respond(withContext(Dispatchers.IO) { b.spotify.status() })
                }
                post("/spotify/disconnect") {
                    withContext(Dispatchers.IO) { b.spotify.disconnect() }
                    call.respond(withContext(Dispatchers.IO) { b.spotify.status() })
                }
                post("/omr") { omr(b) }
                notesRoutes(b)
                spotifyPickRoutes(b)
            }
        }
    }
}

private const val MAX_OMR_BYTES = 25L * 1024 * 1024

private suspend fun RoutingContext.omr(b: Backend) {
    val type = call.request.contentType()
    val ext = call.request.queryParameters["ext"] ?: when {
        type.match(ContentType.Image.PNG) -> "png"
        type.match(ContentType.Image.JPEG) -> "jpg"
        type.match(ContentType("image", "tiff")) -> "tiff"
        type.match(ContentType.Application.Pdf) -> "pdf"
        else -> throw ApiException(HttpStatusCode.UnsupportedMediaType, ApiErrorCodes.BAD_REQUEST, "Send the page as image/png, image/jpeg, image/tiff or application/pdf")
    }
    val bytes = call.receiveChannel().readRemaining(MAX_OMR_BYTES + 1).readByteArray()
    if (bytes.size > MAX_OMR_BYTES) throw ApiException(HttpStatusCode.PayloadTooLarge, ApiErrorCodes.BAD_REQUEST, "Upload is larger than 25 MB")
    val xml = b.omr.recognise(bytes, ext)
    call.respondText(xml, ContentType("application", "vnd.recordare.musicxml+xml").withParameter("charset", "utf-8"))
}
