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
import org.jsoup.nodes.TextNode

/**
 * midiworld.com. Search `/search/?q=` lists `<li>Title (Artist) - <a href="…/download/<id>">download</a></li>`
 * inside `#page`; `/download/<id>` serves the file directly (layout parsed 2026-12-06).
 */
class MidiWorldConnector(private val base: String = "https://www.midiworld.com") : NotesConnector {
    override val source = NotesSource.MIDIWORLD
    override val robotsProbeUrls get() = listOf("$base/search/?q=test", "$base/download/1")

    override suspend fun search(query: NotesQuery, fetch: Fetcher): List<NotesCandidate> {
        val res = fetch.get("$base/search/?q=${urlEncode(query.cleanTitle)}")
        if (!res.ok) throw SourceException("MidiWorld search answered ${res.status}")
        return parseSearch(res.text(), base)
    }

    override suspend fun download(candidate: NotesCandidate, fetch: Fetcher): Downloaded = fetch.midi(candidate.fileUrl)

    companion object {
        private val TITLE_ARTIST = Regex("^(.*?)\\s*\\(([^()]*)\\)\\s*$")

        fun parseSearch(html: String, base: String = "https://www.midiworld.com"): List<NotesCandidate> {
            val doc = Jsoup.parse(html, "$base/")
            val out = ArrayList<NotesCandidate>()
            for (li in doc.select("li:has(a[href*=/download/])")) {
                val a = li.selectFirst("a[href*=/download/]") ?: continue
                val label = li.childNodes().filterIsInstance<TextNode>().joinToString(" ") { it.text() }
                    .replace(Regex("\\s+"), " ").trim().removeSuffix("-").trim()
                if (label.isEmpty()) continue
                val m = TITLE_ARTIST.find(label)
                val (title, artist) = when {
                    m == null -> label to null
                    m.groupValues[1].isBlank() -> m.groupValues[2].trim() to null
                    else -> m.groupValues[1].trim() to m.groupValues[2].trim().ifEmpty { null }
                }
                out += NotesCandidate(NotesSource.MIDIWORLD, title, artist, fileUrl = a.absUrl("href"), rank = out.size)
            }
            if (out.isEmpty() && doc.selectFirst("#page, h3") == null) throw SourceException("MidiWorld's search page layout changed")
            return out
        }
    }
}
