package app.keysagain.backend.notes

import app.keysagain.backend.Db
import app.keysagain.backend.queryOne
import app.keysagain.backend.update
import io.ktor.http.Url
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

/**
 * A parsed robots.txt (RFC 9309): groups of user agents with Allow/Disallow rules. The longest matching rule wins and
 * Allow wins a tie; `*` and a trailing `$` are supported. Groups naming our product token apply instead of `*`.
 */
class RobotsTxt private constructor(private val groups: List<Group>) {
    data class Rule(val allow: Boolean, val pattern: String) {
        private val regex: Regex by lazy {
            val anchored = pattern.endsWith("$")
            val body = if (anchored) pattern.dropLast(1) else pattern
            Regex("^" + body.split('*').joinToString(".*") { Regex.escape(it) } + if (anchored) "$" else "", RegexOption.DOT_MATCHES_ALL)
        }

        fun matches(path: String) = regex.containsMatchIn(path)
    }

    data class Group(val agents: List<String>, val rules: List<Rule>)

    /** [path] includes the query string. [productToken] is the first word of our User-Agent, e.g. "KeysAgainPersonal". */
    fun isAllowed(productToken: String, path: String): Boolean {
        val token = productToken.substringBefore('/').lowercase()
        val specific = groups.filter { g -> g.agents.any { it != "*" && token.startsWith(it) } }
        val rules = (specific.ifEmpty { groups.filter { "*" in it.agents } }).flatMap { it.rules }
        val p = path.ifEmpty { "/" }
        val best = rules.filter { it.pattern.isNotEmpty() && it.matches(p) }
            .maxWithOrNull(compareBy<Rule> { it.pattern.length }.thenBy { it.allow })
        return best?.allow ?: true
    }

    companion object {
        val ALLOW_ALL = RobotsTxt(emptyList())

        fun parse(text: String): RobotsTxt {
            val groups = ArrayList<Group>()
            var agents = ArrayList<String>()
            var rules = ArrayList<Rule>()
            var lastWasAgent = false
            fun flush() {
                if (agents.isNotEmpty()) groups += Group(agents, rules)
                agents = ArrayList(); rules = ArrayList()
            }
            for (raw in text.lineSequence()) {
                val line = raw.substringBefore('#').trim()
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val key = line.substring(0, colon).trim().lowercase()
                val value = line.substring(colon + 1).trim()
                when (key) {
                    "user-agent" -> {
                        if (!lastWasAgent) flush()
                        agents += value.lowercase()
                        lastWasAgent = true
                    }
                    "allow", "disallow" -> {
                        if (agents.isNotEmpty()) rules += Rule(key == "allow", value)
                        lastWasAgent = false
                    }
                    else -> lastWasAgent = false
                }
            }
            flush()
            return RobotsTxt(groups)
        }
    }
}

/**
 * robots.txt per site origin, fetched at most once a day (through the polite per-host queue) and kept in SQLite.
 * 4xx = no rules (allowed); 5xx or no answer = treat the whole site as disallowed and try again in an hour.
 */
class RobotsCache(
    private val db: Db,
    private val limiter: HostRateLimiter,
    private val raw: RawFetcher,
    private val clock: () -> Long,
) {
    private val log = LoggerFactory.getLogger("notes.robots")
    private val locks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()

    data class Entry(val status: Int, val body: String, val fetchedMs: Long) {
        val robots: RobotsTxt? get() = when {
            status in 200..299 -> if (body.trimStart().startsWith("<")) RobotsTxt.ALLOW_ALL else RobotsTxt.parse(body)
            status in 400..499 -> RobotsTxt.ALLOW_ALL
            else -> null // unreachable: disallow everything for now
        }
    }

    suspend fun allowed(url: String): Boolean {
        val u = Url(url)
        val path = u.encodedPathAndQuery.ifEmpty { "/" }
        return entry(origin(u)).robots?.isAllowed(USER_AGENT, path) ?: false
    }

    /** Cached entry without fetching (for status pages). */
    fun cached(url: String): Entry? = load(origin(Url(url)))

    /** One fetch per site at a time, so parallel searches don't each ask for robots.txt. */
    suspend fun entry(origin: String): Entry = locks.computeIfAbsent(origin) { kotlinx.coroutines.sync.Mutex() }.withLock { refreshed(origin) }

    private suspend fun refreshed(origin: String): Entry {
        val now = clock()
        val cached = withContext(Dispatchers.IO) { load(origin) }
        val maxAge = if (cached?.robots == null) RETRY_MS else DAY_MS
        if (cached != null && now - cached.fetchedMs < maxAge) return cached
        val fresh = try {
            val res = limiter.run(Url(origin).host) { raw.get("$origin/robots.txt", emptyMap(), 512 * 1024) }
            Entry(res.status, if (res.status in 200..299) res.text().take(512 * 1024) else "", now)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            log.info("robots.txt for {} unavailable: {}", origin, e.message)
            Entry(0, "", now)
        }
        // A failed refresh keeps yesterday's rules rather than locking the site out.
        val keep = if (fresh.robots == null && cached?.robots != null) cached.copy(fetchedMs = now - DAY_MS + RETRY_MS) else fresh
        withContext(Dispatchers.IO) {
            db.tx {
                update(
                    "INSERT INTO notes_robots(origin,status,body,fetched_ms) VALUES(?,?,?,?) ON CONFLICT(origin) DO UPDATE SET status=excluded.status, body=excluded.body, fetched_ms=excluded.fetched_ms",
                    origin, keep.status, keep.body, keep.fetchedMs,
                )
            }
        }
        return keep
    }

    private fun load(origin: String): Entry? = db.tx {
        queryOne("SELECT status, body, fetched_ms FROM notes_robots WHERE origin=?", origin) { Entry(it.getInt(1), it.getString(2), it.getLong(3)) }
    }

    companion object {
        const val DAY_MS = 24 * 3_600_000L
        const val RETRY_MS = 3_600_000L
        fun origin(u: Url): String = "${u.protocol.name}://${u.host}" + (if (u.specifiedPort != 0 && u.specifiedPort != u.protocol.defaultPort) ":${u.specifiedPort}" else "")
    }
}
