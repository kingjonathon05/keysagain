package app.keysagain.backend.sync

import app.keysagain.model.CoachMessage
import app.keysagain.model.DailyPlan
import app.keysagain.model.ReviewItem
import app.keysagain.model.SkillSnapshot
import app.keysagain.model.Song
import app.keysagain.model.UserProfile
import app.keysagain.model.remote.SessionRecord
import app.keysagain.model.remote.Stamped
import app.keysagain.model.remote.SyncPullResponse
import app.keysagain.model.remote.SyncPushRequest
import app.keysagain.model.remote.SyncPushResponse

/** Phone <-> backend sync (last write wins on [Stamped.updatedAtMs]). */
class SyncService(private val store: RecordStore, private val clock: () -> Long = System::currentTimeMillis) {

    fun push(deviceId: String, req: SyncPushRequest): SyncPushResponse {
        val origin = Origins.device(deviceId)
        var accepted = 0
        var stale = 0
        fun <T> apply(type: RecordType, items: List<Stamped<T>>, ser: kotlinx.serialization.KSerializer<T>, id: (T) -> String) {
            items.forEach { if (store.put(type, id(it.value), it, ser, origin)) accepted++ else stale++ }
        }
        apply(RecordType.SESSION, req.sessions, SessionRecord.serializer()) { it.session.id }
        apply(RecordType.SKILL, req.skillSnapshots, SkillSnapshot.serializer()) { it.epochDay.toString() }
        apply(RecordType.REVIEW, req.reviewItems, ReviewItem.serializer()) { it.id }
        apply(RecordType.PLAN, req.plans, DailyPlan.serializer()) { it.epochDay.toString() }
        apply(RecordType.SONG, req.songs, Song.serializer()) { it.spotifyTrackId }
        req.profile?.let { apply(RecordType.PROFILE, listOf(it), UserProfile.serializer()) { PROFILE_ID } }
        return SyncPushResponse(accepted, stale, clock())
    }

    fun pull(deviceId: String, since: Long): SyncPullResponse {
        val origin = Origins.device(deviceId)
        val cursor = store.maxSeq()
        return SyncPullResponse(
            cursor = cursor,
            plans = store.changedSince(RecordType.PLAN, DailyPlan.serializer(), since, origin).filter { it.seq <= cursor }.map { it.stamped },
            songs = store.changedSince(RecordType.SONG, Song.serializer(), since, origin).filter { it.seq <= cursor }.map { it.stamped },
            sessions = store.changedSince(RecordType.SESSION, SessionRecord.serializer(), since, origin).filter { it.seq <= cursor }.map { it.stamped },
            messages = store.changedSince(RecordType.MESSAGE, CoachMessage.serializer(), since, origin).filter { it.seq <= cursor }.map { it.stamped },
            serverTimeMs = clock(),
        )
    }

    companion object {
        const val PROFILE_ID = "me"
    }
}
