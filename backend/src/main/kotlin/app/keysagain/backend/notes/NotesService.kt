package app.keysagain.backend.notes

import app.keysagain.backend.Db
import app.keysagain.backend.notes.sources.BitMidiConnector
import app.keysagain.backend.notes.sources.FreeMidiConnector
import app.keysagain.backend.notes.sources.MidiWorldConnector
import app.keysagain.backend.notes.sources.Midis101Connector
import app.keysagain.backend.notes.sources.MutopiaConnector
import app.keysagain.backend.notes.sources.VgMusicConnector
import app.keysagain.backend.sync.RecordStore
import app.keysagain.model.NotesSource
import app.keysagain.model.remote.NotesSourceStatus
import io.ktor.client.HttpClient
import io.ktor.http.Url
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.nio.file.Path

/** Everything Find Notes needs on the backend, wired once. Tests pass fake [connectors] and a zero [politeDelayMs]. */
class NotesService(
    db: Db,
    records: RecordStore,
    http: HttpClient,
    dataDir: Path,
    private val clock: () -> Long,
    scope: CoroutineScope,
    politeDelayMs: Long = 1500,
    connectors: List<NotesConnector>? = null,
) {
    private val log = LoggerFactory.getLogger("notes")
    val store = NotesStore(db, dataDir, clock)
    val limiter = HostRateLimiter(politeDelayMs)
    private val raw = RawFetcher(http)
    val robots = RobotsCache(db, limiter, raw, clock)
    val fetcher: Fetcher = PoliteFetcher(raw, limiter, robots)
    val connectors: List<NotesConnector> = connectors ?: listOf(
        BitMidiConnector(), FreeMidiConnector(), MidiWorldConnector(), VgMusicConnector(store), MutopiaConnector(), Midis101Connector(),
    )
    val engine = NotesSearchEngine(this.connectors, fetcher, store, clock)
    val picked = PickedStore(records, clock)
    val library = NotesLibrary(records, store, clock)
    val findAll = FindAllService(engine, picked, library, db, scope, clock)

    /** Does robots.txt allow what [source]'s connector requests? Unknown (not fetched yet) counts as allowed. */
    fun robotsAllowed(source: NotesSource): Boolean {
        val c = engine.connector(source) ?: return false
        return c.robotsProbeUrls.all { url ->
            val e = robots.cached(url) ?: return@all true
            e.robots?.isAllowed(USER_AGENT, Url(url).encodedPathAndQuery) ?: false
        }
    }

    /** Source switches with robots status; [refresh] re-reads robots.txt for sites whose copy is over a day old. */
    suspend fun sourceStatus(refresh: Boolean = true): List<NotesSourceStatus> {
        if (refresh) {
            coroutineScope {
                connectors.flatMap { c -> c.robotsProbeUrls.map { RobotsCache.origin(Url(it)) } }.distinct()
                    .map { origin -> async { runCatching { robots.entry(origin) } } }.awaitAll()
            }
        }
        return withContext(Dispatchers.IO) { store.status(::robotsAllowed) }
    }

    /** Daily: purge expired cache files and fill one missing catalogue page per connector. */
    suspend fun housekeeping() {
        val purged = withContext(Dispatchers.IO) { store.purgeExpired() }
        if (purged > 0) log.info("Purged {} cached files older than 30 days", purged)
        val enabled = engine.enabledSources()
        for (c in connectors.filter { it.source in enabled }) {
            runCatching { c.warmUp(fetcher) }.onFailure { log.info("{} warm-up: {}", c.source, it.message) }
        }
    }

    companion object {
        /** NDJSON / file-free JSON shape the phone's Json reads (class discriminator "type"). */
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    }
}
