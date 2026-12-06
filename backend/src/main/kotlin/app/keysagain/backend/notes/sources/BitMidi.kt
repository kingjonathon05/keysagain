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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jsoup.Jsoup

/**
 * bitmidi.com. Search page `/search?q=` lists result links (`<a href="/<slug>-mid" title="<file name>">`) and embeds the
 * page state as `window.initStore = {...}` whose `data.midis[slug].downloadUrl` is the file (`/uploads/<id>.mid`).
 * Note: BitMidi's robots.txt disallows `/uploads/` for all agents, so the polite fetcher refuses the downloads and the
 * source reports that instead of results (layout parsed 2026-12-06).
 */
class BitMidiConnector(private val base: String = "https://bitmidi.com") : NotesConnector {
    override val source = NotesSource.BITMIDI
    override val robotsProbeUrls get() = listOf("$base/search?q=test", "$base/uploads/1.mid")

    override suspend fun search(query: NotesQuery, fetch: Fetcher): List<NotesCandidate> {
        val res = fetch.get("$base/search?q=${urlEncode(query.titleAndArtist)}")
        if (!res.ok) throw SourceException("BitMidi search answered ${res.status}")
        return parseSearch(res.text(), base)
    }

    override suspend fun download(candidate: NotesCandidate, fetch: Fetcher): Downloaded {
        if (candidate.fileUrl.endsWith(".mid", ignoreCase = true)) return fetch.midi(candidate.fileUrl)
        // Listing without the embedded state: find the file link on the song page.
        val page = fetch.get(candidate.pageUrl ?: candidate.fileUrl)
        if (!page.ok) throw SourceException("BitMidi page answered ${page.status}")
        val href = Regex("/uploads/\\d+\\.mid").find(page.text())?.value ?: throw SourceException("No download link on the BitMidi page")
        return fetch.midi(base + href)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val SLUG_HREF = Regex("^/([a-z0-9][a-z0-9_.-]*-mid)$")

        fun parseSearch(html: String, base: String = "https://bitmidi.com"): List<NotesCandidate> {
            val doc = Jsoup.parse(html, base)
            val store = doc.select("script").map { it.data() }.firstOrNull { "initStore" in it }?.let { script ->
                val start = script.indexOf('{', script.indexOf("initStore"))
                val end = script.lastIndexOf('}')
                if (start < 0 || end <= start) null else runCatching { json.parseToJsonElement(script.substring(start, end + 1)).jsonObject }.getOrNull()
            }
            val midis = (store?.get("data") as? JsonObject)?.get("midis") as? JsonObject
            val seen = LinkedHashSet<String>()
            val out = ArrayList<NotesCandidate>()
            for (a in doc.select("a[href]")) {
                val slug = SLUG_HREF.find(a.attr("href"))?.groupValues?.get(1) ?: continue
                if (!seen.add(slug)) continue
                val m = midis?.get(slug) as? JsonObject
                val name = m?.get("name")?.jsonPrimitive?.contentOrNull ?: a.attr("title").ifBlank { a.text() }
                if (name.isBlank()) continue
                val download = m?.get("downloadUrl")?.jsonPrimitive?.contentOrNull
                val page = "$base/$slug"
                out += NotesCandidate(
                    source = NotesSource.BITMIDI,
                    title = name.replace(Regex("\\.(mid|midi|kar)$", RegexOption.IGNORE_CASE), "").trim(),
                    fileUrl = download?.let { if (it.startsWith("http")) it else base + it } ?: page,
                    pageUrl = page,
                    fileName = name,
                    rank = out.size,
                )
            }
            if (out.isEmpty() && doc.select("h1").none { it.text().contains("Search for", ignoreCase = true) }) {
                throw SourceException("BitMidi's search page layout changed")
            }
            return out
        }
    }
}
