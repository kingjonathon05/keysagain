package app.keysagain.backend.notes

import app.keysagain.backend.ApiException
import app.keysagain.backend.Backend
import app.keysagain.model.Difficulty
import app.keysagain.model.NotesSource
import app.keysagain.model.remote.ApiErrorCodes
import app.keysagain.model.remote.FindAllRequest
import app.keysagain.model.remote.MatchAction
import app.keysagain.model.remote.NotesSearchEvent
import app.keysagain.model.remote.NotesSourceToggle
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray

private const val MAX_LIBRARY_FILE = 8 * 1024 * 1024
private val MIDI = ContentType("audio", "midi")
private val NDJSON = ContentType("application", "x-ndjson")

private fun bad(msg: String): Nothing = throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.BAD_REQUEST, msg)

/** Find Notes endpoints under /api/notes (device-token auth from the enclosing route). See docs/BACKEND_API.md. */
fun Route.notesRoutes(b: Backend) {
    val notes = b.notes
    route("/notes") {
        get("/search") {
            val p = call.request.queryParameters
            val q = p["q"]?.trim()?.takeIf { it.isNotEmpty() } ?: bad("q is required")
            if (q.length > 200) bad("q is too long")
            val sources = p["sources"]?.takeIf { it.isNotBlank() }?.split(',')?.map { s ->
                runCatching { NotesSource.valueOf(s.trim().uppercase()) }.getOrNull() ?: bad("Unknown source '$s'")
            }?.toSet()
            val low = p["low"]?.let { it.toIntOrNull() ?: bad("low must be a MIDI note number") } ?: 36
            val high = p["high"]?.let { it.toIntOrNull() ?: bad("high must be a MIDI note number") } ?: 96
            if (low !in 0..127 || high !in 0..127 || low >= high) bad("low/high must be 0..127 with low < high")
            val req = NotesSearchRequest(
                q = q,
                artist = p["artist"]?.trim()?.takeIf { it.isNotEmpty() }?.take(200),
                durationMs = p["durationMs"]?.let { it.toLongOrNull() ?: bad("durationMs must be a number") }?.takeIf { it > 0 },
                sources = sources,
                low = low, high = high,
                pianoOnly = p["pianoOnly"]?.toBooleanStrictOrNull() ?: false,
                difficulty = p["difficulty"]?.takeIf { it.isNotBlank() }?.let { d -> runCatching { Difficulty.valueOf(d.uppercase()) }.getOrNull() ?: bad("difficulty must be EASY, MEDIUM or HARD") },
            )
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respondTextWriter(NDJSON) {
                notes.engine.search(req).collect { ev ->
                    write(NotesService.json.encodeToString(NotesSearchEvent.serializer(), ev))
                    write("\n")
                    flush()
                }
            }
        }

        get("/file/{resultId}") {
            val id = call.parameters["resultId"]!!
            val (result, cand) = withContext(Dispatchers.IO) { notes.store.result(id) }
                ?: throw ApiException(HttpStatusCode.NotFound, ApiErrorCodes.NOT_FOUND, "Unknown or expired result; search again")
            val bytes = withContext(Dispatchers.IO) { notes.store.blob(result.fileHash) }
                ?: try {
                    notes.engine.fileFor(cand).bytes
                } catch (e: SourceException) {
                    throw ApiException(HttpStatusCode.BadGateway, ApiErrorCodes.UPSTREAM_ERROR, "${result.source.label}: ${e.message}")
                }
            call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"${result.fileHash.take(16)}.mid\"")
            call.respondBytes(bytes, MIDI)
        }

        get("/sources") { call.respond(notes.sourceStatus(refresh = true)) }

        put("/sources") {
            val toggles = call.receive<List<NotesSourceToggle>>()
            withContext(Dispatchers.IO) {
                toggles.forEach { t ->
                    try {
                        notes.store.setSource(t.source, t.enabled, t.weight)
                    } catch (e: IllegalArgumentException) {
                        bad(e.message ?: "bad source")
                    }
                }
            }
            call.respond(notes.sourceStatus(refresh = false))
        }

        put("/library/file/{fileHash}") {
            val hash = call.parameters["fileHash"]!!.lowercase()
            if (!hash.matches(Regex("[0-9a-f]{64}"))) bad("fileHash must be a sha-256 in hex")
            val bytes = call.receiveChannel().readRemaining(MAX_LIBRARY_FILE + 1L).readByteArray()
            if (bytes.size > MAX_LIBRARY_FILE) throw ApiException(HttpStatusCode.PayloadTooLarge, ApiErrorCodes.BAD_REQUEST, "File is larger than 8 MB")
            if (bytes.isEmpty()) bad("Empty body")
            if (NotesStore.sha256(bytes) != hash) bad("The bytes don't match fileHash")
            withContext(Dispatchers.IO) { notes.store.putBlob(bytes, pinned = true) }
            call.respond(HttpStatusCode.NoContent)
        }

        get("/library/file/{fileHash}") {
            val hash = call.parameters["fileHash"]!!.lowercase()
            val bytes = withContext(Dispatchers.IO) { notes.store.blob(hash) }
                ?: throw ApiException(HttpStatusCode.NotFound, ApiErrorCodes.NOT_FOUND, "No file with that hash on the backend")
            call.respondBytes(bytes, MIDI)
        }

        post("/find-all") {
            val req = call.receive<FindAllRequest>()
            if (req.autoSaveThreshold !in 0..100) bad("autoSaveThreshold must be 0..100")
            if (req.lowestNote !in 0..127 || req.highestNote !in 0..127 || req.lowestNote >= req.highestNote) bad("lowestNote/highestNote must be 0..127 with lowest < highest")
            call.respond(withContext(Dispatchers.IO) { notes.findAll.start(req) })
        }

        get("/find-all") { call.respond(notes.findAll.status()) }

        post("/matches/{spotifyTrackId}") {
            val a = call.receive<MatchAction>()
            call.respond(withContext(Dispatchers.IO) { notes.findAll.action(call.parameters["spotifyTrackId"]!!, a) })
        }
    }
}
