package app.keysagain.backend.notes

import app.keysagain.model.NotesSource
import app.keysagain.songmatch.TextMatch
import kotlinx.serialization.Serializable
import java.net.URLEncoder

/** What a search asks for: a title (or free text) and, when known, the artist. */
data class NotesQuery(val title: String, val artist: String? = null) {
    /** Title cleaned for a site's search box ("Clocks - Remastered 2008" -> "Clocks"). */
    val cleanTitle: String get() = TextMatch.searchText(title)
    val titleAndArtist: String get() = listOfNotNull(cleanTitle, artist?.let { TextMatch.splitArtists(it).firstOrNull() }).joinToString(" ")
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
