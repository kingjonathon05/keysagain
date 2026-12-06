package app.keysagain.model.remote

import app.keysagain.model.CoachMessage
import app.keysagain.model.DailyPlan
import app.keysagain.model.LlmMessage
import app.keysagain.model.ReviewItem
import app.keysagain.model.Session
import app.keysagain.model.SkillSnapshot
import app.keysagain.model.Song
import app.keysagain.model.UserProfile
import kotlinx.serialization.Serializable

/**
 * Wire DTOs shared by the phone (:core:remote) and the backend (:backend). Documented in docs/BACKEND_API.md.
 * Contract ADDITION by workstream 9 (new file; nothing existing changed).
 */

/** Current backend API version; bumped on breaking wire changes. */
const val BACKEND_API_VERSION = 1

// ---------- Pairing ----------

@Serializable
data class PairRequest(val code: String, val deviceName: String)

@Serializable
data class PairResponse(val deviceId: String, val deviceToken: String, val serverName: String = "Keys Again backend")

@Serializable
data class BackendStatus(
    val apiVersion: Int = BACKEND_API_VERSION,
    val serverTimeMs: Long,
    val deviceId: String? = null,
    val llmConfigured: Boolean = false,
    val llmModel: String? = null,
    val llmTokensToday: Long = 0,
    val llmTokenCapPerDay: Long = 0,
    val llmSpendTodayUsd: Double = 0.0,
    val llmSpendCapPerDayUsd: Double = 0.0,
    val spotifyConfigured: Boolean = false,
    val spotifyConnected: Boolean = false,
    val omrAvailable: Boolean = false,
    val mcpUrl: String? = null,
)

// ---------- Claude proxy ----------

@Serializable
data class LlmCompleteRequest(
    val system: String,
    val messages: List<LlmMessage>,
    val maxTokens: Int = 1024,
)

@Serializable
data class LlmCompleteResponse(
    val text: String,
    val model: String,
    val inputTokens: Long,
    val outputTokens: Long,
    val stopReason: String? = null,
)

/** Error body for every non-2xx /api response. [code] is stable and machine-readable. */
@Serializable
data class ApiError(val code: String, val message: String)

object ApiErrorCodes {
    const val UNAUTHORIZED = "unauthorized"
    const val BAD_REQUEST = "bad_request"
    const val NOT_CONFIGURED = "not_configured"
    const val DAILY_CAP_REACHED = "daily_cap_reached"
    const val UPSTREAM_ERROR = "upstream_error"
    const val REFUSED = "refused"
    const val INVALID_PAIR_CODE = "invalid_pair_code"
    const val NOT_FOUND = "not_found"
    const val OMR_FAILED = "omr_failed"
    const val TOO_MANY_ATTEMPTS = "too_many_attempts"
}

// ---------- Sync ----------

/**
 * One record with its last-write-wins stamp. [updatedAtMs] is the wall-clock time of the edit on the device that
 * made it; the newer stamp wins on both sides. [deleted] marks a tombstone.
 */
@Serializable
data class Stamped<T>(val value: T, val updatedAtMs: Long, val deleted: Boolean = false)

/** A practice session as synced: the [Session] (with its summary) plus readable context for MCP clients. */
@Serializable
data class SessionRecord(
    val session: Session,
    val pieceTitle: String? = null,
    val lessonTitle: String? = null,
    /** Free text, e.g. from `log_practice` ("worked on the bridge of Clair de Lune"). */
    val note: String? = null,
)

@Serializable
data class SyncPushRequest(
    val sessions: List<Stamped<SessionRecord>> = emptyList(),
    val skillSnapshots: List<Stamped<SkillSnapshot>> = emptyList(),
    val reviewItems: List<Stamped<ReviewItem>> = emptyList(),
    val plans: List<Stamped<DailyPlan>> = emptyList(),
    val songs: List<Stamped<Song>> = emptyList(),
    val profile: Stamped<UserProfile>? = null,
    /** Find Notes library + match edits (contract addition). */
    val findNotes: FindNotesSyncPush? = null,
)

@Serializable
data class SyncPushResponse(
    /** Records stored because they were newer than the server's copy. */
    val accepted: Int,
    /** Records ignored because the server already had a newer edit. */
    val stale: Int,
    val serverTimeMs: Long,
)

/**
 * Changes made elsewhere (MCP clients, Spotify import, other devices) since [SyncPullResponse.cursor].
 * Pass the returned cursor back as `since` on the next pull.
 */
@Serializable
data class SyncPullResponse(
    val cursor: Long,
    val plans: List<Stamped<DailyPlan>> = emptyList(),
    val songs: List<Stamped<Song>> = emptyList(),
    val sessions: List<Stamped<SessionRecord>> = emptyList(),
    val messages: List<Stamped<CoachMessage>> = emptyList(),
    val serverTimeMs: Long,
    /** Find Notes library, picked Spotify songs and find-all status (contract addition). */
    val findNotes: FindNotesSyncPull? = null,
)

// ---------- Spotify ----------

@Serializable
data class SpotifyLoginUrl(val url: String, val expiresAtMs: Long)

@Serializable
data class SpotifyStatus(
    val configured: Boolean,
    val connected: Boolean,
    val displayName: String? = null,
    val lastImportMs: Long? = null,
    val importedSongs: Int = 0,
    val lastError: String? = null,
    val importing: Boolean = false,
)
