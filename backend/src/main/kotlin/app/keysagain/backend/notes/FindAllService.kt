package app.keysagain.backend.notes

import app.keysagain.backend.ApiException
import app.keysagain.backend.Db
import app.keysagain.backend.kvGet
import app.keysagain.backend.kvPut
import app.keysagain.backend.sync.Origins
import app.keysagain.model.MatchStatus
import app.keysagain.model.NotesSearchResult
import app.keysagain.model.PickedSong
import app.keysagain.model.SpotifyMatch
import app.keysagain.model.remote.ApiErrorCodes
import app.keysagain.model.remote.FindAllRequest
import app.keysagain.model.remote.FindAllStatus
import app.keysagain.model.remote.MatchAction
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

/**
 * The background "find all": searches every picked song (title + artist + Spotify length) a few at a time
 * ([concurrency] songs; each source still sees one request at a time). Best score >= threshold saves to the library
 * (FOUND_SAVED), anything else found goes to REVIEW with up to 5 alternatives, nothing = NOT_FOUND.
 */
class FindAllService(
    private val engine: NotesSearchEngine,
    private val picked: PickedStore,
    private val library: NotesLibrary,
    private val db: Db,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val concurrency: Int = 3,
) {
    private val log = LoggerFactory.getLogger("notes.findall")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private val queue = ArrayDeque<String>()
    private val queued = HashSet<String>()
    private var params = FindAllRequest()
    private var status: FindAllStatus = runCatching { db.tx { kvGet(K_STATUS) }?.let { json.decodeFromString(FindAllStatus.serializer(), it) } }.getOrNull()
        ?.copy(running = false, currentTitle = null) ?: FindAllStatus(running = false)
    private var workers: List<Job> = emptyList()
    private val current = LinkedHashMap<String, String>()

    fun status(): FindAllStatus = synchronized(lock) { status }

    /** Songs [start] would search for [req]. */
    fun targets(req: FindAllRequest): List<PickedSong> {
        val now = clock()
        val all = picked.all()
        return if (req.spotifyTrackIds.isNotEmpty()) {
            val ids = req.spotifyTrackIds.toSet()
            all.filter { it.spotifyTrackId in ids && (req.force || it.match.status != MatchStatus.HIDDEN) }
        } else {
            all.filter { p ->
                val m = p.match
                m.status != MatchStatus.HIDDEN && m.status != MatchStatus.FOUND_SAVED &&
                    (req.force || m.lastSearchedMs == null || now - m.lastSearchedMs!! > WEEK_MS)
            }
        }.sortedWith(PickedSong.ORDER)
    }

    /** Queues the songs and starts workers if idle. A run in progress just gets the extra songs. */
    fun start(req: FindAllRequest = lastRequest()): FindAllStatus {
        val songs = targets(req)
        db.tx { kvPut(K_PARAMS, json.encodeToString(FindAllRequest.serializer(), req.copy(spotifyTrackIds = emptyList(), force = false))) }
        synchronized(lock) {
            params = req
            val fresh = songs.map { it.spotifyTrackId }.filter { queued.add(it) }
            if (fresh.isEmpty() && status.running) return status
            if (!status.running) {
                status = FindAllStatus(running = fresh.isNotEmpty(), total = fresh.size, startedAtMs = clock(), finishedAtMs = if (fresh.isEmpty()) clock() else null)
            } else {
                status = status.copy(total = status.total + fresh.size)
            }
            queue.addAll(fresh)
            fresh.forEach { id -> picked.updateMatch(id) { it.copy(status = MatchStatus.SEARCHING) } }
            if (fresh.isNotEmpty() && workers.none { it.isActive }) launchWorkers()
            persist()
            return status
        }
    }

    /** Waits for the current run (tests, shutdown). */
    suspend fun awaitIdle() {
        while (true) {
            val ws = synchronized(lock) { workers }
            if (ws.none { it.isActive }) return
            ws.joinAll()
        }
    }

    fun lastRequest(): FindAllRequest =
        runCatching { db.tx { kvGet(K_PARAMS) }?.let { json.decodeFromString(FindAllRequest.serializer(), it) } }.getOrNull() ?: FindAllRequest()

    private fun launchWorkers() {
        workers = (1..concurrency).map {
            scope.launch {
                while (true) {
                    val id = synchronized(lock) { queue.removeFirstOrNull() } ?: break
                    val req = synchronized(lock) { params }
                    try {
                        val song = withContext(Dispatchers.IO) { picked.get(id) } ?: continue
                        synchronized(lock) { current[id] = song.title; status = status.copy(currentTitle = song.title) }
                        val outcome = searchOne(song, req.autoSaveThreshold, req.lowestNote, req.highestNote)
                        synchronized(lock) {
                            status = when (outcome) {
                                MatchStatus.FOUND_SAVED -> status.copy(saved = status.saved + 1)
                                MatchStatus.REVIEW -> status.copy(review = status.review + 1)
                                else -> status.copy(notFound = status.notFound + 1)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log.warn("find-all: {} failed: {}", id, e.toString())
                        withContext(Dispatchers.IO) { picked.updateMatch(id) { m -> m.copy(status = if (m.status == MatchStatus.SEARCHING) MatchStatus.NOT_SEARCHED else m.status) } }
                        synchronized(lock) { status = status.copy(notFound = status.notFound + 1) }
                    } finally {
                        synchronized(lock) {
                            queued.remove(id); current.remove(id)
                            status = status.copy(done = status.done + 1, currentTitle = current.values.lastOrNull())
                            if (queue.isEmpty() && current.isEmpty()) status = status.copy(running = false, finishedAtMs = clock(), currentTitle = null)
                            persist()
                        }
                    }
                }
            }
        }
    }

    /** One song: search, then save / review / not found. Returns the new status. */
    suspend fun searchOne(song: PickedSong, threshold: Int, low: Int, high: Int): MatchStatus {
        val outcome = engine.searchAll(NotesSearchRequest(q = song.title, artist = song.artist, durationMs = song.durationMs, low = low, high = high))
        val results = outcome.results
        val enabled = withContext(Dispatchers.IO) { engine.enabledSources() }
        if (results.isEmpty() && enabled.isNotEmpty() && enabled.all { it in outcome.sourceErrors.keys }) {
            // Every source failed (offline?): leave it to be searched again rather than calling it not found.
            withContext(Dispatchers.IO) { picked.updateMatch(song.spotifyTrackId) { it.copy(status = MatchStatus.NOT_SEARCHED) } }
            return MatchStatus.NOT_FOUND
        }
        val best = results.firstOrNull()
        val alternatives = results.drop(1).take(5)
        val now = clock()
        return withContext(Dispatchers.IO) {
            val m = when {
                best == null -> SpotifyMatch(song.spotifyTrackId, MatchStatus.NOT_FOUND, null, emptyList(), song.match.librarySongId, now)
                best.matchScore >= threshold -> {
                    val saved = library.save(best, song.title, song.artist, song.spotifyTrackId)
                    SpotifyMatch(song.spotifyTrackId, MatchStatus.FOUND_SAVED, best, alternatives, saved.song.id, now)
                }
                else -> SpotifyMatch(song.spotifyTrackId, MatchStatus.REVIEW, best, alternatives, song.match.librarySongId, now)
            }
            // A song hidden while it was being searched stays hidden.
            picked.updateMatch(song.spotifyTrackId) { cur -> if (cur.status == MatchStatus.HIDDEN) cur.copy(lastSearchedMs = now) else m }
            m.status
        }
    }

    /** Review-queue and hide actions from the phone or MCP. */
    fun action(trackId: String, a: MatchAction): SpotifyMatch {
        val song = picked.get(trackId) ?: throw ApiException(HttpStatusCode.NotFound, ApiErrorCodes.NOT_FOUND, "No picked song $trackId")
        val m = song.match
        val known = listOfNotNull(m.bestResult) + m.alternatives
        val updated = when (a.action) {
            MatchAction.Action.CONFIRM -> {
                val r = a.resultId?.let { id -> known.firstOrNull { it.id == id } ?: engine.storedResult(id) }
                    ?: m.bestResult
                    ?: throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.BAD_REQUEST, "Nothing to confirm: search first")
                val saved = library.save(r, song.title, song.artist, song.spotifyTrackId)
                m.copy(status = MatchStatus.FOUND_SAVED, bestResult = r, alternatives = known.filter { it.id != r.id }.take(5), librarySongId = saved.song.id)
            }
            MatchAction.Action.REJECT -> {
                val target = a.resultId ?: m.bestResult?.id
                val rest: List<NotesSearchResult> = known.filter { it.id != target }
                val rejectedSaved = m.status == MatchStatus.FOUND_SAVED && target == m.bestResult?.id
                m.copy(
                    status = if (rest.isEmpty()) MatchStatus.NOT_FOUND else MatchStatus.REVIEW,
                    bestResult = rest.firstOrNull(), alternatives = rest.drop(1),
                    librarySongId = if (rejectedSaved) null else m.librarySongId,
                )
            }
            MatchAction.Action.HIDE -> m.copy(status = MatchStatus.HIDDEN)
            MatchAction.Action.UNHIDE -> m.copy(
                status = when {
                    m.status != MatchStatus.HIDDEN -> m.status
                    m.librarySongId != null -> MatchStatus.FOUND_SAVED
                    m.bestResult != null -> MatchStatus.REVIEW
                    m.lastSearchedMs != null -> MatchStatus.NOT_FOUND
                    else -> MatchStatus.NOT_SEARCHED
                },
            )
            MatchAction.Action.SEARCH_AGAIN -> {
                val last = lastRequest()
                start(last.copy(spotifyTrackIds = listOf(trackId), force = true))
                // Report the queued state: on a fast run the search may already have finished by now.
                return m.copy(status = MatchStatus.SEARCHING)
            }
        }
        return picked.updateMatch(trackId, Origins.BACKEND) { updated } ?: updated
    }

    private fun persist() {
        val s = status
        runCatching { db.tx { kvPut(K_STATUS, json.encodeToString(FindAllStatus.serializer(), s)) } }
    }

    companion object {
        const val WEEK_MS = 7L * 24 * 3_600_000
        private const val K_STATUS = "notes.find_all.status"
        private const val K_PARAMS = "notes.find_all.params"
    }
}
