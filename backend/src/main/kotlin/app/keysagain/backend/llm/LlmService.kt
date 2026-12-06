package app.keysagain.backend.llm

import app.keysagain.backend.ApiException
import app.keysagain.backend.BackendConfig
import app.keysagain.backend.Db
import app.keysagain.backend.queryOne
import app.keysagain.backend.update
import app.keysagain.model.remote.ApiErrorCodes
import app.keysagain.model.remote.LlmCompleteRequest
import app.keysagain.model.remote.LlmCompleteResponse
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.LocalDate

data class LlmUsageToday(val day: LocalDate, val requests: Int, val inputTokens: Long, val outputTokens: Long, val costUsd: Double) {
    val totalTokens get() = inputTokens + outputTokens
}

/**
 * The Claude proxy: forwards a coach request to the Anthropic Messages API with the server-held key, enforces the
 * per-day token and spend caps, and records usage per device. Plain HTTP via Ktor's client so the engine can be faked in tests.
 */
class LlmService(
    private val config: BackendConfig,
    private val db: Db,
    private val http: HttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val log = LoggerFactory.getLogger("llm")
    private val json = Json { ignoreUnknownKeys = true }

    private fun today(): LocalDate = Instant.ofEpochMilli(clock()).atZone(config.timeZone).toLocalDate()

    fun usageToday(): LlmUsageToday {
        val day = today()
        return db.tx {
            queryOne(
                "SELECT COUNT(*), COALESCE(SUM(input_tokens),0), COALESCE(SUM(output_tokens),0), COALESCE(SUM(cost_usd),0) FROM llm_usage WHERE day=?",
                day.toString(),
            ) { LlmUsageToday(day, it.getInt(1), it.getLong(2), it.getLong(3), it.getDouble(4)) }!!
        }
    }

    fun costUsd(inputTokens: Long, outputTokens: Long) =
        inputTokens / 1_000_000.0 * config.llmInputPricePerMtok + outputTokens / 1_000_000.0 * config.llmOutputPricePerMtok

    suspend fun complete(deviceId: String?, req: LlmCompleteRequest): LlmCompleteResponse {
        if (!config.llmConfigured) throw ApiException(HttpStatusCode.ServiceUnavailable, ApiErrorCodes.NOT_CONFIGURED, "ANTHROPIC_API_KEY is not set on the backend")
        validate(req)
        val usage = withContext(Dispatchers.IO) { usageToday() }
        val maxTokens = req.maxTokens.coerceIn(1, config.llmMaxTokensPerRequest)
        if (usage.totalTokens >= config.llmDailyTokenCap || usage.costUsd >= config.llmDailySpendCapUsd) {
            throw ApiException(
                HttpStatusCode.TooManyRequests, ApiErrorCodes.DAILY_CAP_REACHED,
                "Today's AI budget is used up (%d tokens, $%.2f). It resets at midnight.".format(usage.totalTokens, usage.costUsd),
            )
        }
        val body = buildJsonObject {
            put("model", config.anthropicModel)
            put("max_tokens", maxTokens)
            if (req.system.isNotBlank()) put("system", req.system)
            putJsonArray("messages") { req.messages.forEach { m -> addJsonObject { put("role", m.role); put("content", m.content) } } }
            if (config.anthropicFallbacks == "default") put("fallbacks", "default")
        }.toString()

        var attempt = 0
        while (true) {
            attempt++
            val response = try {
                http.post("${config.anthropicBaseUrl}/v1/messages") {
                    header("x-api-key", config.anthropicApiKey)
                    header("anthropic-version", ANTHROPIC_VERSION)
                    if (config.anthropicFallbacks == "default") header("anthropic-beta", FALLBACK_BETA)
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (attempt < MAX_ATTEMPTS) { delay(RETRY_DELAY_MS * attempt); continue }
                record(deviceId, 0, 0, "network_error")
                log.warn("Anthropic request failed: {}", e.toString())
                throw ApiException(HttpStatusCode.BadGateway, ApiErrorCodes.UPSTREAM_ERROR, "Could not reach the Claude API")
            }
            val text = response.bodyAsText()
            val status = response.status.value
            if (status == 429 || status == 529 || status >= 500) {
                if (attempt < MAX_ATTEMPTS) { delay(RETRY_DELAY_MS * attempt); continue }
                record(deviceId, 0, 0, "http_$status")
                log.warn("Anthropic returned {}: {}", status, errorMessage(text))
                throw ApiException(HttpStatusCode.ServiceUnavailable, ApiErrorCodes.UPSTREAM_ERROR, "The Claude API is busy ($status). Try again shortly.")
            }
            if (status !in 200..299) {
                record(deviceId, 0, 0, "http_$status")
                log.warn("Anthropic returned {}: {}", status, errorMessage(text))
                throw ApiException(HttpStatusCode.BadGateway, ApiErrorCodes.UPSTREAM_ERROR, "Claude API error $status: ${errorMessage(text)}")
            }
            return parse(deviceId, text)
        }
    }

    private suspend fun parse(deviceId: String?, text: String): LlmCompleteResponse {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: throw ApiException(HttpStatusCode.BadGateway, ApiErrorCodes.UPSTREAM_ERROR, "Malformed response from the Claude API")
        val usage = obj["usage"]?.jsonObject
        val input = (usage?.get("input_tokens")?.jsonPrimitive?.longOrNull ?: 0) +
            (usage?.get("cache_creation_input_tokens")?.jsonPrimitive?.longOrNull ?: 0) +
            (usage?.get("cache_read_input_tokens")?.jsonPrimitive?.longOrNull ?: 0)
        val output = usage?.get("output_tokens")?.jsonPrimitive?.longOrNull ?: 0
        val stop = obj["stop_reason"]?.jsonPrimitive?.contentOrNull
        val model = obj["model"]?.jsonPrimitive?.contentOrNull ?: config.anthropicModel
        if (stop == "refusal") {
            record(deviceId, input, output, "refusal", model)
            throw ApiException(HttpStatusCode.UnprocessableEntity, ApiErrorCodes.REFUSED, "Claude declined this request")
        }
        val reply = obj["content"]?.jsonArray.orEmpty()
            .mapNotNull { it as? JsonObject }
            .filter { it["type"]?.jsonPrimitive?.contentOrNull == "text" }
            .joinToString("") { it["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }
        record(deviceId, input, output, "ok", model)
        return LlmCompleteResponse(reply, model, input, output, stop)
    }

    private suspend fun record(deviceId: String?, input: Long, output: Long, status: String, model: String = config.anthropicModel) {
        val cost = costUsd(input, output)
        withContext(Dispatchers.IO) {
            db.tx {
                update(
                    "INSERT INTO llm_usage(ts_ms,day,device_id,model,input_tokens,output_tokens,cost_usd,status) VALUES(?,?,?,?,?,?,?,?)",
                    clock(), today().toString(), deviceId, model, input, output, cost, status,
                )
            }
        }
        log.info("llm device={} model={} in={} out={} cost=\${} status={}", deviceId, model, input, output, "%.5f".format(cost), status)
    }

    private fun validate(req: LlmCompleteRequest) {
        fun bad(m: String): Nothing = throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.BAD_REQUEST, m)
        if (req.messages.isEmpty()) bad("messages must not be empty")
        if (req.messages.size > 200) bad("too many messages")
        req.messages.forEach { if (it.role != "user" && it.role != "assistant") bad("role must be user or assistant") }
        if (req.messages.first().role != "user") bad("the first message must be from the user")
        if (req.messages.last().role != "user") bad("the last message must be from the user")
        if (req.messages.any { it.content.isBlank() }) bad("message content must not be blank")
        val chars = req.system.length + req.messages.sumOf { it.content.length }
        if (chars > MAX_PROMPT_CHARS) bad("prompt too long ($chars characters, max $MAX_PROMPT_CHARS)")
    }

    private fun errorMessage(text: String): String =
        runCatching { json.parseToJsonElement(text).jsonObject["error"]!!.jsonObject["message"]!!.jsonPrimitive.content }.getOrElse { text.take(200) }

    companion object {
        const val ANTHROPIC_VERSION = "2026-10-21"
        const val FALLBACK_BETA = "server-side-fallback-2026-07-01"
        private const val MAX_ATTEMPTS = 2
        private const val RETRY_DELAY_MS = 1000L
        private const val MAX_PROMPT_CHARS = 400_000
    }
}
