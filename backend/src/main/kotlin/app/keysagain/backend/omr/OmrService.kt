package app.keysagain.backend.omr

import app.keysagain.backend.ApiException
import app.keysagain.backend.BackendConfig
import app.keysagain.model.remote.ApiErrorCodes
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Optical music recognition with the Audiveris CLI (https://github.com/Audiveris/audiveris, AGPL, installed
 * separately on the Mac). Runs `audiveris -batch -export -output <dir> <input>` and returns the MusicXML it writes.
 */
class OmrService(private val config: BackendConfig) {
    private val log = LoggerFactory.getLogger("omr")
    private val permits = Semaphore(1) // Audiveris is memory hungry; one page at a time.

    /** The Audiveris executable, or null if not configured / not present. */
    fun executable(): File? = config.audiverisPath?.let(::File)?.takeIf { it.isFile && it.canExecute() }

    val available get() = executable() != null

    /**
     * Recognises [bytes] (PNG, JPEG, TIFF or PDF, identified by [extension]) and returns uncompressed MusicXML.
     * Throws [ApiException] with a clear message when Audiveris is missing or fails.
     */
    suspend fun recognise(bytes: ByteArray, extension: String): String {
        val exe = executable() ?: throw ApiException(
            HttpStatusCode.ServiceUnavailable, ApiErrorCodes.NOT_CONFIGURED,
            if (config.audiverisPath == null) "OMR is not set up: install Audiveris on the backend Mac and set AUDIVERIS_PATH"
            else "OMR is not available: AUDIVERIS_PATH (${config.audiverisPath}) is not an executable file",
        )
        val ext = extension.lowercase().trimStart('.')
        if (ext !in ALLOWED) throw ApiException(HttpStatusCode.UnsupportedMediaType, ApiErrorCodes.BAD_REQUEST, "Upload a PNG, JPEG, TIFF or PDF")
        if (bytes.isEmpty()) throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.BAD_REQUEST, "Empty upload")
        return permits.withPermit {
            withContext(Dispatchers.IO) {
                val work = Files.createTempDirectory("keysagain-omr").toFile()
                try {
                    val input = File(work, "page.$ext").apply { writeBytes(bytes) }
                    val out = File(work, "out").apply { mkdirs() }
                    val proc = ProcessBuilder(exe.absolutePath, "-batch", "-export", "-output", out.absolutePath, input.absolutePath)
                        .redirectErrorStream(true)
                        .redirectOutput(File(work, "audiveris.log"))
                        .start()
                    if (!proc.waitFor(config.omrTimeoutSeconds, TimeUnit.SECONDS)) {
                        proc.destroyForcibly()
                        throw ApiException(HttpStatusCode.GatewayTimeout, ApiErrorCodes.OMR_FAILED, "Recognition took longer than ${config.omrTimeoutSeconds}s")
                    }
                    val result = out.walkTopDown().filter { it.isFile && (it.extension == "mxl" || it.extension == "xml" || it.extension == "musicxml") }
                        .sortedBy { it.name }.firstOrNull()
                    if (result == null) {
                        val tail = File(work, "audiveris.log").takeIf { it.exists() }?.readLines()?.takeLast(5)?.joinToString(" | ").orEmpty()
                        log.warn("Audiveris exit {} produced no MusicXML: {}", proc.exitValue(), tail)
                        throw ApiException(HttpStatusCode.UnprocessableEntity, ApiErrorCodes.OMR_FAILED, "No music was recognised on this page. Try a sharper, straighter photo.")
                    }
                    if (result.extension == "mxl") unzipMxl(result.readBytes()) else result.readText()
                } finally {
                    work.deleteRecursively()
                }
            }
        }
    }

    companion object {
        private val ALLOWED = setOf("png", "jpg", "jpeg", "tif", "tiff", "pdf")

        /** Extracts the root score from a compressed MusicXML (.mxl) archive, using META-INF/container.xml when present. */
        fun unzipMxl(bytes: ByteArray): String {
            val entries = LinkedHashMap<String, ByteArray>()
            ZipInputStream(bytes.inputStream()).use { zip ->
                generateSequence { zip.nextEntry }.forEach { e -> if (!e.isDirectory) entries[e.name] = zip.readBytes() }
            }
            val rootPath = entries["META-INF/container.xml"]?.toString(Charsets.UTF_8)
                ?.let { Regex("full-path=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }
            val root = rootPath?.let(entries::get)
                ?: entries.entries.firstOrNull { !it.key.startsWith("META-INF") && (it.key.endsWith(".xml") || it.key.endsWith(".musicxml")) }?.value
                ?: throw ApiException(HttpStatusCode.UnprocessableEntity, ApiErrorCodes.OMR_FAILED, "Audiveris output had no score")
            return root.toString(Charsets.UTF_8)
        }
    }
}
