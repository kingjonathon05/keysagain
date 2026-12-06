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
import org.jsoup.Jsoup

/**
 * mutopiaproject.org. `cgibin/make-table.cgi?searchingfor=` returns one `table.result-table` per piece: title, "by
 * Composer (dates)", instrument, licence link, `piece-info.cgi?id=` and links to the `.mid`, `.ly` and A4/Letter PDFs
 * (layout parsed 2026-12-06). Pieces published only as a zip of MIDI movements are skipped.
 */
class MutopiaConnector(private val base: String = "https://www.mutopiaproject.org") : NotesConnector {
    override val source = NotesSource.MUTOPIA
    override val robotsProbeUrls get() = listOf("$base/cgibin/make-table.cgi?searchingfor=test", "$base/ftp/test/test.mid")

    override suspend fun search(query: NotesQuery, fetch: Fetcher): List<NotesCandidate> {
        val res = fetch.get("$base/cgibin/make-table.cgi?searchingfor=${urlEncode(query.cleanTitle)}")
        if (!res.ok) throw SourceException("Mutopia search answered ${res.status}")
        return parseSearch(res.text(), base)
    }

    override suspend fun download(candidate: NotesCandidate, fetch: Fetcher): Downloaded = fetch.midi(candidate.fileUrl)

    companion object {
        fun parseSearch(html: String, base: String = "https://www.mutopiaproject.org"): List<NotesCandidate> {
            val doc = Jsoup.parse(html, "$base/cgibin/")
            val out = ArrayList<NotesCandidate>()
            for (t in doc.select("table.result-table")) {
                val cells = t.select("td")
                val title = cells.firstOrNull()?.text()?.trim().orEmpty()
                val mid = t.selectFirst("a[href$=.mid]")?.absUrl("href")?.takeIf { it.isNotEmpty() } ?: continue
                if (title.isEmpty()) continue
                val composer = cells.getOrNull(1)?.text()?.trim()?.removePrefix("by ")?.replace(Regex("\\s*\\([^)]*\\)\\s*$"), "")?.trim()
                val instrument = cells.getOrNull(4)?.text()?.trim()?.removePrefix("for ")?.takeIf { it.isNotEmpty() }
                val licence = t.selectFirst("a[href*=legal.html]")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                val info = t.selectFirst("a[href*=piece-info.cgi]")?.absUrl("href")?.takeIf { it.isNotEmpty() }
                val pdf = (t.selectFirst("a[href$=-a4.pdf]") ?: t.selectFirst("a[href$=.pdf]"))?.absUrl("href")?.takeIf { it.isNotEmpty() }
                out += NotesCandidate(
                    source = NotesSource.MUTOPIA,
                    title = if (instrument != null && !title.contains(instrument, true)) "$title (for $instrument)" else title,
                    artist = composer?.takeIf { it.isNotEmpty() },
                    fileUrl = mid,
                    pageUrl = info,
                    fileName = mid.substringAfterLast('/'),
                    licence = licence,
                    sheetMusicUrl = pdf ?: info,
                    rank = out.size,
                )
            }
            if (out.isEmpty() && doc.selectFirst("table.outer-table, .alert") == null) throw SourceException("Mutopia's results page layout changed")
            return out
        }
    }
}
