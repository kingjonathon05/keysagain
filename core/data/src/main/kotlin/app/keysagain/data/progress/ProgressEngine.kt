package app.keysagain.data.progress

import android.util.Log
import androidx.room.withTransaction
import app.keysagain.data.DataScope
import app.keysagain.data.TimeSource
import app.keysagain.data.db.KeysAgainDatabase
import app.keysagain.data.db.ProgressCountersEntity
import app.keysagain.data.db.toEntity
import app.keysagain.data.db.toModel
import app.keysagain.data.files.RecordingFiles
import app.keysagain.data.repo.DataProfileRepository
import app.keysagain.data.repo.RoomReviewRepository
import app.keysagain.model.Achievement
import app.keysagain.model.HandsSetting
import app.keysagain.model.PieceLibrary
import app.keysagain.model.Recording
import app.keysagain.model.ReviewKind
import app.keysagain.model.ScoredNote
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SkillSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** Notified (off the saving coroutine) whenever progress changes: widget refresh, Wear tile push. */
fun interface ProgressListener {
    suspend fun onProgressChanged(summary: ProgressSummary)
}

/**
 * Everything that happens when a session is saved, in one place and serialised by a mutex:
 * XP, streak counters, repertoire review items (SM-2), skill radar, achievements, listener fan-out.
 */
