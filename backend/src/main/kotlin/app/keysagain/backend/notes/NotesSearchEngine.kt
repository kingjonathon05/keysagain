package app.keysagain.backend.notes

import app.keysagain.model.Difficulty
import app.keysagain.model.NotesSearchResult
import app.keysagain.model.NotesSource
import app.keysagain.model.remote.NotesSearchEvent
import app.keysagain.songmatch.MatchScorer
import app.keysagain.songmatch.MidiAnalyzer
import app.keysagain.songmatch.QualityCheck
import app.keysagain.songmatch.TextMatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

data class NotesSearchRequest(
    val q: String,
    val artist: String? = null,
    val durationMs: Long? = null,
    /** null = every enabled automatic source. */
    val sources: Set<NotesSource>? = null,
    val low: Int = 36,
    val high: Int = 96,
    val pianoOnly: Boolean = false,
    val difficulty: Difficulty? = null,
)

/** All results of a search after merges, best first, plus which sources failed. */
data class NotesSearchOutcome(val results: List<NotesSearchResult>, val sourceErrors: Map<NotesSource, String>, val fromCache: Boolean)

/**
 * Runs a search across the sources in parallel (each source's requests still go one at a time through its host's
 * polite queue): listing (cached 30 days per normalised query) -> best [perSourceCap] candidates by listing text ->
 * download (cached 30 days) -> quality checks -> score -> merge identical files. A source that throws only fails itself.
 */
