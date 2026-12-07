package app.keysagain.backend.notes.sources

import app.keysagain.backend.notes.Downloaded
import app.keysagain.backend.notes.Fetcher
import app.keysagain.backend.notes.NotesCandidate
import app.keysagain.backend.notes.NotesConnector
import app.keysagain.backend.notes.NotesQuery
import app.keysagain.backend.notes.SourceException
import app.keysagain.backend.notes.get
import app.keysagain.backend.notes.midi
import app.keysagain.backend.notes.urlEncode
import app.keysagain.model.NotesSource
import io.ktor.http.HttpHeaders
import org.jsoup.Jsoup

/**
 * freemidi.org. Search `/search?q=` shows cards: `h5.card-title a[href=download3-<id>-<slug>]` with the title and
 * `.card-text a[href=/artist-…]` with the artist. The song page has `a#downloadmidi[href=getter-<id>]`, which only
 * serves the file with the page's PHPSESSID cookie and the page as Referer (layout parsed 2026-12-06).
 */
class FreeMidiConnector(private val base: String = "https://freemidi.org") : NotesConnector {
    override val source = NotesSource.FREEMIDI
    override val robotsProbeUrls get() = listOf("$base/search?q=test", "$base/download3-1-test", "$base/getter-1")

    override suspend fun search(query: NotesQuery, fetch: Fetcher): List<NotesCandidate> {
        val res = fetch.get("$base/search?q=${urlEncode(query.cleanTitle)}")
        if (!res.ok) throw SourceException("FreeMidi search answered ${res.status}")
        return parseSearch(res.text(), base)
    }

    override suspend fun download(candidate: NotesCandidate, fetch: Fetcher): Downloaded {
        val pageUrl = candidate.pageUrl ?: throw SourceException("FreeMidi result without a song page")
        val page = fetch.get(pageUrl)
        if (!page.ok) throw SourceException("FreeMidi song page answered ${page.status}")
        val cookie = page.headerAll(HttpHeaders.SetCookie).mapNotNull { it.substringBefore(';').trim().takeIf { c -> '=' in c } }.joinToString("; ")
        val getter = parseGetter(page.text(), base) ?: candidate.fileUrl
        val headers = buildMap {
            put(HttpHeaders.Referrer, pageUrl)
            if (cookie.isNotEmpty()) put(HttpHeaders.Cookie, cookie)
        }
        return fetch.midi(getter, headers)
    }

    companion object {
        private val DETAIL = Regex("download3-(\\d+)-[^/?#]*")

        fun parseSearch(html: String, base: String = "https://freemidi.org"): List<NotesCandidate> {
            val doc = Jsoup.parse(html, "$base/")
            val out = ArrayList<NotesCandidate>()
            val seen = HashSet<String>()
            for (card in doc.select("div.card")) {
                val link = card.selectFirst(".card-title a[href]") ?: continue
                val m = DETAIL.find(link.attr("href")) ?: continue
                val id = m.groupValues[1]
                if (!seen.add(id)) continue
                val title = demojibake(link.attr("title").ifBlank { link.text() }.trim())
                val artist = card.selectFirst(".card-text a[href*=artist-]")?.text()?.trim()?.takeIf { it.isNotEmpty() }?.let(::demojibake)
                out += NotesCandidate(
                    source = NotesSource.FREEMIDI,
                    title = title,
                    artist = artist,
                    fileUrl = "$base/getter-$id",
                    pageUrl = "$base/${m.value}",
                    rank = out.size,
                )
            }
            if (out.isEmpty() && doc.selectFirst("input[name=q]") == null && doc.select("h1, h2").none { it.text().contains("Search", true) || it.text().contains("Songs", true) }) {
                throw SourceException("FreeMidi's search page layout changed")
            }
            return out
        }

        /**
         * Some FreeMidi titles are stored double-encoded (UTF-8 read as Windows-1252, "Nakedâ€¦"); undo that when the
         * text looks like it and the repair is clean.
         */
        fun demojibake(s: String): String {
            if (!MOJIBAKE.containsMatchIn(s)) return s
            val cp1252 = charset("windows-1252")
            val bytes = s.toByteArray(cp1252)
            if (String(bytes, cp1252) != s) return s
            val fixed = String(bytes, Charsets.UTF_8)
            return if ('�' in fixed || fixed.length >= s.length) s else fixed
        }

        private val MOJIBAKE = Regex("[ÃÂâ][\u0080-¿‘-›€]")

        fun parseGetter(html: String, base: String = "https://freemidi.org"): String? {
            val a = Jsoup.parse(html, "$base/").selectFirst("a#downloadmidi[href], a[href^=getter-], a[href^=/getter-]") ?: return null
            return a.absUrl("href").ifBlank { null }
        }
    }
}
