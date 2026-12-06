package app.keysagain.backend.spotify

import app.keysagain.backend.ApiException
import app.keysagain.backend.Backend
import app.keysagain.model.TopRange
import app.keysagain.model.remote.ApiErrorCodes
import app.keysagain.model.remote.FollowRequest
import app.keysagain.model.remote.PickRequest
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Find Notes' Spotify picks under /api/spotify (device-token auth from the enclosing route). */
fun Route.spotifyPickRoutes(b: Backend) {
    get("/spotify/playlists") { call.respond(b.spotify.playlists()) }
    put("/spotify/follows") { call.respond(b.spotify.setFollows(call.receive<FollowRequest>().playlistIds)) }
    get("/spotify/search") { call.respond(b.spotify.searchTracks(call.request.queryParameters["q"].orEmpty())) }
    post("/spotify/picks") { call.respond(b.spotify.pick(call.receive<PickRequest>().trackIds)) }
    delete("/spotify/picks/{trackId}") {
        withContext(Dispatchers.IO) { b.spotify.unpick(call.parameters["trackId"]!!) }
        call.respond(HttpStatusCode.NoContent)
    }
    get("/spotify/picked") {
        val range = call.request.queryParameters["range"]?.let { r ->
            runCatching { TopRange.valueOf(r.uppercase()) }.getOrNull()
                ?: throw ApiException(HttpStatusCode.BadRequest, ApiErrorCodes.BAD_REQUEST, "range must be SHORT, MEDIUM or LONG")
        } ?: TopRange.MEDIUM
        call.respond(b.spotify.pickedSongs(range))
    }
}
