package app.keysagain.backend

import java.io.File
import java.nio.file.Path
import java.nio.file.Paths
import java.time.ZoneId

/**
 * Backend configuration, read from environment variables, falling back to a `.env`-style file that lives outside
 * git (default `~/.keysagain/backend.env`, override with `KEYSAGAIN_ENV_FILE`). Real environment variables win.
 * Every variable is documented in docs/BACKEND_API.md and backend/backend.env.example.
 */
data class BackendConfig(
    val port: Int = 8787,
    val host: String = "127.0.0.1",
    /** Public HTTPS origin the Cloudflare Tunnel serves, e.g. https://keys.example.com (no trailing slash). */
    val publicBaseUrl: String = "http://localhost:8787",
    val dataDir: Path = Paths.get(System.getProperty("user.home"), ".keysagain", "data"),
    /** Owner password for the OAuth login page and the admin page. */
    val adminPassword: String? = null,
    /** HMAC-SHA256 key for JWT access tokens. At least 32 bytes. */
    val oauthSigningKey: String? = null,
    val accessTokenTtlSeconds: Long = 3600,
    val refreshTokenTtlDays: Long = 90,
    val anthropicApiKey: String? = null,
    val anthropicModel: String = DEFAULT_MODEL,
    val anthropicBaseUrl: String = "https://api.anthropic.com",
    /** "default" enables server-side refusal fallbacks; "off" disables them. */
    val anthropicFallbacks: String = "default",
    val llmDailyTokenCap: Long = 300_000,
    val llmDailySpendCapUsd: Double = 2.00,
    val llmMaxTokensPerRequest: Int = 4096,
    val llmInputPricePerMtok: Double = 2.00,
    val llmOutputPricePerMtok: Double = 10.00,
    val spotifyClientId: String? = null,
    val spotifyClientSecret: String? = null,
    val spotifyAccountsBaseUrl: String = "https://accounts.spotify.com",
    val spotifyApiBaseUrl: String = "https://api.spotify.com/v1",
    val audiverisPath: String? = null,
    val omrTimeoutSeconds: Long = 300,
    val timeZone: ZoneId = ZoneId.systemDefault(),
    val pairCodeTtlMinutes: Long = 10,
    /** Find Notes: minimum gap between two requests to the same site (never below 1.5 s from the env file). */
    val notesPoliteDelayMs: Long = 1500,
    /** Find Notes: run the daily playlist refresh / find-all / cache purge loop (off in tests). */
    val notesBackgroundJobs: Boolean = true,
) {
    val llmConfigured get() = !anthropicApiKey.isNullOrBlank()
    val spotifyConfigured get() = !spotifyClientId.isNullOrBlank()
    val issuer get() = publicBaseUrl
    val mcpResource get() = "$publicBaseUrl/mcp"
    val spotifyRedirectUri get() = "$publicBaseUrl/api/spotify/callback"

    /** Problems that stop the server from starting safely. */
    fun validate(): List<String> = buildList {
        if (adminPassword.isNullOrBlank()) add("KEYSAGAIN_ADMIN_PASSWORD is not set")
        else if (adminPassword.length < 12) add("KEYSAGAIN_ADMIN_PASSWORD must be at least 12 characters")
        if (oauthSigningKey.isNullOrBlank()) add("KEYSAGAIN_OAUTH_SIGNING_KEY is not set (generate one with: openssl rand -base64 48)")
        else if (oauthSigningKey.toByteArray().size < 32) add("KEYSAGAIN_OAUTH_SIGNING_KEY must be at least 32 bytes")
        if (!publicBaseUrl.startsWith("https://") && !publicBaseUrl.startsWith("http://localhost") && !publicBaseUrl.startsWith("http://127.0.0.1"))
            add("PUBLIC_BASE_URL must be https:// (or http://localhost for local testing)")
        if (publicBaseUrl.endsWith("/")) add("PUBLIC_BASE_URL must not end with /")
    }

    companion object {
        const val DEFAULT_MODEL = "claude-sonnet-5-5"

        fun load(env: Map<String, String> = System.getenv()): BackendConfig {
            val file = env["KEYSAGAIN_ENV_FILE"]?.let(::File)
                ?: File(System.getProperty("user.home"), ".keysagain/backend.env")
            val merged = (if (file.isFile) parseEnvFile(file.readText()) else emptyMap()) + env
            return fromMap(merged)
        }

        fun fromMap(m: Map<String, String>): BackendConfig {
            fun s(k: String) = m[k]?.trim()?.takeIf { it.isNotEmpty() }
            val d = BackendConfig()
            return BackendConfig(
                port = s("PORT")?.toInt() ?: d.port,
                host = s("HOST") ?: d.host,
                publicBaseUrl = s("PUBLIC_BASE_URL")?.trimEnd('/') ?: d.publicBaseUrl,
                dataDir = s("KEYSAGAIN_DATA_DIR")?.let { Paths.get(it.replaceFirst("~", System.getProperty("user.home"))) } ?: d.dataDir,
                adminPassword = s("KEYSAGAIN_ADMIN_PASSWORD"),
                oauthSigningKey = s("KEYSAGAIN_OAUTH_SIGNING_KEY"),
                accessTokenTtlSeconds = s("OAUTH_ACCESS_TOKEN_TTL_SECONDS")?.toLong() ?: d.accessTokenTtlSeconds,
                refreshTokenTtlDays = s("OAUTH_REFRESH_TOKEN_TTL_DAYS")?.toLong() ?: d.refreshTokenTtlDays,
                anthropicApiKey = s("ANTHROPIC_API_KEY"),
                anthropicModel = s("ANTHROPIC_MODEL") ?: d.anthropicModel,
                anthropicBaseUrl = s("ANTHROPIC_BASE_URL")?.trimEnd('/') ?: d.anthropicBaseUrl,
                anthropicFallbacks = s("ANTHROPIC_FALLBACKS") ?: d.anthropicFallbacks,
                llmDailyTokenCap = s("LLM_DAILY_TOKEN_CAP")?.toLong() ?: d.llmDailyTokenCap,
                llmDailySpendCapUsd = s("LLM_DAILY_SPEND_CAP_USD")?.toDouble() ?: d.llmDailySpendCapUsd,
                llmMaxTokensPerRequest = s("LLM_MAX_TOKENS_PER_REQUEST")?.toInt() ?: d.llmMaxTokensPerRequest,
                llmInputPricePerMtok = s("LLM_INPUT_PRICE_PER_MTOK")?.toDouble() ?: d.llmInputPricePerMtok,
                llmOutputPricePerMtok = s("LLM_OUTPUT_PRICE_PER_MTOK")?.toDouble() ?: d.llmOutputPricePerMtok,
                spotifyClientId = s("SPOTIFY_CLIENT_ID"),
                spotifyClientSecret = s("SPOTIFY_CLIENT_SECRET"),
                audiverisPath = s("AUDIVERIS_PATH"),
                omrTimeoutSeconds = s("OMR_TIMEOUT_SECONDS")?.toLong() ?: d.omrTimeoutSeconds,
                timeZone = s("KEYSAGAIN_TIME_ZONE")?.let(ZoneId::of) ?: d.timeZone,
                pairCodeTtlMinutes = s("PAIR_CODE_TTL_MINUTES")?.toLong() ?: d.pairCodeTtlMinutes,
                notesPoliteDelayMs = (s("NOTES_POLITE_DELAY_MS")?.toLong() ?: d.notesPoliteDelayMs).coerceAtLeast(1500),
            )
        }

        /** Parses KEY=VALUE lines; supports `export `, # comments and single/double quotes. */
        fun parseEnvFile(text: String): Map<String, String> = buildMap {
            text.lineSequence().forEach { raw ->
                val line = raw.trim().removePrefix("export ").trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                val eq = line.indexOf('=')
                if (eq <= 0) return@forEach
                val key = line.substring(0, eq).trim()
                var value = line.substring(eq + 1).trim()
                if (value.length >= 2 && (value.first() == '"' && value.last() == '"' || value.first() == '\'' && value.last() == '\'')) {
                    value = value.substring(1, value.length - 1)
                } else {
                    val hash = value.indexOf(" #")
                    if (hash >= 0) value = value.substring(0, hash).trim()
                }
                put(key, value)
            }
        }
    }
}