@Singleton
class ProgressEngine @Inject constructor(
    private val db: KeysAgainDatabase,
    private val profiles: DataProfileRepository,
    private val reviews: RoomReviewRepository,
    private val files: RecordingFiles,
    private val pieceLibrary: Provider<PieceLibrary>,
    private val listeners: Provider<Set<@JvmSuppressWildcards ProgressListener>>,
    private val summaries: Provider<ProgressRepository>,
    private val time: TimeSource,
    @DataScope private val scope: CoroutineScope,
) {
    private val mutex = Mutex()
    private val radar = SkillRadarCalculator()

    suspend fun record(session: Session, notes: List<ScoredNote>, recording: Recording?) {
        mutex.withLock {
            val zone = time.zone()
            val day = ProgressMath.epochDay(session.startEpochMs, zone)
            val profile = profiles.profile.first()
            val sessions = db.sessions()

            // XP needs the day's total before this session (re-saves of the same id are excluded).
            val priorMs = sessions.dayTotalMsExcluding(day, session.id)
            val afterMs = priorMs + session.durationMs
            val goalMs = profile.dailyMinutes.coerceAtLeast(1) * 60_000L
            val reachedGoal = priorMs < goalMs && afterMs >= goalMs
            val dayNowCounts = priorMs < Streaks.MIN_PRACTICE_MS_PER_DAY && afterMs >= Streaks.MIN_PRACTICE_MS_PER_DAY
            val streakIfCounted = if (dayNowCounts) {
                val days = (sessions.practiceDays(Streaks.MIN_PRACTICE_MS_PER_DAY).filter { it != day } + day).sorted()
                Streaks.compute(days.toLongArray(), day).current
            } else 0
            val xp = XpRules.sessionXp(session, reachedGoal, streakIfCounted)

            val stored = recording?.let { runCatching { files.adopt(it) }.getOrElse { e -> Log.w(TAG, "Recording not adopted", e); it } }
            sessions.saveAll(
                session.toEntity(day, xp),
                notes.mapIndexed { i, n -> n.copy(sessionId = session.id).toEntity(i) },
                stored?.let { app.keysagain.data.db.RecordingEntity(session.id, it.midiPath, it.audioPath) },
            )

            val counters = refreshCounters()
            updateRepertoire(session, day)

            val learned = db.reviews().countPieces()
            val skills = radar.apply(profile.skills, session, notes, learned)
            if (skills != profile.skills) profiles.update { it.copy(skills = skills) }
            if (skills.isNotEmpty()) db.skills().upsert(SkillSnapshot(day, skills).toEntity()) // end-of-day value

            awardAchievements(counters, session, notes)
        }
        notifyListeners()
    }

    /** Recomputes counters from the session table and stores them. */
    suspend fun refreshCounters(): ProgressCountersEntity {
        val s = db.sessions()
        val streak = Streaks.compute(s.practiceDays(Streaks.MIN_PRACTICE_MS_PER_DAY).toLongArray(), time.today())
        val c = ProgressCountersEntity(
            currentStreak = streak.current,
            longestStreak = streak.longest,
            lastPracticeEpochDay = streak.lastPracticeEpochDay,
            totalXp = s.totalXp(),
            totalMs = s.totalMs(),
            totalSessions = s.count(),
            updatedEpochMs = time.nowMs(),
        )
        db.progress().upsertCounters(c)
        return c
    }

    /**
     * Pieces become review items once learned: a full-tempo, hands-together take scoring 85+. After that,
     * a REVIEW session (or any practice once the item is due) grades the item with SM-2.
     */
    private suspend fun updateRepertoire(session: Session, day: Long) {
        val pieceId = session.pieceId ?: return
        val raw = sessionScore(session) ?: return
        val effective = effectiveReviewScore(session, raw)
        val dao = db.reviews()
        val existing = dao.byRef(ReviewKind.PIECE.name, pieceId)
        if (existing != null) {
            val counts = session.mode == SessionMode.REVIEW || existing.dueEpochDay <= day
            if (counts && existing.lastReviewedEpochDay != day) {
                db.withTransaction { reviews.gradeRow(existing, Sm2.gradeFromScore(effective), day) }
            }
            return
        }
        if (!isLearned(session, raw)) return
        val title = pieceTitle(pieceId) // resolved outside the transaction: PieceLibrary may hop threads
        db.withTransaction {
            if (dao.byRef(ReviewKind.PIECE.name, pieceId) != null) return@withTransaction
            val row = Sm2.newItem(ReviewKind.PIECE, pieceId, title, day).toEntity(null, null, day)
            dao.upsert(row)
            reviews.gradeRow(row, Sm2.gradeFromScore(effective), day)
        }
    }

    private suspend fun pieceTitle(pieceId: String): String =
        runCatching { pieceLibrary.get().piece(pieceId)?.title }.getOrNull()
            ?: db.userPieces().get(pieceId)?.title
            ?: pieceId

    private suspend fun awardAchievements(c: ProgressCountersEntity, session: Session, notes: List<ScoredNote>) {
        val s = db.sessions()
        val already = db.progress().achievementTypes().toSet()
        val summary = session.summary
        val stats = AchievementStats(
            totalSessions = c.totalSessions,
            totalMinutes = c.totalMs / 60_000,
            currentStreak = c.currentStreak,
            longestStreak = c.longestStreak,
            level = XpRules.levelFor(c.totalXp).level,
            piecesLearned = db.reviews().countPieces(),
            reviewSessions = s.countMode(SessionMode.REVIEW.name),
            placementDone = s.countMode(SessionMode.PLACEMENT.name) > 0 || profiles.profile.first().placementDone,
            lastSessionCleanAccuracy = summary?.takeIf { it.notesExpected >= 20 }?.accuracy,
            lastSessionHour = ProgressMath.localHour(session.startEpochMs, time.zone()),
            lastSessionMinutes = session.durationMs / 60_000,
            distinctModes = s.distinctModes(),
        )
        val now = time.nowMs()
        for (type in AchievementCatalog.newlyEarned(stats, already)) profiles.award(Achievement(type, now))
    }

    /**
     * Rebuilds derived data from the session table: XP per session, counters, skill history and the
     * profile's current skills. Use after importing or editing history, or after a rule change.
     */
    suspend fun rebuild() {
        mutex.withLock {
            val zone = time.zone()
            val sessions = db.sessions().allAscending()
            val goalMs = profiles.profile.first().dailyMinutes.coerceAtLeast(1) * 60_000L
            val dayTotals = HashMap<Long, Long>()
            val counted = ArrayList<Long>()
            db.withTransaction {
                for (e in sessions) {
                    val prior = dayTotals[e.localEpochDay] ?: 0L
                    val after = prior + e.durationMs
                    dayTotals[e.localEpochDay] = after
                    val nowCounts = prior < Streaks.MIN_PRACTICE_MS_PER_DAY && after >= Streaks.MIN_PRACTICE_MS_PER_DAY
                    val streak = if (nowCounts) {
                        counted += e.localEpochDay
                        Streaks.compute(counted.toLongArray(), e.localEpochDay).current
                    } else 0
                    val xp = XpRules.sessionXp(e.toModel(), prior < goalMs && after >= goalMs, streak)
                    if (xp != e.xp) db.sessions().setXp(e.id, xp)
                }
            }
            val models = sessions.map { it.toModel() }
            val dayOf = sessions.associate { it.id to it.localEpochDay }
            val snapshots = radar.rebuild(
                models,
                notesFor = { id -> db.sessions().notes(id).map { it.toModel() } },
                epochDayOf = { dayOf[it.id] ?: ProgressMath.epochDay(it.startEpochMs, zone) },
                learnedPiecesAsOf = { d -> db.reviews().countPiecesAsOf(d) },
            )
            db.skills().replaceAll(snapshots.map { it.toEntity() })
            snapshots.lastOrNull()?.let { last -> profiles.update { it.copy(skills = last.scores) } }
            refreshCounters()
        }
        notifyListeners()
    }

    /** Pushes the current summary to listeners (widget, watch). Safe to call any time, e.g. at app start. */
    fun notifyListeners() {
        scope.launch {
            val summary = runCatching { summaries.get().summary() }.getOrElse { Log.w(TAG, "No summary", it); return@launch }
            for (l in listeners.get()) {
                runCatching { l.onProgressChanged(summary) }.onFailure { Log.w(TAG, "Listener ${l::class.java.simpleName} failed", it) }
            }
        }
    }

    companion object {
        private const val TAG = "ProgressEngine"
        const val LEARNED_SCORE = 85.0
        const val LEARNED_TEMPO = 90

        fun sessionScore(s: Session): Double? =
            s.overallScore ?: s.summary?.let { 100 * (0.6 * it.accuracy + 0.3 * it.timingScore + 0.1 * it.dynamicsScore) }

        fun isLearned(s: Session, score: Double): Boolean {
            if (s.mode !in LEARNING_MODES) return false
            val sum = s.summary
            val hands = sum?.hands ?: HandsSetting.BOTH
            val tempo = sum?.tempoPercent ?: 100
            return score >= LEARNED_SCORE && hands == HandsSetting.BOTH && tempo >= LEARNED_TEMPO
        }

        /** Slow or one-handed run-throughs count for less when grading a review. */
        fun effectiveReviewScore(s: Session, score: Double): Double {
            val sum = s.summary ?: return score
            var e = score * (sum.tempoPercent / 100.0).coerceAtMost(1.0)
            if (sum.hands != HandsSetting.BOTH) e = minOf(e, 70.0)
            return e
        }

        private val LEARNING_MODES = setOf(SessionMode.PRACTICE_FLOW, SessionMode.REVIEW, SessionMode.LESSON, SessionMode.PLACEMENT)
    }
}

