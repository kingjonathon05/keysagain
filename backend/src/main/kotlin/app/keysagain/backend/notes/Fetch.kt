package app.keysagain.backend.notes

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.io.readByteArray
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap

/** Honest User-Agent for every request to a notes source. */
const val USER_AGENT = "KeysAgainPersonal/0.1 (+personal practice app)"

class FetchResponse(val status: Int, val body: ByteArray, val headers: Map<String, List<String>>, val url: String) {
    val ok get() = status in 200..299

    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    fun headerAll(name: String): List<String> = headers.entries.filter { it.key.equals(name, ignoreCase = true) }.flatMap { it.value }

    fun text(): String {
        val cs = header(HttpHeaders.ContentType)?.let { Regex("charset=([\\w.-]+)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
        val charset = cs?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
        return String(body, charset)
    }
}

/** A source problem that fails only that source (layout change, robots, timeout, bad file). */
open class SourceException(message: String, cause: Throwable? = null) : Exception(message, cause)

class RobotsDisallowedException(url: String) : SourceException("robots.txt doesn't allow ${Url(url).encodedPath}")

/** What connectors use to reach a site: every call is robots-checked and goes through that host's polite queue. */
fun interface Fetcher {
    suspend fun get(url: String, headers: Map<String, String>): FetchResponse
}

suspend fun Fetcher.get(url: String) = get(url, emptyMap())

/** Plain HTTP GET without politeness (used by [PoliteFetcher] and the robots cache). */
class RawFetcher(private val http: HttpClient, private val timeoutMs: Long = 25_000) {
    suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): FetchResponse = withTimeout(timeoutMs) {
        val res = http.get(url) {
            header(HttpHeaders.UserAgent, USER_AGENT)
            headers.forEach { (k, v) -> header(k, v) }
        }
        val declared = res.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (declared != null && declared > maxBytes) throw SourceException("${Url(url).host} sent ${declared / 1024} KB, more than the ${maxBytes / 1024} KB limit")
        val bytes = res.bodyAsChannel().readRemaining(maxBytes.toLong() + 1).readByteArray()
        if (bytes.size > maxBytes) throw SourceException("${Url(url).host} sent more than the ${maxBytes / 1024} KB limit")
        FetchResponse(res.status.value, bytes, res.headers.entries().associate { it.key to it.value }, res.call.request.url.toString())
    }
}

/**
 * One request at a time per host, with at least [minIntervalMs] between the end of one request and the start of the
 * next. [now] is a monotonic millisecond clock; [sleep] is injectable for tests.
 */
class HostRateLimiter(
    private val minIntervalMs: Long,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val last = ConcurrentHashMap<String, Long>()

    suspend fun <T> run(host: String, block: suspend () -> T): T {
        val key = host.lowercase()
        return locks.computeIfAbsent(key) { Mutex() }.withLock {
            last[key]?.let { prev ->
                val wait = prev + minIntervalMs - now()
                if (wait > 0) sleep(wait)
            }
            try {
                block()
            } finally {
                last[key] = now()
            }
        }
    }
}

/** The robots-checked, rate-limited [Fetcher] used in production. */
class PoliteFetcher(
    private val raw: RawFetcher,
    private val limiter: HostRateLimiter,
    private val robots: RobotsCache,
    private val maxBytes: Int = 4 * 1024 * 1024,
) : Fetcher {
    override suspend fun get(url: String, headers: Map<String, String>): FetchResponse {
        if (!robots.allowed(url)) throw RobotsDisallowedException(url)
        return limiter.run(Url(url).host) { raw.get(url, headers, maxBytes) }
    }
}
