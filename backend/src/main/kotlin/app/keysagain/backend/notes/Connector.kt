package app.keysagain.backend.notes

import app.keysagain.model.NotesSource
import app.keysagain.songmatch.TextMatch
import kotlinx.serialization.Serializable
import java.net.URLEncoder

/** What a search asks for: a title (or free text) and, when known, the artist. */
data class NotesQuery(val title: String, val artist: String? = null) {
    /** Title cleaned for a site's search box ("Clocks - Remastered 2008" -> "Clocks", "Don't Stop" -> "Dont Stop"). */
    val cleanTitle: String get() = TextMatch.siteQuery(title)
    val titleAndArtist: String get() = listOfNotNull(cleanTitle, artist?.let { TextMatch.splitArtists(it).firstOrNull() }?.let(TextMatch::siteQuery)).joinToString(" ")

    /**
     * The queries to try on a site, best first. The sites match the search text literally against titles, so a query
     * that also names the artist ("let it be beatles") or carries an accent the site doesn't ("Gymnopedie" vs
     * "Gymnopédie") finds nothing. The first entry is this query; then, for free text (no [artist]), the two sides of an
     * explicit "Title - Artist" / "Title by Artist" and the text with one or two words dropped from the end or the start
     * (where an artist name usually sits); for a title + artist query, the artist alone (Mutopia and MidiWorld match
     * composers and artists too). An accented word also gives its stem before the accent ("Gymnopédie" -> "Gymnop").
     */
    fun variants(): List<NotesQuery> {
        val base = cleanTitle
        val out = LinkedHashSet<String>()
        out += base
        val typed = TextMatch.searchText(title)
        for (word in typed.split(' ')) {
            val stem = word.takeWhile { it.code < 128 }
            if (stem.length in 4 until word.length && word[stem.length].isLetter()) out += stem
        }
        if (artist.isNullOrBlank()) {
            SEPARATOR.split(typed).map(TextMatch::siteQuery).filter { it.isNotBlank() }.takeIf { it.size == 2 }?.let { out += it }
            val words = base.split(' ').filter { it.isNotEmpty() }
            for (k in 1..2) {
                if (words.size - k < 1) break
                out += words.dropLast(k).joinToString(" ")
                out += words.drop(k).joinToString(" ")
            }
        } else {
            TextMatch.splitArtists(artist).firstOrNull()?.let { out += TextMatch.siteQuery(it) }
        }
        return out.filter { v -> v.count(Char::isLetterOrDigit) >= 3 && v.lowercase().split(' ').any { it.isNotEmpty() && it !in FILLER } }
            .map { if (it == base) this else NotesQuery(it, artist) }
    }

    private companion object {
        val SEPARATOR = Regex("\\s+(?:[-–—]|by)\\s+", RegexOption.IGNORE_CASE)

        /** Words that never make a useful search on their own. */
        val FILLER = setOf("the", "a", "an", "of", "in", "on", "by", "and", "to", "it", "be", "is", "me", "you", "i", "my", "la", "le", "de")
    }
}

/** One file a source listed, in the common format every connector returns. [rank] = position in the site's listing. */
@Serializable
data class NotesCandidate(
    val source: NotesSource,
    val title: String,
    val artist: String? = null,
    /** Direct file URL, or the page to resolve it from when the listing doesn't show it. */
    val fileUrl: String,
    val pageUrl: String? = null,
    val fileName: String? = null,
    val licence: String? = null,
    val sheetMusicUrl: String? = null,
    val rank: Int = 0,
)

/** A downloaded MIDI file and the URL it finally came from. */
class Downloaded(val bytes: ByteArray, val url: String)

/**
 * One site. Connectors only parse: every request goes through the [Fetcher] they are handed (robots-checked, one at a
 * time per host, polite delay). A connector throws [SourceException] (or anything else) when the site changed; the
 * engine turns that into a failed source, never a failed search.
 */
interface NotesConnector {
    val source: NotesSource

    /** URLs representative of what this connector requests (search page, file download) for the robots status. */
    val robotsProbeUrls: List<String>

    suspend fun search(query: NotesQuery, fetch: Fetcher): List<NotesCandidate>

    /**
     * True when [search] already tries every [NotesQuery.variants] itself (a local catalogue); otherwise the engine
     * calls [search] once per variant until one finds a good match.
     */
    val handlesVariants: Boolean get() = false

    suspend fun download(candidate: NotesCandidate, fetch: Fetcher): Downloaded

    /** Optional background work (e.g. filling a catalogue), run by the daily job. */
    suspend fun warmUp(fetch: Fetcher) {}
}

/** Stored pages for connectors that search a downloaded catalogue (VGMusic). */
interface PageCache {
    fun page(url: String, maxAgeMs: Long): String?
    fun putPage(url: String, body: String)
}

fun urlEncode(s: String): String = URLEncoder.encode(s, Charsets.UTF_8)

fun ByteArray.isMidi(): Boolean = size >= 14 && this[0] == 'M'.code.toByte() && this[1] == 'T'.code.toByte() && this[2] == 'h'.code.toByte() && this[3] == 'd'.code.toByte()

/** Common download: GET, expect a MIDI file. */
suspend fun Fetcher.midi(url: String, headers: Map<String, String> = emptyMap()): Downloaded {
    val res = get(url, headers)
    if (!res.ok) throw SourceException("Download failed (${res.status})")
    if (!res.body.isMidi()) throw SourceException("The download isn't a MIDI file")
    return Downloaded(res.body, res.url)
}

/** Link-out only: MuseScore's own search page. */
object MuseScore {
    fun searchUrl(query: String): String = "https://musescore.com/sheetmusic?text=" + urlEncode(query.trim())
}
