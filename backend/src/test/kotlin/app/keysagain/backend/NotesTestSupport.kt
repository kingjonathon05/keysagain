package app.keysagain.backend

import app.keysagain.backend.notes.Downloaded
import app.keysagain.backend.notes.Fetcher
import app.keysagain.backend.notes.NotesCandidate
import app.keysagain.backend.notes.NotesConnector
import app.keysagain.backend.notes.NotesQuery
import app.keysagain.backend.notes.SourceException
import app.keysagain.model.NotesSource
import app.keysagain.model.midi.SmfEvent
import app.keysagain.model.midi.SmfFile
import app.keysagain.model.midi.SmfMeta
import app.keysagain.model.remote.NotesSearchEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicInteger

/** Synthetic MIDI files for backend tests. */
object TestMidi {
    /**
     * [seconds] of music at 120 bpm: a melody (and, with [chords], a left-hand triad every two beats) on [program].
     * [variant] changes one note so files differ by hash.
     */
    fun song(seconds: Int = 200, program: Int = 0, chords: Boolean = true, variant: Int = 0, base: Int = 72): ByteArray {
        val tpq = 480
        val beats = seconds * 2
        val events = ArrayList<SmfEvent>()
        events += SmfEvent(0, 1, 0xC0, program, 0)
        for (i in 0 until beats) {
            val p = base + listOf(0, 2, 4, 5, 7, 5, 4, 2)[i % 8] + if (i == 0) variant else 0
            events += SmfEvent(i * tpq.toLong(), 1, 0x90, p, 90)
            events += SmfEvent(i * tpq.toLong() + 400, 1, 0x80, p, 0)
            if (chords && i % 2 == 0) for (d in listOf(0, 4, 7)) {
                events += SmfEvent(i * tpq.toLong(), 1, 0x90, 48 + d, 70)
                events += SmfEvent(i * tpq.toLong() + 900, 1, 0x80, 48 + d, 0)
            }
        }
        events.sortWith(compareBy<SmfEvent> { it.tick }.thenBy { if (it.isNoteOff) 0 else 1 })
        val tempo = SmfMeta(0, 0, 0x51, byteArrayOf(0x07, 0xA1.toByte(), 0x20))
        return SmfFile(1, tpq, events, listOf(tempo)).toBytes()
    }
}

/**
 * A scripted connector. [listings] maps a query's clean title (lower case) to its candidates; [files] maps file URLs
 * to bytes. [gate], when set, holds the search until completed. [fail] makes the search throw like a broken parser.
 */
class FakeConnector(
    override val source: NotesSource,
    private val listings: Map<String, List<NotesCandidate>> = emptyMap(),
    private val files: Map<String, ByteArray> = emptyMap(),
    var gate: CompletableDeferred<Unit>? = null,
    var fail: String? = null,
) : NotesConnector {
    val searches = AtomicInteger()
    val downloads = AtomicInteger()
    override val robotsProbeUrls get() = listOf("https://${source.name.lowercase()}.fake.test/search")

    override suspend fun search(query: NotesQuery, fetch: Fetcher): List<NotesCandidate> {
        searches.incrementAndGet()
        gate?.await()
        fail?.let { throw SourceException(it) }
        return listings[query.cleanTitle.lowercase()].orEmpty()
    }

    override suspend fun download(candidate: NotesCandidate, fetch: Fetcher): Downloaded {
        downloads.incrementAndGet()
        val b = files[candidate.fileUrl] ?: throw SourceException("404")
        return Downloaded(b, candidate.fileUrl)
    }

    companion object {
        fun cand(source: NotesSource, title: String, artist: String?, url: String, rank: Int = 0) =
            NotesCandidate(source, title, artist, fileUrl = url, pageUrl = "$url.html", rank = rank)
    }
}

val notesJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

fun parseEvents(body: String): List<NotesSearchEvent> =
    body.lines().filter { it.isNotBlank() }.map { notesJson.decodeFromString(NotesSearchEvent.serializer(), it) }
