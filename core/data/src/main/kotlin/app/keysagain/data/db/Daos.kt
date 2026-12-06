package app.keysagain.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Upsert suspend fun upsert(session: SessionEntity)
    @Insert suspend fun insertNotes(notes: List<ScoredNoteEntity>)
    @Query("DELETE FROM scored_notes WHERE sessionId = :sessionId") suspend fun deleteNotes(sessionId: String)
    @Upsert suspend fun upsertRecording(recording: RecordingEntity)

    @Transaction
    suspend fun saveAll(session: SessionEntity, notes: List<ScoredNoteEntity>, recording: RecordingEntity?) {
        upsert(session)
        deleteNotes(session.id)
        if (notes.isNotEmpty()) insertNotes(notes)
        if (recording != null) upsertRecording(recording)
    }

    @Query("SELECT * FROM sessions WHERE startEpochMs >= :sinceEpochMs ORDER BY startEpochMs DESC")
    fun observeSince(sinceEpochMs: Long): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions ORDER BY startEpochMs ASC") suspend fun allAscending(): List<SessionEntity>
    @Query("SELECT * FROM sessions WHERE id = :id") suspend fun get(id: String): SessionEntity?
    @Query("SELECT * FROM scored_notes WHERE sessionId = :sessionId ORDER BY seq") suspend fun notes(sessionId: String): List<ScoredNoteEntity>
    @Query("SELECT * FROM recordings WHERE sessionId = :sessionId") suspend fun recording(sessionId: String): RecordingEntity?

    @Query(
        """SELECT localEpochDay AS epochDay, SUM(durationMs) AS totalMs, COUNT(*) AS sessions, AVG(accuracy) AS avgAccuracy, SUM(xp) AS xp
           FROM sessions WHERE localEpochDay BETWEEN :fromDay AND :toDay GROUP BY localEpochDay ORDER BY localEpochDay""",
    )
    fun observeDayTotals(fromDay: Long, toDay: Long): Flow<List<DayTotalRow>>

    /** Ascending days whose total practice reached [minMs]. */
    @Query("SELECT localEpochDay FROM sessions GROUP BY localEpochDay HAVING SUM(durationMs) >= :minMs ORDER BY localEpochDay")
    suspend fun practiceDays(minMs: Long): List<Long>

    @Query("SELECT COALESCE(SUM(durationMs), 0) FROM sessions WHERE localEpochDay = :day AND id != :excludeId")
    suspend fun dayTotalMsExcluding(day: Long, excludeId: String): Long

    @Query("SELECT COALESCE(SUM(durationMs), 0) FROM sessions WHERE localEpochDay = :day")
    fun observeDayTotalMs(day: Long): Flow<Long>

    @Query("SELECT COALESCE(SUM(xp), 0) FROM sessions") suspend fun totalXp(): Long
    @Query("SELECT COALESCE(SUM(durationMs), 0) FROM sessions") suspend fun totalMs(): Long
    @Query("SELECT COUNT(*) FROM sessions") suspend fun count(): Int
    @Query("SELECT COUNT(*) FROM sessions WHERE mode = :mode") suspend fun countMode(mode: String): Int
    @Query("SELECT COUNT(DISTINCT mode) FROM sessions") suspend fun distinctModes(): Int
    @Query("UPDATE sessions SET xp = :xp WHERE id = :id") suspend fun setXp(id: String, xp: Int)

    @Query(
        """SELECT r.sessionId, r.midiPath, r.audioPath, s.pieceId AS pieceId, s.startEpochMs, s.overallScore, s.accuracy, s.durationMs
           FROM recordings r JOIN sessions s ON s.id = r.sessionId
           WHERE s.pieceId IS NOT NULL ORDER BY s.pieceId, s.startEpochMs""",
    )
    fun observePieceRecordings(): Flow<List<RecordingRow>>
}

@Dao
interface KeyboardProfileDao {
    @Query("SELECT * FROM keyboard_profiles ORDER BY name") fun observeAll(): Flow<List<KeyboardProfileEntity>>
    @Upsert suspend fun upsert(profile: KeyboardProfileEntity)
    @Query("DELETE FROM keyboard_profiles WHERE id = :id") suspend fun delete(id: String)
}

