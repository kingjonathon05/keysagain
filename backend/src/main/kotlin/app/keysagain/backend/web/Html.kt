package app.keysagain.backend.web

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondText

fun esc(s: String?): String = buildString {
    s ?: return@buildString
    for (c in s) when (c) {
        '<' -> append("&lt;"); '>' -> append("&gt;"); '&' -> append("&amp;"); '"' -> append("&quot;"); '\'' -> append("&#39;")
        else -> append(c)
    }
}

/** Minimal, dependency-free page shell for the login, admin and Spotify pages. */
fun page(title: String, body: String): String = """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${esc(title)}</title>
<style>
:root{--bg:#FBF8F2;--fg:#1B1D24;--muted:#4A4D57;--card:#FFFDF9;--line:#E4DDD0;--accent:#3B4BA8;--warn:#D64545;--ok:#2E9E5B}
@media (prefers-color-scheme:dark){:root{--bg:#111217;--fg:#ECEAE4;--muted:#C4C3BD;--card:#181A20;--line:#2A2D36;--accent:#9AA8FF;--warn:#FF6B6B;--ok:#4CC97E}}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--fg);font:16px/1.5 -apple-system,system-ui,sans-serif}
main{max-width:760px;margin:0 auto;padding:24px 16px}h1{font-family:Georgia,serif;font-weight:600;margin:0 0 16px}
h2{font-family:Georgia,serif;font-weight:600;font-size:1.15rem;margin:0 0 8px}
.card{background:var(--card);border:1px solid var(--line);border-radius:12px;padding:16px;margin:0 0 16px}
.muted{color:var(--muted)}.ok{color:var(--ok)}.warn{color:var(--warn)}
input[type=password],input[type=text]{width:100%;padding:10px 12px;border-radius:8px;border:1px solid var(--line);background:var(--bg);color:var(--fg);font-size:16px}
button{background:var(--accent);color:#fff;border:0;border-radius:8px;padding:10px 16px;font-size:15px;cursor:pointer}
button.secondary{background:transparent;color:var(--accent);border:1px solid var(--line)}
table{width:100%;border-collapse:collapse;font-size:14px}td,th{text-align:left;padding:6px 4px;border-bottom:1px solid var(--line);vertical-align:top}
code,.code{font-family:ui-monospace,Menlo,monospace;font-size:14px}.big{font-size:2rem;letter-spacing:.1em}
form.inline{display:inline}
</style></head><body><main>$body</main></body></html>"""

suspend fun ApplicationCall.respondHtml(html: String, status: HttpStatusCode = HttpStatusCode.OK) {
    response.header("X-Frame-Options", "DENY")
    response.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'")
    response.header("Referrer-Policy", "no-referrer")
    response.header("Cache-Control", "no-store")
    respondText(html, ContentType.Text.Html.withParameter("charset", "utf-8"), status)
}

/** Best-effort client address: Cloudflare's header first (the tunnel always sets it), then X-Forwarded-For. */
fun ApplicationCall.clientIp(): String =
    request.headers["CF-Connecting-IP"]
        ?: request.headers["X-Forwarded-For"]?.substringBefore(',')?.trim()
        ?: request.local.remoteAddress
