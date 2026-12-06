package app.keysagain.remote.sync

import app.keysagain.model.CoachMessage
import app.keysagain.model.CoachStore
import app.keysagain.model.DailyPlan
import app.keysagain.model.PieceLibrary
import app.keysagain.model.ProfileRepository
import app.keysagain.model.ReviewItem
import app.keysagain.model.ReviewRepository
import app.keysagain.model.Session
import app.keysagain.model.SessionRepository
import app.keysagain.model.SkillSnapshot
import app.keysagain.model.Song
import app.keysagain.model.SongRepository
import app.keysagain.model.UserProfile
import app.keysagain.model.remote.SessionRecord
import app.keysagain.model.remote.Stamped
import app.keysagain.model.remote.SyncPushRequest
import app.keysagain.remote.api.BackendApi
import app.keysagain.remote.api.BackendException
import app.keysagain.remote.api.Endpoint
import app.keysagain.remote.notes.FindNotesSync
import app.keysagain.remote.settings.RemoteSettingsStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId

data class SyncResult(val pushed: Int, val pulled: Int, val stale: Int, val skipped: Boolean = false)

/**
 * Two-way sync with the backend. Push: every local record whose content hash differs from the ledger goes up
 * stamped with now. Pull: plans, songs, logged sessions and coach messages written elsewhere since the cursor
 * come down and are applied when newer than the phone's copy (last write wins).
 */
