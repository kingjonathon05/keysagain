package app.keysagain.update.data

import app.keysagain.update.GitHubRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Result of one conditional fetch of the releases list. */
sealed interface FetchResult {
    /** New content. [etag] is sent back as `If-None-Match` next time. */
    data class Fresh(val json: String, val etag: String?) : FetchResult

    /** 304: nothing changed since [etag]; doesn't count against GitHub's rate limit. */
    data object NotModified : FetchResult

    /** GitHub's unauthenticated limit (60 requests/hour per IP) was hit; don't ask again before [untilEpochMs]. */
    data class RateLimited(val untilEpochMs: Long) : FetchResult

    /** Network failure ([httpCode] null) or an unexpected HTTP status. */
    data class Failed(val httpCode: Int?, val message: String) : FetchResult
}

fun interface ReleaseSource {
    suspend fun fetch(etag: String?): FetchResult
}

/**
 * Reads `GET /repos/{owner}/{repo}/releases` from the public GitHub REST API with no token.
 * Sends `If-None-Match` so unchanged lists come back as cheap 304s, and honours `x-ratelimit-*` / `retry-after`.
 */
class GitHubReleaseSource(
    private val client: OkHttpClient,
    private val repo: GitHubRepo,
    private val userAgent: String,
    private val apiBase: HttpUrl = "https://api.github.com/".toHttpUrl(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val perPage: Int = 50,
) : ReleaseSource {

    override suspend fun fetch(etag: String?): FetchResult {
        val url = apiBase.newBuilder()
            .addPathSegment("repos").addPathSegment(repo.owner).addPathSegment(repo.name).addPathSegment("releases")
            .addQueryParameter("per_page", perPage.toString())
            .build()
        val request = Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", userAgent)
            .apply { if (!etag.isNullOrBlank()) header("If-None-Match", etag) }
            .build()
        val response = try {
            client.newCall(request).await()
        } catch (e: IOException) {
            return FetchResult.Failed(null, e.message ?: e.javaClass.simpleName)
        }
        return response.use { r -> withContext(Dispatchers.IO) { interpret(r) } }
    }

    private fun interpret(r: Response): FetchResult = when (r.code) {
        200 -> try {
            FetchResult.Fresh(r.body.string(), r.header("ETag"))
        } catch (e: IOException) {
            FetchResult.Failed(null, e.message ?: "Connection dropped")
        }
        304 -> FetchResult.NotModified
        403, 429 -> rateLimit(r) ?: FetchResult.Failed(r.code, "GitHub refused the request (HTTP ${r.code})")
        else -> FetchResult.Failed(r.code, "GitHub returned HTTP ${r.code}")
    }

    /** Secondary limits send `retry-after`; primary limits send `x-ratelimit-remaining: 0` + `x-ratelimit-reset`. */
    private fun rateLimit(r: Response): FetchResult.RateLimited? {
        val now = clock()
        r.header("retry-after")?.trim()?.toLongOrNull()?.let { return FetchResult.RateLimited(now + it * 1000) }
        if (r.header("x-ratelimit-remaining")?.trim() == "0") {
            val reset = r.header("x-ratelimit-reset")?.trim()?.toLongOrNull()
            return FetchResult.RateLimited(reset?.let { maxOf(it * 1000, now + 60_000) } ?: (now + 60 * 60_000))
        }
        return null
    }
}

/** Suspends on an OkHttp call; cancelling the coroutine cancels the call. */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, value, _ -> value.close() }
        }

        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
    })
}