class NotesSearchEngine(
    private val connectors: List<NotesConnector>,
    private val fetcher: Fetcher,
    private val store: NotesStore,
    private val clock: () -> Long,
    private val perSourceCap: Int = 8,
    /** Site search requests per source and search, fallback queries included. */
    private val maxSiteQueries: Int = 5,
    private val sourceTimeoutMs: Long = 240_000,
) {
    private val log = LoggerFactory.getLogger("notes.search")

    fun connector(source: NotesSource) = connectors.firstOrNull { it.source == source }

    val allConnectors: List<NotesConnector> get() = connectors

    fun enabledSources(): Set<NotesSource> = store.sources().filter { it.enabled && connector(it.source) != null }.map { it.source }.toSet()

    fun storedResult(id: String): NotesSearchResult? = store.result(id)?.first

    fun search(req: NotesSearchRequest): Flow<NotesSearchEvent> = channelFlow {
        val merger = Merger()
        val allCached = AtomicBoolean(true)
        val rows = store.sources().associateBy { it.source }
        val wanted = connectors.filter { req.sources == null || it.source in req.sources }
        val jobs = wanted.map { c ->
            launch {
                val row = rows[c.source]
                if (row == null || !row.enabled) {
                    send(NotesSearchEvent.SourceDone(c.source, 0, "Switched off in settings"))
                    return@launch
                }
                runSource(c, row.weight, req, merger, allCached, this@channelFlow)
            }
        }
        jobs.forEach { it.join() }
        send(NotesSearchEvent.Done(merger.total(), allCached.get(), MuseScore.searchUrl(listOfNotNull(req.q, req.artist).joinToString(" "))))
    }.flowOn(Dispatchers.IO)

    /** Collects a whole search (find-all, MCP). */
    suspend fun searchAll(req: NotesSearchRequest): NotesSearchOutcome {
        val byId = LinkedHashMap<String, NotesSearchResult>()
        val errors = HashMap<NotesSource, String>()
        var fromCache = false
        search(req).collect { ev ->
            when (ev) {
                is NotesSearchEvent.Result -> byId[ev.result.id] = ev.result
                is NotesSearchEvent.Merged -> {
                    byId.remove(ev.removedId)
                    byId[ev.intoId]?.let { r -> if (ev.source != r.source && ev.source !in r.alsoOn) byId[r.id] = r.copy(alsoOn = r.alsoOn + ev.source) }
                }
                is NotesSearchEvent.SourceDone -> ev.error?.let { errors[ev.source] = it }
                is NotesSearchEvent.Done -> fromCache = ev.fromCache
            }
        }
        return NotesSearchOutcome(byId.values.sortedByDescending { it.matchScore }, errors, fromCache)
    }

    private suspend fun runSource(
        c: NotesConnector, weight: Int, req: NotesSearchRequest, merger: Merger, allCached: AtomicBoolean, out: SendChannel<NotesSearchEvent>,
    ) {
        var sent = 0
        // fromCache: every source that answered did so from the 30-day cache (failed sources don't count).
        var cachedHere = true
        try {
            withTimeout(sourceTimeoutMs) {
                val key = listingKey(req.q, req.artist)
                val listing = withContext(Dispatchers.IO) { store.listing(c.source, key) } ?: run {
                    cachedHere = false
                    listingFor(c, req).also { withContext(Dispatchers.IO) { store.putListing(c.source, key, it) } }
                }
                val top = listing
                    .map { it to MatchScorer.textScore(req.q, req.artist, candidateText(it), it.artist, it.fileName) }
                    // A listing can hold unrelated songs (an artist-wide fallback search): don't download those.
                    .filter { it.second.title >= MIN_TITLE_POINTS }
                    .sortedWith(compareByDescending<Pair<NotesCandidate, MatchScorer.TextScore>> { it.second.total }.thenBy { it.first.rank })
                    .take(perSourceCap)
                    .map { it.first }
                var robotsBlocked = 0
                var failed = 0
                var lastError: String? = null
                for (cand in top) {
                    val file = try {
                        fileFor(cand) { cachedHere = false }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RobotsDisallowedException) {
                        robotsBlocked++; lastError = e.message; continue
                    } catch (e: Exception) {
                        failed++; lastError = e.message ?: e.javaClass.simpleName; continue
                    }
                    val result = buildResult(req, cand, file, weight) ?: continue
                    withContext(Dispatchers.IO) { store.putResult(result, cand) }
                    for (ev in merger.add(result)) {
                        when (ev) {
                            is NotesSearchEvent.Result -> {
                                sent++
                                withContext(Dispatchers.IO) { store.putResult(ev.result, cand) }
                            }
                            is NotesSearchEvent.Merged -> if (ev.intoId != result.id) withContext(Dispatchers.IO) {
                                // The earlier result stays; remember the extra source on it.
                                store.result(ev.intoId)?.let { (r0, c0) -> store.putResult(r0.copy(alsoOn = (r0.alsoOn + ev.source).distinct()), c0) }
                            }
                            else -> {}
                        }
                        out.send(ev)
                    }
                }
                val error = when {
                    top.isNotEmpty() && robotsBlocked == top.size -> "robots.txt doesn't allow downloading files from ${c.source.label}"
                    top.isNotEmpty() && robotsBlocked + failed == top.size -> "Couldn't download any file: $lastError"
                    else -> null
                }
                withContext(Dispatchers.IO) { store.markSource(c.source, error) }
                if (!cachedHere) allCached.set(false)
                out.send(NotesSearchEvent.SourceDone(c.source, sent, error))
            }
        } catch (e: TimeoutCancellationException) {
            fail(c, sent, "Timed out", out)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.info("{} failed: {}", c.source, e.toString())
            fail(c, sent, e.message ?: e.javaClass.simpleName, out)
        }
    }

    /**
     * The site's listing for [req]: the query as given, then its [NotesQuery.variants] (one site request each, through
     * the polite queue) until a listing holds a good title match or [maxSiteQueries] requests were made. Listings are
     * merged (first listing first). A failing fallback request ends the loop with what was found; only a failing
     * first request fails the source.
     */
    private suspend fun listingFor(c: NotesConnector, req: NotesSearchRequest): List<NotesCandidate> {
        val query = NotesQuery(req.q, req.artist)
        if (c.handlesVariants) return c.search(query, fetcher)
        val variants = query.variants().ifEmpty { listOf(query) }.take(maxSiteQueries)
        val merged = LinkedHashMap<String, NotesCandidate>()
        for ((i, v) in variants.withIndex()) {
            val found = try {
                c.search(v, fetcher)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (i == 0) throw e
                log.info("{} fallback query '{}' failed: {}", c.source, v.title, e.toString())
                break
            }
            for (cand in found) merged.putIfAbsent(cand.fileUrl, cand.copy(rank = merged.size))
            val good = merged.values.any { MatchScorer.textScore(req.q, req.artist, candidateText(it), it.artist, it.fileName).title >= GOOD_TITLE_POINTS }
            if (good) break
        }
        return merged.values.toList()
    }

    private suspend fun fail(c: NotesConnector, sent: Int, msg: String, out: SendChannel<NotesSearchEvent>) {
        withContext(Dispatchers.IO) { store.markSource(c.source, msg) }
        out.send(NotesSearchEvent.SourceDone(c.source, sent, msg))
    }

    /** The candidate's file from the 30-day cache, or downloaded now through the polite queue. */
    suspend fun fileFor(cand: NotesCandidate, onDownload: () -> Unit = {}): Downloaded {
        withContext(Dispatchers.IO) { store.cachedFile(cand.fileUrl) }?.let { return it }
        onDownload()
        val c = connector(cand.source) ?: throw SourceException("No connector for ${cand.source}")
        val file = c.download(cand, fetcher)
        if (!file.bytes.isMidi()) throw SourceException("The download isn't a MIDI file")
        withContext(Dispatchers.IO) { store.putFile(cand.fileUrl, file) }
        return file
    }

    private fun buildResult(req: NotesSearchRequest, cand: NotesCandidate, file: Downloaded, weight: Int): NotesSearchResult? {
        val pass = MidiAnalyzer.check(file.bytes, req.low, req.high) as? QualityCheck.Pass ?: return null
        val a = pass.analysis
        if (req.pianoOnly && a.tracks.none { it.isPianoLike && !it.isDrums }) return null
        if (req.difficulty != null && a.difficulty != req.difficulty) return null
        val breakdown = MatchScorer.score(req.q, req.artist, req.durationMs, candidateText(cand), cand.artist, cand.fileName, a, cand.source, weight)
        return NotesSearchResult(
            id = resultId(cand.source, file.url),
            query = listOfNotNull(req.q, req.artist).joinToString(" — "),
            source = cand.source,
            title = cand.title,
            artist = cand.artist,
            fileUrl = file.url,
            pageUrl = cand.pageUrl,
            durationSec = a.durationSec,
            trackCount = a.tracks.size,
            tracks = a.tracks,
            matchScore = breakdown.total.coerceIn(0, 100),
            breakdown = breakdown,
            difficulty = a.difficulty,
            fileHash = a.fileHash,
            transposeOctaves = pass.transposeOctaves,
            sheetMusicUrl = cand.sheetMusicUrl,
            licence = cand.licence,
            cachedUntilMs = clock() + NotesStore.TTL_MS,
        )
    }

    /** Identical files (same sha-256) from several sources become one result: the better score stays. */
    private class Merger {
        private val lock = Mutex()
        private val byHash = HashMap<String, NotesSearchResult>()

        suspend fun total() = lock.withLock { byHash.size }

        suspend fun add(r: NotesSearchResult): List<NotesSearchEvent> = lock.withLock {
            val existing = byHash[r.fileHash]
            when {
                existing == null -> {
                    byHash[r.fileHash] = r
                    listOf(NotesSearchEvent.Result(r))
                }
                existing.id == r.id -> emptyList()
                r.matchScore > existing.matchScore -> {
                    val winner = r.copy(alsoOn = (r.alsoOn + existing.alsoOn + existing.source).distinct() - r.source)
                    byHash[r.fileHash] = winner
                    listOf(NotesSearchEvent.Result(winner), NotesSearchEvent.Merged(existing.id, winner.id, existing.source))
                }
                else -> {
                    byHash[r.fileHash] = existing.copy(alsoOn = (existing.alsoOn + r.source).distinct() - existing.source)
                    listOf(NotesSearchEvent.Merged(r.id, existing.id, r.source))
                }
            }
        }
    }

    companion object {
        /** Listing text the scorer sees: title plus the listed artist (artist words are discounted where they don't belong). */
        fun candidateText(c: NotesCandidate) = listOfNotNull(c.title, c.artist).joinToString(" ")

        fun queryKey(q: String, artist: String?) = TextMatch.normalizeTitle(q) + "|" + (artist?.let { TextMatch.normalizeArtist(it) } ?: "")

        /**
         * Listing cache key: [queryKey] plus the search strategy's version, so listings cached by an older strategy
         * (e.g. an empty single-query listing) aren't reused for 30 days after an upgrade.
         */
        fun listingKey(q: String, artist: String?) = "v$LISTING_VERSION|" + queryKey(q, artist)

        const val LISTING_VERSION = 2

        /** Title points (of 40) a listing entry needs to be downloaded at all (similarity 0.4). */
        const val MIN_TITLE_POINTS = 16

        /** Title points (of 40) that count as "found it": no more fallback queries (similarity 0.75). */
        const val GOOD_TITLE_POINTS = 30

        /** Stable result id: sha-1 of source + file URL. */
        fun resultId(source: NotesSource, fileUrl: String): String =
            MessageDigest.getInstance("SHA-1").digest("${source.name}|$fileUrl".toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
