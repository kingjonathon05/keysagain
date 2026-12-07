package app.keysagain.remote.api

import app.keysagain.model.remote.ApiError
import app.keysagain.model.remote.BackendStatus
import app.keysagain.model.remote.LlmCompleteRequest
import app.keysagain.model.remote.LlmCompleteResponse
import app.keysagain.model.remote.PairRequest
import app.keysagain.model.remote.PairResponse
import app.keysagain.model.remote.SpotifyLoginUrl
import app.keysagain.model.remote.SpotifyStatus
import app.keysagain.model.remote.SyncPullResponse
import app.keysagain.model.remote.SyncPushRequest
import app.keysagain.model.remote.SyncPushResponse
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Where and as whom to call the backend. */
data class Endpoint(val baseUrl: String, val token: String?)

/** Typed client for the Keys Again backend (docs/BACKEND_API.md). */
interface BackendApi {
    suspend fun pair(baseUrl: String, req: PairRequest): PairResponse
    suspend fun status(ep: Endpoint): BackendStatus
    suspend fun complete(ep: Endpoint, req: LlmCompleteRequest): LlmCompleteResponse
    suspend fun push(ep: Endpoint, req: SyncPushRequest): SyncPushResponse
    suspend fun pull(ep: Endpoint, since: Long): SyncPullResponse
    suspend fun spotifyLoginUrl(ep: Endpoint): SpotifyLoginUrl
    suspend fun spotifyStatus(ep: Endpoint): SpotifyStatus
    suspend fun spotifyImport(ep: Endpoint): SpotifyStatus
    suspend fun spotifyDisconnect(ep: Endpoint): SpotifyStatus
}

/**
 * A failed backend call. [httpStatus] is 0 for network failures. [code] is the backend's stable error code
 * (see [app.keysagain.model.remote.ApiErrorCodes]) or "network".
 */
class BackendException(val httpStatus: Int, val code: String, message: String, cause: Throwable? = null) : IOException(message, cause) {
    val isUnauthorized get() = httpStatus == 401
    /** Worth retrying later (offline, timeouts, server busy). */
    val isTransient get() = httpStatus == 0 || httpStatus == 408 || httpStatus == 429 && code != "daily_cap_reached" || httpStatus >= 500
}

class OkHttpBackendApi(private val http: OkHttpClient, private val json: Json) : BackendApi {
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    override suspend fun pair(baseUrl: String, req: PairRequest) =
        call(Endpoint(baseUrl, null), "POST", "/api/pair", body(PairRequest.serializer(), req), PairResponse.serializer())

    override suspend fun status(ep: Endpoint) = call(ep, "GET", "/api/status", null, BackendStatus.serializer())

    override suspend fun complete(ep: Endpoint, req: LlmCompleteRequest) =
        call(ep, "POST", "/api/llm/complete", body(LlmCompleteRequest.serializer(), req), LlmCompleteResponse.serializer())

    override suspend fun push(ep: Endpoint, req: SyncPushRequest) =
        call(ep, "POST", "/api/sync/push", body(SyncPushRequest.serializer(), req), SyncPushResponse.serializer())

    override suspend fun pull(ep: Endpoint, since: Long) = call(ep, "GET", "/api/sync/pull?since=$since", null, SyncPullResponse.serializer())

    override suspend fun spotifyLoginUrl(ep: Endpoint) = call(ep, "POST", "/api/spotify/login-url", empty(), SpotifyLoginUrl.serializer())
    override suspend fun spotifyStatus(ep: Endpoint) = call(ep, "GET", "/api/spotify/status", null, SpotifyStatus.serializer())
    override suspend fun spotifyImport(ep: Endpoint) = call(ep, "POST", "/api/spotify/import", empty(), SpotifyStatus.serializer())
    override suspend fun spotifyDisconnect(ep: Endpoint) = call(ep, "POST", "/api/spotify/disconnect", empty(), SpotifyStatus.serializer())

    private fun <T> body(ser: KSerializer<T>, v: T): RequestBody = json.encodeToString(ser, v).toRequestBody(jsonType)
    private fun empty(): RequestBody = ByteArray(0).toRequestBody(jsonType)

    private suspend fun <T> call(ep: Endpoint, method: String, path: String, body: RequestBody?, ser: KSerializer<T>): T {
        val request = try {
            Request.Builder()
                .url(ep.baseUrl.trimEnd('/') + path)
                .method(method, body)
                .header("Accept", "application/json")
                .apply { ep.token?.let { header("Authorization", "Bearer $it") } }
                .build()
        } catch (e: IllegalArgumentException) {
            throw BackendException(0, "bad_url", "That server address doesn't look right: ${ep.baseUrl}", e)
        }
        val response = try {
            http.newCall(request).await()
        } catch (e: IOException) {
            throw BackendException(0, "network", "Can't reach your Keys Again server. Check the address and your connection.", e)
        }
        response.use { res ->
            val text = res.body.string()
            if (!res.isSuccessful) {
                val err = runCatching { json.decodeFromString(ApiError.serializer(), text) }.getOrNull()
                throw BackendException(
                    res.code, err?.code ?: if (res.code == 401) "unauthorized" else "http_${res.code}",
                    err?.message ?: if (res.code == 401) "This phone is no longer paired with your Keys Again server. Pair it again in Connections." else "Your Keys Again server had a problem (error ${res.code}). Try again later.",
                )
            }
            return try {
                json.decodeFromString(ser, text)
            } catch (e: Exception) {
                throw BackendException(res.code, "bad_response", "Your Keys Again server sent an unexpected reply.", e)
            }
        }
    }
}

/** Suspends on an OkHttp call, cancelling it if the coroutine is cancelled. */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(
        object : Callback {
            override fun onResponse(call: Call, response: Response) = cont.resume(response) { _, r, _ -> r.close() }
            override fun onFailure(call: Call, e: IOException) { if (!cont.isCancelled) cont.resumeWithException(e) }
        },
    )
    cont.invokeOnCancellation { runCatching { cancel() } }
}
