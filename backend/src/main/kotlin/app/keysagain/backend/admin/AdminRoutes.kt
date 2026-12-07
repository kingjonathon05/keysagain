package app.keysagain.backend.admin

import app.keysagain.backend.BACKEND_VERSION
import app.keysagain.backend.Backend
import app.keysagain.backend.sync.RecordType
import app.keysagain.model.MatchStatus
import app.keysagain.model.NotesSource
import app.keysagain.backend.web.esc
import app.keysagain.backend.web.page
import app.keysagain.backend.web.respondHtml
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.request.host
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Owner admin page (HTTP Basic with the admin password; put it behind Cloudflare Access too).
 * Shows status and pair codes, and revokes devices and OAuth clients.
 */
fun Route.adminRoutes(b: Backend) {
    authenticate("admin") {
        route("/admin") {
            get {
                val sources = runCatching { b.notes.sourceStatus(refresh = false) }.getOrDefault(emptyList())
                call.respondHtml(withContext(Dispatchers.IO) { adminPage(b, null, sources) })
            }
            post("/pair-code") {
                if (!call.sameOrigin(b.config.publicBaseUrl)) return@post call.respondHtml(page("Forbidden", "<h1>Forbidden</h1>"), HttpStatusCode.Forbidden)
                val code = withContext(Dispatchers.IO) { b.auth.newPairCode() }
                call.respondHtml(withContext(Dispatchers.IO) { adminPage(b, code, b.notes.store.status(b.notes::robotsAllowed)) })
            }
            post("/devices/{id}/revoke") {
                if (!call.sameOrigin(b.config.publicBaseUrl)) return@post call.respondHtml(page("Forbidden", "<h1>Forbidden</h1>"), HttpStatusCode.Forbidden)
                withContext(Dispatchers.IO) { b.auth.revokeDevice(call.parameters["id"]!!) }
                call.respondRedirect("/admin")
            }
            post("/clients/{id}/revoke") {
                if (!call.sameOrigin(b.config.publicBaseUrl)) return@post call.respondHtml(page("Forbidden", "<h1>Forbidden</h1>"), HttpStatusCode.Forbidden)
                withContext(Dispatchers.IO) { b.auth.revokeClient(call.parameters["id"]!!) }
                call.respondRedirect("/admin")
            }
            post("/notes/sources/{source}") {
                if (!call.sameOrigin(b.config.publicBaseUrl)) return@post call.respondHtml(page("Forbidden", "<h1>Forbidden</h1>"), HttpStatusCode.Forbidden)
                val source = runCatching { NotesSource.valueOf(call.parameters["source"]!!) }.getOrNull()
                    ?: return@post call.respondHtml(page("Not found", "<h1>Unknown source</h1>"), HttpStatusCode.NotFound)
                withContext(Dispatchers.IO) {
                    val cur = b.notes.store.source(source)
                    if (source.automatic) b.notes.store.setSource(source, !cur.enabled, null)
                }
                call.respondRedirect("/admin#find-notes")
            }
            post("/notes/find-all") {
                if (!call.sameOrigin(b.config.publicBaseUrl)) return@post call.respondHtml(page("Forbidden", "<h1>Forbidden</h1>"), HttpStatusCode.Forbidden)
                withContext(Dispatchers.IO) { b.notes.findAll.start() }
                call.respondRedirect("/admin#find-notes")
            }
            post("/spotify/import") {
                if (!call.sameOrigin(b.config.publicBaseUrl)) return@post call.respondHtml(page("Forbidden", "<h1>Forbidden</h1>"), HttpStatusCode.Forbidden)
                withContext(Dispatchers.IO) { b.spotify.startRefresh() }
                call.respondRedirect("/admin")
            }
        }
    }
}

