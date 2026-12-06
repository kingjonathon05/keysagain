package app.keysagain.backend.admin

import app.keysagain.backend.BACKEND_VERSION
import app.keysagain.backend.Backend
import app.keysagain.backend.sync.RecordType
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
            get { call.respondHtml(withContext(Dispatchers.IO) { adminPage(b, null) }) }
            post("/pair-code") {
                if (!call.sameOrigin()) return@post call.respondHtml(page("Forbidden", "<h1>Forbidden</h1>"), HttpStatusCode.Forbidden)
                val code = withContext(Dispatchers.IO) { b.auth.newPairCode() }
                call.respondHtml(withContext(Dispatchers.IO) { adminPage(b, code) })
            }
            post("/devices/{id}/revoke") {
                if (!call.sameOrigin()) return@post call.respondHtml(page("Forbidden", "<h1>Forbidden</h1>"), HttpStatusCode.Forbidden)
                withContext(Dispatchers.IO) { b.auth.revokeDevice(call.parameters["id"]!!) }
                call.respondRedirect("/admin")
            }
            post("/clients/{id}/revoke") {
                if (!call.sameOrigin()) return@post call.respondHtml(page("Forbidden", "<h1>Forbidden</h1>"), HttpStatusCode.Forbidden)
                withContext(Dispatchers.IO) { b.auth.revokeClient(call.parameters["id"]!!) }
                call.respondRedirect("/admin")
            }
            post("/spotify/import") {
                if (!call.sameOrigin()) return@post call.respondHtml(page("Forbidden", "<h1>Forbidden</h1>"), HttpStatusCode.Forbidden)
                withContext(Dispatchers.IO) { b.spotify.startImport() }
                call.respondRedirect("/admin")
            }
        }
    }
}

/** Basic auth is sent automatically by browsers, so refuse cross-site form posts. */
private fun ApplicationCall.sameOrigin(): Boolean {
    if (request.headers["Sec-Fetch-Site"]?.let { it != "same-origin" && it != "none" } == true) return false
    val origin = request.headers["Origin"] ?: return true
    return runCatching { URI(origin).host }.getOrNull() == request.host()
}

private fun adminPage(b: Backend, newCode: String?): String {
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
${if (sp.connected) "<br><span class=muted>${sp.importedSongs} songs, last import ${t(sp.lastImportMs)}${if (sp.importing) " (importing now)" else ""}</span>" else ""}
${sp.lastError?.let { "<br><span class=warn>${esc(it)}</span>" }.orEmpty()}</td></tr>
<tr><th>OMR (Audiveris)</th><td>${yes(b.omr.available, "available", "not available (set AUDIVERIS_PATH)")}</td></tr>
<tr><th>Synced data</th><td>${b.records.count(RecordType.SESSION)} sessions, ${b.records.count(RecordType.PLAN)} plans, ${b.records.count(RecordType.SONG)} songs, ${b.records.count(RecordType.REVIEW)} review items</td></tr>
<tr><th>Data dir</th><td><code>${esc(c.dataDir.toString())}</code></td></tr>
</table>""")
            if (sp.connected) append("""<form method="post" action="/admin/spotify/import"><p><button class="secondary">Re-import Spotify now</button></p></form>""")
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
