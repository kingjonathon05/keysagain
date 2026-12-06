package app.keysagain.backend

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import org.slf4j.LoggerFactory
import kotlin.system.exitProcess

fun main() {
    val log = LoggerFactory.getLogger("keysagain")
    val config = BackendConfig.load()
    val problems = config.validate()
    if (problems.isNotEmpty()) {
        problems.forEach { log.error("Config: {}", it) }
        log.error("Fix the settings in ~/.keysagain/backend.env (see backend/backend.env.example) and start again.")
        exitProcess(2)
    }
    val db = Db(config.dataDir.resolve("keysagain.db"))
    val http = HttpClient(CIO) {
        expectSuccess = false
        install(HttpTimeout) {
            requestTimeoutMillis = 180_000
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 180_000
        }
    }
    val backend = Backend(config, db, http)

    log.info("Keys Again backend {} on {}:{} (public {})", BACKEND_VERSION, config.host, config.port, config.publicBaseUrl)
    log.info("Claude API: {} | Spotify: {} | OMR: {}",
        if (config.llmConfigured) config.anthropicModel else "not configured",
        if (config.spotifyConfigured) "configured" else "not configured",
        if (backend.omr.available) "available" else "not available")
    if (backend.auth.devices().none { !it.revoked }) {
        log.info("No phone paired yet. Pair code (valid {} min): {}  - or open {}/admin", config.pairCodeTtlMinutes, backend.auth.newPairCode(), config.publicBaseUrl)
    }

    if (config.notesBackgroundJobs) backend.startBackgroundJobs()
    Runtime.getRuntime().addShutdownHook(Thread { http.close(); db.close() })
    embeddedServer(Netty, port = config.port, host = config.host) { keysAgainModule(backend) }.start(wait = true)
}
