package app.keysagain.backend.mcp

import app.keysagain.backend.ApiException
import io.ktor.server.application.call
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.http.ContentType
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.StreamableHttpServerTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.add

/** Who is calling the MCP endpoint: set from the verified OAuth access token. */
data class McpCaller(val clientId: String, val clientName: String)

const val MCP_SERVER_NAME = "keys-again"

private const val INSTRUCTIONS = """Keys Again is the user's piano relearning app. These tools read their practice history,
skill radar, spaced-repetition review queue and daily plans, and can set a day's plan, add songs to their 'want to learn'
wishlist and log practice they did away from the app. Find Notes tools search free MIDI sites for a song, save files to
the user's library and work through their picked Spotify songs. Dates are YYYY-MM-DD in the user's time zone. A daily session is
usually about 15 minutes: warm-up, technique, reading, piece, review. Scores are 0-100."""

/** Builds the MCP server for one request. Stateless: every POST is a complete JSON-RPC exchange. */
fun buildMcpServer(tools: PracticeTools, caller: McpCaller, version: String, notes: NotesTools? = null): Server {
    val server = Server(
        Implementation(name = MCP_SERVER_NAME, version = version, title = "Keys Again"),
        ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
        INSTRUCTIONS.trimIndent(),
    )
    val readOnly = ToolAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = false)
    val write = ToolAnnotations(readOnlyHint = false, destructiveHint = false, openWorldHint = false)

    fun tool(
        name: String, title: String, description: String, schema: ToolSchema, annotations: ToolAnnotations,
        run: suspend (JsonObject) -> JsonObject,
    ) = server.addTool(name = name, description = description, inputSchema = schema, title = title, toolAnnotations = annotations) { req: CallToolRequest ->
        val args = req.arguments ?: JsonObject(emptyMap())
        try {
            val out = withContext(Dispatchers.IO) { run(args) }
            CallToolResult(content = listOf(TextContent(out.toString())), structuredContent = out)
        } catch (e: ApiException) {
            CallToolResult(content = listOf(TextContent(e.message)), isError = true)
        }
    }

    tool(
        "get_practice_summary", "Practice summary",
        "Summarise the user's piano practice over the last N days: minutes per day, streak, sessions by mode, average score, pieces practised with their weak bars, and the most recent sessions.",
        schema { int("days", "How many days back to include, counting today (1-365). Default 7.") },
        readOnly,
    ) { a -> tools.practiceSummary(a.int("days") ?: 7) }

    tool(
        "get_session_details", "Session details",
        "Full results of one practice session: accuracy, wrong/missed/extra notes, timing tendency (rushing or dragging), dynamics, tempo, hands and weak bars. Session ids come from get_practice_summary.",
        schema(required = listOf("session_id")) { string("session_id", "The session id.") },
        readOnly,
    ) { a -> tools.sessionDetails(a.str("session_id") ?: throw ApiException(HttpStatusCode.BadRequest, "bad_request", "session_id is required")) }

    tool(
        "get_skill_radar", "Skill radar",
        "The user's eight skill-radar scores (treble reading, bass reading, rhythm, technique, harmony, ear, hand independence, repertoire; 0-100), change over the last month, their Relearn Path stage and daily-minutes goal.",
        schema { }, readOnly,
    ) { tools.skillRadar() }

    tool(
        "get_daily_plan", "Get daily plan",
        "The practice plan for a date: timed blocks (warm-up, technique, reading, piece, review...), whether each is done, and who wrote it.",
        schema { string("date", "YYYY-MM-DD, 'today' or 'tomorrow'. Default today.") },
        readOnly,
    ) { a -> tools.dailyPlan(tools.parseDate(a.str("date"))) }

    tool(
        "set_daily_plan", "Set daily plan",
        "Set (replace) the practice plan for a date. The phone shows it on its next sync. Keep the total near the user's daily-minutes goal (see get_skill_radar) unless they ask otherwise.",
        schema(required = listOf("date", "blocks")) {
            string("date", "YYYY-MM-DD, 'today' or 'tomorrow'.")
            putJsonObject("blocks") {
                put("type", "array")
                put("description", "Ordered practice blocks.")
                put("minItems", 1); put("maxItems", 12)
                putJsonObject("items") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("kind") {
                            put("type", "string")
                            putJsonArray("enum") { app.keysagain.model.PlanBlockKind.entries.forEach { add(it.name) } }
                        }
                        putJsonObject("minutes") { put("type", "integer"); put("minimum", 1); put("maximum", 180) }
                        putJsonObject("title") { put("type", "string"); put("description", "What to do, e.g. 'G major scale, hands together, 80 bpm'.") }
                        putJsonObject("ref") { put("type", "string"); put("description", "Optional piece, lesson or review item id.") }
                    }
                    putJsonArray("required") { add("kind"); add("minutes"); add("title") }
                }
            }
            string("note", "Optional note shown with the plan, e.g. the reason for it.")
        },
        write,
    ) { a ->
        val blocks = a["blocks"] as? JsonArray ?: throw ApiException(HttpStatusCode.BadRequest, "bad_request", "blocks must be an array")
        tools.setDailyPlan(tools.parseDate(a.str("date")), blocks, a.str("note"), caller.clientName)
    }

    tool(
        "add_song_to_wishlist", "Add song to wishlist",
        "Add a song to the user's 'want to learn' wishlist in the app. Include the Spotify track id when known.",
        schema(required = listOf("title", "artist")) {
            string("title", "Song title.")
            string("artist", "Artist name.")
            string("spotify_track_id", "Optional Spotify track id (the 22-character id, or a spotify:track: URI).")
        },
        write,
    ) { a -> tools.addSong(a.str("title").orEmpty(), a.str("artist").orEmpty(), a.str("spotify_track_id"), caller.clientName) }

    tool(
        "list_repertoire_due", "Repertoire due for review",
        "Pieces, chords, intervals and scales due (or overdue) for spaced-repetition review today, oldest first.",
        schema { }, readOnly,
    ) { tools.repertoireDue() }

    tool(
        "log_practice", "Log practice",
        "Record practice the user did away from the app (e.g. reported by chat). Counts toward their streak and minutes.",
        schema(required = listOf("minutes")) {
            int("minutes", "Minutes practised (1-600).")
            string("note", "What they worked on.")
        },
        write,
    ) { a -> tools.logPractice(a.int("minutes") ?: throw ApiException(HttpStatusCode.BadRequest, "bad_request", "minutes is required"), a.str("note"), caller.clientName) }

    if (notes != null) addNotesTools(::tool, notes, caller, readOnly, write)

    return server
}

