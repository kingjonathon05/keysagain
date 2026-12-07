package app.keysagain.backend.notes.sources

import app.keysagain.backend.notes.Downloaded
import app.keysagain.backend.notes.Fetcher
import app.keysagain.backend.notes.NotesCandidate
import app.keysagain.backend.notes.NotesConnector
import app.keysagain.backend.notes.NotesQuery
import app.keysagain.backend.notes.SourceException
import app.keysagain.backend.notes.get
import app.keysagain.backend.notes.midi
import app.keysagain.model.NotesSource
import org.jsoup.Jsoup

/**
 * midis101.com. Search `/search/<words>` (path segment, words matched separately, so "bohemian rhapsody queen" works)
 * lists `table td a[href=/free-midi/<id>-<slug>]` whose text is the uploader's file name ("Beatles Letitbe", "Yiruma
 * River Flows In You (Multitrack)"); `/download/<id>-<slug>` serves the file directly. No results: a "Sorry, we could not
 * find any MIDI Files" paragraph. robots.txt only disallows `/wp-admin/` and `/admin/` (layout parsed 2026-12-07).
 */
class Midis101Connector(private val base: String = "https://midis101.com") : NotesConnector {
    override val source = NotesSource.MIDIS101
    override val robotsProbeUrls get() = listOf("$base/search/test", "$base/download/1-test")

    override suspend fun search(query: NotesQuery, fetch: Fetcher): List<NotesCandidate> {
        val res = fetch.get("$base/search/${pathSegment(query.cleanTitle)}")
        if (!res.ok) throw SourceException("Midis101 search answered ${res.status}")
        return parseSearch(res.text(), base)
    }

    override suspend fun download(candidate: NotesCandidate, fetch: Fetcher): Downloaded = fetch.midi(candidate.fileUrl)

    companion object {
        private val DETAIL = Regex("^/free-midi/(\\d+-[^/?#]*)$")

        /** The query as one URL path segment (spaces as %20, never '+'). */
        fun pathSegment(s: String): String = java.net.URLEncoder.encode(s.trim(), Charsets.UTF_8).replace("+", "%20")

        fun parseSearch(html: String, base: String = "https://midis101.com"): List<NotesCandidate> {
            val doc = Jsoup.parse(html, "$base/")
            val out = ArrayList<NotesCandidate>()
            val seen = HashSet<String>()
            for (a in doc.select("table td a[href^=/free-midi/]")) {
                val slug = DETAIL.find(a.attr("href"))?.groupValues?.get(1) ?: continue
                if (!seen.add(slug)) continue
                val name = a.text().replace(Regex("\\s+"), " ").trim()
                if (name.isEmpty()) continue
                out += NotesCandidate(
                    source = NotesSource.MIDIS101,
                    title = name,
                    artist = null,
                    fileUrl = "$base/download/$slug",
                    pageUrl = "$base/free-midi/$slug",
                    fileName = slug.substringAfter('-').replace('-', ' '),
                    rank = out.size,
                )
            }
            if (out.isEmpty() && !html.contains("could not find any MIDI", ignoreCase = true) && doc.selectFirst("table") == null) {
                throw SourceException("Midis101's search page layout changed")
            }
            return out
        }
    }
}