class SyncEngine(
    private val api: BackendApi,
    private val settings: RemoteSettingsStore,
    private val ledger: LedgerStore,
    private val sessions: SessionRepository,
    private val profiles: ProfileRepository,
    private val reviews: ReviewRepository,
    private val songs: SongRepository,
    private val coach: CoachStore,
    private val pieces: PieceLibrary?,
    private val json: Json,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** Find Notes library sync (songs, files, picks, find-all status); null = not synced. */
    private val findNotes: FindNotesSync? = null,
) {
    private val mutex = Mutex()

    /** Runs one full sync. Throws [BackendException] on failure; records the outcome in settings either way. */
    suspend fun sync(): SyncResult = mutex.withLock {
        val s = settings.current()
        if (!s.isPaired) return SyncResult(0, 0, 0, skipped = true)
        val ep = Endpoint(s.backendUrl!!, s.deviceToken)
        try {
            val book = ledger.load().toMutableMap()
            val (pushed, stale) = push(ep, book)
            ledger.save(book)
            val (pulled, cursor) = pull(ep, s.pullCursor, book)
            ledger.save(book)
            findNotes?.let { fn ->
                // Bytes and conversions never fail the sync; per-file errors are logged and retried next time.
                fn.transfer(book)
                ledger.save(book)
            }
            settings.update { it.copy(lastSyncMs = clock(), lastSyncError = null, pullCursor = cursor) }
            SyncResult(pushed, pulled, stale)
        } catch (e: BackendException) {
            settings.update { it.copy(lastSyncError = e.message) }
            throw e
        }
    }

    private class Pending<T>(val key: String, val hash: String, val stamped: Stamped<T>)

    private fun <T> diff(book: Map<String, LedgerEntry>, key: String, hashOf: T, ser: KSerializer<T>, value: T, now: Long, out: MutableList<Pending<T>>) {
        val hash = contentHash(json.encodeToJsonElement(ser, hashOf))
        if (book[key]?.hash != hash) out += Pending(key, hash, Stamped(value, now))
    }

    private suspend fun push(ep: Endpoint, book: MutableMap<String, LedgerEntry>): Pair<Int, Int> {
        val now = clock()
        val today = Instant.ofEpochMilli(now).atZone(zone()).toLocalDate().toEpochDay()

        val sessionPending = mutableListOf<Pending<Session>>()
        sessions.observeSessions(0).first().forEach { diff(book, "session:${it.id}", it, Session.serializer(), it, now, sessionPending) }
        val skills = mutableListOf<Pending<SkillSnapshot>>()
        profiles.observeSkillHistory().first().forEach { diff(book, "skill:${it.epochDay}", it, SkillSnapshot.serializer(), it, now, skills) }
        val reviewPending = mutableListOf<Pending<ReviewItem>>()
        reviews.observeAll().first().forEach { diff(book, "review:${it.id}", it, ReviewItem.serializer(), it, now, reviewPending) }
        val songPending = mutableListOf<Pending<Song>>()
        songs.observeWishlist().first().forEach { diff(book, "song:${it.spotifyTrackId}", it, Song.serializer(), it, now, songPending) }
        val planPending = mutableListOf<Pending<DailyPlan>>()
        for (day in today - PLAN_WINDOW_PAST..today + PLAN_WINDOW_FUTURE) {
            coach.observePlan(day).first()?.let { diff(book, "plan:$day", it, DailyPlan.serializer(), it, now, planPending) }
        }
        val profilePending = mutableListOf<Pending<UserProfile>>()
        profiles.profile.first().let { diff(book, "profile:me", it, UserProfile.serializer(), it, now, profilePending) }
        val findNotesPending = findNotes?.collectPush(book, now)?.takeUnless { it.isEmpty }

        var accepted = 0
        var stale = 0
        // Sessions go up in batches so a first sync with a long history stays within request limits.
        val sessionRecords = sessionPending.map { p ->
            val title = p.stamped.value.pieceId?.let { id -> runCatching { pieces?.piece(id)?.title }.getOrNull() }
            Pending(p.key, p.hash, Stamped(SessionRecord(p.stamped.value, pieceTitle = title), p.stamped.updatedAtMs))
        }
        val sessionBatches = sessionRecords.chunked(SESSION_BATCH).ifEmpty { listOf(emptyList()) }
        sessionBatches.forEachIndexed { i, batch ->
            val first = i == 0
            val req = SyncPushRequest(
                sessions = batch.map { it.stamped },
                skillSnapshots = if (first) skills.map { it.stamped } else emptyList(),
                reviewItems = if (first) reviewPending.map { it.stamped } else emptyList(),
                plans = if (first) planPending.map { it.stamped } else emptyList(),
                songs = if (first) songPending.map { it.stamped } else emptyList(),
                profile = if (first) profilePending.firstOrNull()?.stamped else null,
                findNotes = if (first) findNotesPending?.request else null,
            )
            if (req.isEmpty()) return@forEachIndexed
            val res = api.push(ep, req)
            accepted += res.accepted
            stale += res.stale
            batch.forEach { book[it.key] = LedgerEntry(it.hash, it.stamped.updatedAtMs) }
            if (first) {
                (skills + reviewPending + planPending + songPending + profilePending).forEach {
                    book[it.key] = LedgerEntry(it.hash, it.stamped.updatedAtMs)
                }
                findNotesPending?.ledger?.let(book::putAll)
            }
        }
        return accepted to stale
    }

    private suspend fun pull(ep: Endpoint, since: Long, book: MutableMap<String, LedgerEntry>): Pair<Int, Long> {
        val res = api.pull(ep, since)
        var applied = 0
        fun newer(key: String, stamp: Long) = (book[key]?.updatedAtMs ?: Long.MIN_VALUE) < stamp

        for (p in res.plans) {
            val key = "plan:${p.value.epochDay}"
            if (p.deleted || !newer(key, p.updatedAtMs)) continue
            coach.savePlan(p.value)
            book[key] = LedgerEntry(contentHash(json.encodeToJsonElement(DailyPlan.serializer(), p.value)), p.updatedAtMs)
            applied++
        }
        val songUpdates = res.songs.filter { !it.deleted && newer("song:${it.value.spotifyTrackId}", it.updatedAtMs) }
        if (songUpdates.isNotEmpty()) {
            songs.upsert(songUpdates.map { it.value })
            songUpdates.forEach {
                book["song:${it.value.spotifyTrackId}"] = LedgerEntry(contentHash(json.encodeToJsonElement(Song.serializer(), it.value)), it.updatedAtMs)
            }
            applied += songUpdates.size
        }
        for (r in res.sessions) {
            val session = r.value.session
            val key = "session:${session.id}"
            if (r.deleted || sessions.session(session.id) != null) continue
            sessions.save(session, emptyList())
            book[key] = LedgerEntry(contentHash(json.encodeToJsonElement(Session.serializer(), session)), r.updatedAtMs)
            applied++
        }
        for (m in res.messages) {
            val key = "message:${m.value.id}"
            if (m.deleted || book.containsKey(key)) continue
            coach.add(m.value)
            book[key] = LedgerEntry(contentHash(json.encodeToJsonElement(CoachMessage.serializer(), m.value)), m.updatedAtMs)
            applied++
        }
        res.findNotes?.let { fn -> findNotes?.let { applied += it.apply(fn, book) } }
        return applied to res.cursor
    }

    private fun SyncPushRequest.isEmpty() =
        sessions.isEmpty() && skillSnapshots.isEmpty() && reviewItems.isEmpty() && plans.isEmpty() && songs.isEmpty() && profile == null &&
            findNotes == null

    companion object {
        const val PLAN_WINDOW_PAST = 14L
        const val PLAN_WINDOW_FUTURE = 14L
        const val SESSION_BATCH = 200
    }
}