private typealias ToolAdder = (String, String, String, ToolSchema, ToolAnnotations, suspend (JsonObject) -> JsonObject) -> Any?

private fun addNotesTools(
    tool: ToolAdder,
    notes: NotesTools, caller: McpCaller, readOnly: ToolAnnotations, write: ToolAnnotations,
) {
    val web = ToolAnnotations(readOnlyHint = true, destructiveHint = false, openWorldHint = true)
    val webWrite = ToolAnnotations(readOnlyHint = false, destructiveHint = false, openWorldHint = true)
    fun required(a: JsonObject, key: String) = a.str(key) ?: throw ApiException(HttpStatusCode.BadRequest, "bad_request", "$key is required")

    tool(
        "search_notes", "Search for notes",
        "Search the free MIDI sources (BitMidi, FreeMidi, MidiWorld, VGMusic, Mutopia) for a song. Returns up to 10 files that pass the quality checks, best match first, each with a result_id, match score (0-100), difficulty and source. Takes up to a minute: sites are asked politely, one request at a time.",
        schema(required = listOf("query")) {
            string("query", "Song title, or title and artist.")
            string("artist", "Optional artist, for a better match score.")
        },
        web,
    ) { a -> notes.searchNotes(required(a, "query"), a.str("artist")) }

    tool(
        "save_notes", "Save notes to library",
        "Save a search result (result_id from search_notes) to the user's Find Notes library. The phone downloads it on its next sync.",
        schema(required = listOf("result_id")) { string("result_id", "The result_id from search_notes.") },
        write,
    ) { a -> notes.saveNotes(required(a, "result_id"), caller.clientName) }

    tool(
        "list_library", "List notes library",
        "Every song in the user's Find Notes library with its file versions (source, match score, difficulty, which is preferred).",
        schema { }, readOnly,
    ) { notes.listLibrary() }

    tool(
        "list_spotify_picks", "List Spotify picks",
        "The Spotify songs the user picked (directly or through followed playlists), most listened first, with their find-notes status.",
        schema { string("status", "Optional filter: NOT_SEARCHED, SEARCHING, FOUND_SAVED, REVIEW, NOT_FOUND or HIDDEN.") },
        readOnly,
    ) { a -> notes.listSpotifyPicks(a.str("status")) }

    tool(
        "find_notes_for_playlist", "Find notes for a playlist",
        "Follow one of the user's Spotify playlists (if not followed yet) and start a background search for notes for every song on it. Matches scoring at least the auto-save threshold (default 85) are saved to the library; the rest wait for review in the app.",
        schema(required = listOf("playlist_name")) { string("playlist_name", "The playlist's name (exact, or a unique part of it).") },
        webWrite,
    ) { a -> notes.findNotesForPlaylist(required(a, "playlist_name")) }

    tool(
        "find_all_status", "Find-all progress",
        "Progress of the background find-all search: songs done, saved, waiting for review, not found.",
        schema { }, readOnly,
    ) { notes.findAllStatus() }
}

/** Schema builder: `schema(required) { string(..); int(..) }`. */
private fun schema(required: List<String> = emptyList(), props: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) =
    ToolSchema(properties = buildJsonObject(props), required = required.takeIf { it.isNotEmpty() })

private fun kotlinx.serialization.json.JsonObjectBuilder.string(name: String, description: String) =
    putJsonObject(name) { put("type", "string"); put("description", description) }

private fun kotlinx.serialization.json.JsonObjectBuilder.int(name: String, description: String) =
    putJsonObject(name) { put("type", "integer"); put("description", description) }

/**
 * Serves MCP over stateless streamable HTTP on the enclosing (authenticated) route: POST carries JSON-RPC,
 * GET/DELETE answer 405 since there are no server-initiated streams or sessions to end.
 */
fun Route.mcpRoutes(caller: RoutingContext.() -> McpCaller, tools: PracticeTools, version: String, notes: NotesTools? = null) {
    post {
        val transport = StreamableHttpServerTransport(StreamableHttpServerTransport.Configuration(enableJsonResponse = true))
        transport.setSessionIdGenerator(null)
        val server = buildMcpServer(tools, caller(), version, notes)
        val session = server.createSession(transport)
        try {
            transport.handleRequest(null, call)
        } finally {
            session.close()
        }
    }
    get { methodNotAllowed() }
    delete { methodNotAllowed() }
}

private suspend fun RoutingContext.methodNotAllowed() {
    call.response.header(HttpHeaders.Allow, HttpMethod.Post.value)
    call.respondText(
        """{"jsonrpc":"2.0","error":{"code":-32000,"message":"Method not allowed. This server is stateless: POST JSON-RPC requests."},"id":null}""",
        ContentType.Application.Json, HttpStatusCode.MethodNotAllowed,
    )
}
