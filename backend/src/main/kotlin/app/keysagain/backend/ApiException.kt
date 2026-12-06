package app.keysagain.backend

import io.ktor.http.HttpStatusCode

/** Thrown by services; StatusPages turns it into an [app.keysagain.model.remote.ApiError] body. */
class ApiException(val status: HttpStatusCode, val code: String, override val message: String) : Exception(message)