@Dao
interface SkillSnapshotDao {
    @Query("SELECT * FROM skill_snapshots ORDER BY epochDay") fun observeAll(): Flow<List<SkillSnapshotEntity>>
    @Upsert suspend fun upsert(snapshot: SkillSnapshotEntity)
    @Upsert suspend fun upsertAll(snapshots: List<SkillSnapshotEntity>)
    @Query("DELETE FROM skill_snapshots") suspend fun clear()

    @Transaction
    suspend fun replaceAll(snapshots: List<SkillSnapshotEntity>) { clear(); upsertAll(snapshots) }
}

@Dao
interface ReviewDao {
    @Query("SELECT * FROM review_items WHERE dueEpochDay <= :today ORDER BY dueEpochDay, title") fun observeDue(today: Long): Flow<List<ReviewItemEntity>>
    @Query("SELECT * FROM review_items ORDER BY dueEpochDay, title") fun observeAll(): Flow<List<ReviewItemEntity>>
    @Query("SELECT * FROM review_items WHERE id = :id") suspend fun get(id: String): ReviewItemEntity?
    @Query("SELECT * FROM review_items WHERE kind = :kind AND refId = :refId") suspend fun byRef(kind: String, refId: String): ReviewItemEntity?
    @Upsert suspend fun upsert(item: ReviewItemEntity)
    @Query("SELECT COUNT(*) FROM review_items WHERE kind = 'PIECE'") suspend fun countPieces(): Int
    @Query("SELECT COUNT(*) FROM review_items WHERE kind = 'PIECE' AND createdEpochDay <= :day") suspend fun countPiecesAsOf(day: Long): Int
    @Query("DELETE FROM review_items WHERE id = :id") suspend fun delete(id: String)
}

@Dao
interface CoachDao {
    @Query("SELECT * FROM coach_messages ORDER BY epochMs") fun observeMessages(): Flow<List<CoachMessageEntity>>
    @Upsert suspend fun upsertMessage(message: CoachMessageEntity)
    @Query("SELECT * FROM daily_plans WHERE epochDay = :epochDay") fun observePlan(epochDay: Long): Flow<DailyPlanEntity?>
    @Upsert suspend fun upsertPlan(plan: DailyPlanEntity)
}

@Dao
interface SongDao {
    @Query("SELECT * FROM songs ORDER BY addedEpochMs DESC, title") fun observeAll(): Flow<List<SongEntity>>
    @Query("SELECT * FROM songs WHERE spotifyTrackId IN (:ids)") suspend fun byIds(ids: List<String>): List<SongEntity>
    @Upsert suspend fun upsertAll(songs: List<SongEntity>)
    @Query("UPDATE songs SET linkedPieceId = :pieceId, wishlistStatus = CASE WHEN wishlistStatus = 'WANT' THEN 'HAVE_NOTES' ELSE wishlistStatus END WHERE spotifyTrackId = :trackId")
    suspend fun link(trackId: String, pieceId: String)
    @Query("UPDATE songs SET wishlistStatus = :status WHERE spotifyTrackId = :trackId") suspend fun setStatus(trackId: String, status: String)
}

@Dao
interface UserPieceDao {
    @Query("SELECT * FROM user_pieces ORDER BY title") fun observeAll(): Flow<List<UserPieceEntity>>
    @Query("SELECT * FROM user_pieces WHERE id = :id") suspend fun get(id: String): UserPieceEntity?
    @Query("SELECT json FROM user_piece_scores WHERE pieceId = :id") suspend fun scoreJson(id: String): String?
    @Upsert suspend fun upsertPiece(piece: UserPieceEntity)
    @Upsert suspend fun upsertScore(score: UserPieceScoreEntity)
    @Query("DELETE FROM user_pieces WHERE id = :id") suspend fun delete(id: String)

    @Transaction
    suspend fun save(piece: UserPieceEntity, score: UserPieceScoreEntity) { upsertPiece(piece); upsertScore(score) }
}

@Dao
interface ProgressDao {
    @Query("SELECT * FROM achievements ORDER BY earnedEpochMs") fun observeAchievements(): Flow<List<AchievementEntity>>
    @Query("SELECT type FROM achievements") suspend fun achievementTypes(): List<String>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAchievement(a: AchievementEntity): Long

    @Query("SELECT * FROM progress_counters WHERE id = 0") fun observeCounters(): Flow<ProgressCountersEntity?>
    @Query("SELECT * FROM progress_counters WHERE id = 0") suspend fun counters(): ProgressCountersEntity?
    @Upsert suspend fun upsertCounters(c: ProgressCountersEntity)
}
