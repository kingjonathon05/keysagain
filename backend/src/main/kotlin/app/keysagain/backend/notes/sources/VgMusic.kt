package app.keysagain.backend.notes.sources

import app.keysagain.backend.notes.Downloaded
import app.keysagain.backend.notes.Fetcher
import app.keysagain.backend.notes.NotesCandidate
import app.keysagain.backend.notes.NotesConnector
import app.keysagain.backend.notes.NotesQuery
import app.keysagain.backend.notes.PageCache
import app.keysagain.backend.notes.SourceException
import app.keysagain.backend.notes.get
import app.keysagain.backend.notes.midi
import app.keysagain.model.NotesSource
import app.keysagain.songmatch.TextMatch
import org.jsoup.Jsoup

/**
 * vgmusic.com has no search page, only one listing page per console (`/music/console/<maker>/<system>/`): a table with
 * `tr.gameheader` rows naming the game, then one row per song with `<a href="<file>.mid">Song</a>`, file size and
 * sequencer (layout parsed 2026-12-06). The connector keeps those pages as a catalogue (30 days, see [PageCache]),
 * fetches at most [maxNewPagesPerSearch] missing pages during a search (the daily job fills the rest one at a time),
 * and searches it locally.
 */
class VgMusicConnector(
    private val pages: PageCache,
    private val base: String = "https://www.vgmusic.com",
    private val consolePaths: List<String> = DEFAULT_CONSOLES,
    private val maxNewPagesPerSearch: Int = 4,
) : NotesConnector {
    override val source = NotesSource.VGMUSIC
    override val robotsProbeUrls get() = listOf("$base${consolePaths.first()}", "$base${consolePaths.first()}test.mid")

    data class Entry(val game: String, val song: String, val fileUrl: String)

    override suspend fun search(query: NotesQuery, fetch: Fetcher): List<NotesCandidate> {
        var fetched = 0
        val entries = ArrayList<Entry>()
        for (path in consolePaths) {
            val url = base + path
            var html = pages.page(url, MAX_AGE_MS)
            if (html == null && fetched < maxNewPagesPerSearch) {
                fetched++
                html = fetchPage(url, fetch)
            }
            if (html != null) entries += parseConsole(html, url)
        }
        if (entries.isEmpty()) throw SourceException("VGMusic catalogue is empty (no console page could be read)")
        // Local search, so every fallback query is free: the best of the song name alone and game + song.
        val queries = query.variants().map { it.cleanTitle }.ifEmpty { listOf(query.cleanTitle) }
        return entries.asSequence()
            .map { e -> e to queries.maxOf { q -> maxOf(TextMatch.titleSimilarity(q, e.song), TextMatch.titleSimilarity(q, "${e.game} ${e.song}")) } }
            .filter { it.second >= 0.45 }
            .sortedByDescending { it.second }
            .take(30)
            .mapIndexed { i, (e, _) ->
                // The game goes in the artist slot: the scorer then matches the song name as the title and doesn't
                // count game words ("Clock Tower") towards a query like "Clocks".
                NotesCandidate(
                    source = NotesSource.VGMUSIC, title = e.song, artist = e.game.ifBlank { null },
                    fileUrl = e.fileUrl, pageUrl = e.fileUrl.substringBeforeLast('/') + "/", fileName = e.fileUrl.substringAfterLast('/'), rank = i,
                )
            }.toList()
    }

    override val handlesVariants: Boolean get() = true

    override suspend fun download(candidate: NotesCandidate, fetch: Fetcher): Downloaded = fetch.midi(candidate.fileUrl)

    /** Fills one missing catalogue page per call (the daily job calls this repeatedly, politely). */
    override suspend fun warmUp(fetch: Fetcher) {
        val missing = consolePaths.map { base + it }.firstOrNull { pages.page(it, MAX_AGE_MS) == null } ?: return
        fetchPage(missing, fetch)
    }

    fun missingPages(): Int = consolePaths.count { pages.page(base + it, MAX_AGE_MS) == null }

    private suspend fun fetchPage(url: String, fetch: Fetcher): String? {
        val res = fetch.get(url)
        if (!res.ok) return null
        val html = res.text()
        if (parseConsole(html, url).isEmpty()) throw SourceException("VGMusic's console page layout changed")
        pages.putPage(url, html)
        return html
    }

    companion object {
        const val MAX_AGE_MS = 30L * 24 * 3_600_000

        val DEFAULT_CONSOLES = listOf(
            "/music/console/nintendo/nes/", "/music/console/nintendo/snes/", "/music/console/nintendo/n64/",
            "/music/console/nintendo/gameboy/", "/music/console/nintendo/gba/", "/music/console/nintendo/gamecube/",
            "/music/console/nintendo/ds/", "/music/console/nintendo/wii/", "/music/console/nintendo/3ds/",
            "/music/console/nintendo/wiiu/", "/music/console/nintendo/switch/", "/music/console/sega/genesis/",
            "/music/console/sega/master/", "/music/console/sega/saturn/", "/music/console/sega/dreamcast/",
            "/music/console/sony/ps1/", "/music/console/sony/ps2/", "/music/console/sony/ps3/", "/music/console/sony/psp/",
            "/music/console/microsoft/xbox/", "/music/console/microsoft/xbox360/",
        )

        fun parseConsole(html: String, pageUrl: String): List<Entry> {
            val doc = Jsoup.parse(html, pageUrl)
            val out = ArrayList<Entry>()
            var game = ""
            for (tr in doc.select("tr")) {
                if (tr.hasClass("gameheader")) {
                    game = tr.text().trim()
                    continue
                }
                val a = tr.selectFirst("td a[href~=(?i)\\.mid$]") ?: continue
                val song = a.text().trim()
                val url = a.absUrl("href")
                if (song.isEmpty() || url.isEmpty()) continue
                out += Entry(game, song, url)
            }
            return out
        }
    }
}
