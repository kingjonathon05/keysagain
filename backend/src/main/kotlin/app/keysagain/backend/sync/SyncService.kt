package app.keysagain.backend.sync

import app.keysagain.model.CoachMessage
import app.keysagain.model.LibrarySong
import app.keysagain.model.PickedSong
import app.keysagain.model.SongFile
import app.keysagain.model.SpotifyMatch
import app.keysagain.model.remote.FindAllStatus
import app.keysagain.model.remote.FindNotesSyncPull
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
class SyncService(
    private val store: RecordStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val findAllStatus: () -> FindAllStatus? = { null },
) {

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
        req.findNotes?.let { fn ->
            apply(RecordType.LIBRARY_SONG, fn.songs, LibrarySong.serializer()) { it.id }
            apply(RecordType.SONG_FILE, fn.files, SongFile.serializer()) { it.id }
            fn.matches.forEach { if (applyMatch(it, origin)) accepted++ else stale++ }
        }
        return SyncPushResponse(accepted, stale, clock())
    }

    /**
     * A phone-side match edit (hide, confirm) lands on the picked song when it is newer than the song's record. The
     * server keeps its search results when the phone sends none.
     */
    private fun applyMatch(m: Stamped<SpotifyMatch>, origin: String): Boolean {
        val rec = store.get(RecordType.PICKED, m.value.spotifyTrackId, PickedSong.serializer()) ?: return false
        if (rec.stamped.deleted || rec.stamped.updatedAtMs >= m.updatedAtMs) return false
        val cur = rec.stamped.value.match
        val incoming = m.value
        val merged = if (incoming.bestResult == null && incoming.alternatives.isEmpty()) incoming.copy(bestResult = cur.bestResult, alternatives = cur.alternatives) else incoming
        return store.put(RecordType.PICKED, rec.id, Stamped(rec.stamped.value.copy(match = merged), m.updatedAtMs), PickedSong.serializer(), origin)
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
            findNotes = FindNotesSyncPull(
                songs = store.changedSince(RecordType.LIBRARY_SONG, LibrarySong.serializer(), since, origin).filter { it.seq <= cursor }.map { it.stamped },
                files = store.changedSince(RecordType.SONG_FILE, SongFile.serializer(), since, origin).filter { it.seq <= cursor }.map { it.stamped },
                picked = store.changedSince(RecordType.PICKED, PickedSong.serializer(), since, origin).filter { it.seq <= cursor }.map { it.stamped },
                findAll = findAllStatus(),
            ),
        )
    }

    companion object {
        const val PROFILE_ID = "me"
    }
}
