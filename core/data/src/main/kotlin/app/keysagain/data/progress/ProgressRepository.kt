package app.keysagain.data.progress

import app.keysagain.data.TimeSource
import app.keysagain.data.db.KeysAgainDatabase
import app.keysagain.data.db.ProgressCountersEntity
import app.keysagain.data.db.RecordingRow
import app.keysagain.data.db.toModel
import app.keysagain.data.repo.DataProfileRepository
import app.keysagain.model.Achievement
import app.keysagain.model.Recording
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** Headline numbers for the Progress screen, widget and watch tile. */
data class ProgressSummary(
    val todayEpochDay: Long,
    val streak: StreakState,
    val level: LevelInfo,
    val todayMs: Long,
    val weekMs: Long,
    val goalMinutes: Int,
    val totalMs: Long,
    val totalSessions: Int,
) {
    val todayMinutes: Int get() = (todayMs / 60_000).toInt()
    val weekMinutes: Int get() = (weekMs / 60_000).toInt()
    val goalMet: Boolean get() = todayMs >= goalMinutes * 60_000L
}

/** One take with a MIDI recording, for before-and-after comparisons. */
data class TakeRecording(
    val recording: Recording,
    val pieceId: String,
    val startEpochMs: Long,
    val score: Double?,
    val durationMs: Long,
)

/** Recordings of one piece, oldest first. [first] and [latest] are the default before/after pair. */
data class PieceRecordings(val pieceId: String, val takes: List<TakeRecording>) {
    val first get() = takes.first()
    val latest get() = takes.last()
}

data class AchievementStatus(val def: AchievementDef, val earned: Achievement?)

/** Read side of progress: summaries, trends, recordings and achievements. Writes go through [ProgressEngine]. */
@Singleton
class ProgressRepository @Inject constructor(
    private val db: KeysAgainDatabase,
    private val profiles: DataProfileRepository,
    private val time: TimeSource,
) {
    fun today(): Long = time.today()

    /** Live summary for the day the flow was collected on. Re-collect after midnight (screens do on resume). */
    fun observeSummary(): Flow<ProgressSummary> {
        val today = time.today()
        val weekStart = ProgressMath.weekStart(today)
        return combine(
            db.progress().observeCounters(),
            db.sessions().observeDayTotals(weekStart, today),
            profiles.profile.map { it.dailyMinutes }.distinctUntilChanged(),
        ) { counters, week, goal -> build(today, counters, week.map { it.toModel() }, goal) }
            .distinctUntilChanged()
    }

    suspend fun summary(): ProgressSummary = observeSummary().first()

    fun observeDayTotals(fromDay: Long, toDay: Long): Flow<List<DayTotal>> =
        db.sessions().observeDayTotals(fromDay, toDay).map { l -> l.map { it.toModel() } }

    fun observePieceRecordings(): Flow<List<PieceRecordings>> = db.sessions().observePieceRecordings().map(::group)

    fun observeAchievements(): Flow<List<AchievementStatus>> = profiles.achievements.map { earned ->
        val byType = earned.associateBy { it.type }
        AchievementCatalog.all.map { AchievementStatus(it, byType[it.type]) }
    }

    private fun build(today: Long, c: ProgressCountersEntity?, week: List<DayTotal>, goal: Int): ProgressSummary {
        val cached = StreakState(c?.currentStreak ?: 0, c?.longestStreak ?: 0, c?.lastPracticeEpochDay, false)
        return ProgressSummary(
            todayEpochDay = today,
            streak = Streaks.asOf(cached, today),
            level = XpRules.levelFor(c?.totalXp ?: 0),
            todayMs = week.firstOrNull { it.epochDay == today }?.totalMs ?: 0,
            weekMs = week.sumOf { it.totalMs },
            goalMinutes = goal,
            totalMs = c?.totalMs ?: 0,
            totalSessions = c?.totalSessions ?: 0,
        )
    }

    companion object {
        internal fun group(rows: List<RecordingRow>): List<PieceRecordings> =
            rows.groupBy { it.pieceId }.map { (piece, takes) ->
                PieceRecordings(piece, takes.map {
                    TakeRecording(Recording(it.sessionId, it.midiPath, it.audioPath), piece, it.startEpochMs, it.overallScore ?: it.accuracy?.times(100), it.durationMs)
                })
            }.sortedByDescending { it.latest.startEpochMs }
    }
}