/** Basic auth is sent automatically by browsers, so refuse cross-site form posts. */
private fun ApplicationCall.sameOrigin(publicBaseUrl: String): Boolean {
    when (request.headers["Sec-Fetch-Site"]) {
        // Set by the browser and can't be forged by a page, so it settles it when present.
        "same-origin" -> return true
        null, "none" -> {}
        else -> return false
    }
    // The pages send Referrer-Policy: no-referrer, so browsers post Origin: null for our own forms.
    val origin = request.headers["Origin"]?.takeIf { it != "null" } ?: return true
    val originHost = runCatching { URI(origin).host }.getOrNull() ?: return false
    // Behind the Cloudflare Tunnel the Host header can be the local service, so also accept PUBLIC_BASE_URL's host.
    val publicHost = runCatching { URI(publicBaseUrl).host }.getOrNull()
    return originHost == request.host() || originHost == publicHost
}

private fun adminPage(b: Backend, newCode: String?, sources: List<app.keysagain.model.remote.NotesSourceStatus>): String {
    val zone: ZoneId = b.config.timeZone
    val fmt = DateTimeFormatter.ofPattern("d MMM yyyy HH:mm").withZone(zone)
    fun t(ms: Long?) = ms?.let { fmt.format(Instant.ofEpochMilli(it)) } ?: "never"
    val c = b.config
    val usage = b.llm.usageToday()
    val sp = b.spotify.status()
    val devices = b.auth.devices()
    val clients = b.auth.clients()
    fun yes(ok: Boolean, good: String, bad: String) = if (ok) """<span class="ok">$good</span>""" else """<span class="warn">$bad</span>"""
    return page(
        "Keys Again backend",
        buildString {
            append("<h1>Keys Again backend</h1>")
            append("""<div class="card"><h2>Pair a phone</h2>""")
            if (newCode != null) {
                append("""<p>Enter this code on <b>Connections</b> in the app within ${c.pairCodeTtlMinutes} minutes:</p><p class="big code">${esc(newCode)}</p>""")
            }
            append("""<form method="post" action="/admin/pair-code"><button>New pair code</button></form>
<p class="muted">Backend URL for the app: <code>${esc(c.publicBaseUrl)}</code></p></div>""")

            append("""<div class="card"><h2>Status</h2><table>
<tr><th>Version</th><td>$BACKEND_VERSION</td></tr>
<tr><th>Public URL</th><td><code>${esc(c.publicBaseUrl)}</code></td></tr>
<tr><th>MCP endpoint</th><td><code>${esc(c.mcpResource)}</code></td></tr>
<tr><th>Claude API</th><td>${yes(c.llmConfigured, "configured (${esc(c.anthropicModel)})", "ANTHROPIC_API_KEY not set")}</td></tr>
<tr><th>AI usage today</th><td>${usage.requests} requests, ${usage.totalTokens} / ${c.llmDailyTokenCap} tokens, $${"%.3f".format(usage.costUsd)} / $${"%.2f".format(c.llmDailySpendCapUsd)}</td></tr>
<tr><th>Spotify</th><td>${if (!sp.configured) yes(false, "", "SPOTIFY_CLIENT_ID not set") else yes(sp.connected, "connected as ${esc(sp.displayName)}", "not connected (connect from the app)")}
${if (sp.connected) "<br><span class=muted>${sp.importedSongs} picked songs, last playlist refresh ${t(sp.lastImportMs)}${if (sp.importing) " (importing now)" else ""}</span>" else ""}
${sp.lastError?.let { "<br><span class=warn>${esc(it)}</span>" }.orEmpty()}</td></tr>
<tr><th>OMR (Audiveris)</th><td>${yes(b.omr.available, "available", "not available (set AUDIVERIS_PATH)")}</td></tr>
<tr><th>Synced data</th><td>${b.records.count(RecordType.SESSION)} sessions, ${b.records.count(RecordType.PLAN)} plans, ${b.records.count(RecordType.SONG)} songs, ${b.records.count(RecordType.REVIEW)} review items, ${b.records.count(RecordType.LIBRARY_SONG)} library songs</td></tr>
<tr><th>Data dir</th><td><code>${esc(c.dataDir.toString())}</code></td></tr>
</table>""")
            if (sp.connected) append("""<form method="post" action="/admin/spotify/import"><p><button class="secondary">Refresh followed playlists now</button></p></form>""")
            append("</div>")

            val fa = b.notes.findAll.status()
            val picks = b.notes.picked.all()
            append("""<div class="card" id="find-notes"><h2>Find Notes</h2>
<p class="muted">Sources are public web pages read politely (one request at a time per site, robots.txt obeyed, results cached 30 days). They can break when a site changes; files are for personal practice only and are never re-published.</p>
<table><tr><th>Source</th><th>Status</th><th>Weight</th><th></th></tr>""")
            sources.forEach { s ->
                append("<tr><td>${esc(s.source.label)}</td><td>")
                append(if (s.enabled) yes(true, "on", "") else "<span class=muted>off</span>")
                if (!s.robotsAllowed) append(" <span class=warn>robots.txt disallows</span>")
                append("<br><span class=muted>last ok ${t(s.lastOkMs)}</span>")
                s.lastError?.let { append("<br><span class=warn>${esc(it)}</span>") }
                append("</td><td>${s.weight}</td><td>")
                append("""<form class="inline" method="post" action="/admin/notes/sources/${s.source.name}"><button class="secondary">${if (s.enabled) "Turn off" else "Turn on"}</button></form>""")
                append("</td></tr>")
            }
            append("</table>")
            val counts = picks.groupingBy { it.match.status }.eachCount()
            append("<p>${picks.size} picked Spotify songs: ${counts[MatchStatus.FOUND_SAVED] ?: 0} saved, ${counts[MatchStatus.REVIEW] ?: 0} to review, ${counts[MatchStatus.NOT_FOUND] ?: 0} not found, ${counts[MatchStatus.NOT_SEARCHED] ?: 0} not searched, ${counts[MatchStatus.HIDDEN] ?: 0} hidden.</p>")
            append("<p>Find all: ")
            if (fa.running) append("<b>running</b>, ${fa.done} / ${fa.total} done${fa.currentTitle?.let { " (now: ${esc(it)})" }.orEmpty()}")
            else append("idle${fa.finishedAtMs?.let { ", last run finished ${t(it)}: ${fa.done} searched" }.orEmpty()}")
            append(" &middot; ${fa.saved} saved, ${fa.review} to review, ${fa.notFound} not found</p>")
            if (!fa.running) append("""<form method="post" action="/admin/notes/find-all"><button class="secondary">Find notes for all picked songs</button></form>""")
            append("</div>")

            append("""<div class="card"><h2>Devices</h2><table><tr><th>Name</th><th>Paired</th><th>Last seen</th><th></th></tr>""")
            devices.forEach { d ->
                append("<tr><td>${esc(d.name)}<br><span class=\"muted code\">${esc(d.deviceId)}</span></td><td>${t(d.createdMs)}</td><td>${t(d.lastSeenMs)}</td><td>")
                if (d.revoked) append("<span class=muted>revoked</span>")
                else append("""<form class="inline" method="post" action="/admin/devices/${esc(d.deviceId)}/revoke"><button class="secondary">Revoke</button></form>""")
                append("</td></tr>")
            }
            if (devices.isEmpty()) append("<tr><td colspan=4 class=muted>No devices yet.</td></tr>")
            append("</table></div>")

            append("""<div class="card"><h2>MCP clients (OAuth)</h2><table><tr><th>Name</th><th>Registered</th><th>Last token</th><th></th></tr>""")
            clients.forEach { cl ->
                append("<tr><td>${esc(cl.clientName)}<br><span class=\"muted code\">${esc(cl.redirectUris.joinToString())}</span></td><td>${t(cl.createdMs)}</td><td>${t(cl.lastUsedMs)}</td><td>")
                if (cl.revoked) append("<span class=muted>revoked</span>")
                else append("""<form class="inline" method="post" action="/admin/clients/${esc(cl.clientId)}/revoke"><button class="secondary">Revoke</button></form>""")
                append("</td></tr>")
            }
            if (clients.isEmpty()) append("<tr><td colspan=4 class=muted>None yet. Add <code>${esc(c.mcpResource)}</code> as a custom connector in the Claude app.</td></tr>")
            append("</table></div>")
        },
    )
}
