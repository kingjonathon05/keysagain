package app.keysagain.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * Room schema. Enums are stored by name, lists and nested objects as JSON text, so entities stay plain
 * and the mapping to :core:model types lives in Mappers.kt. Indices match the queries in the DAOs.
 */

@Entity(tableName = "keyboard_profiles")
data class KeyboardProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val connectionType: String,
    val lowestNote: Int,
    val highestNote: Int,
    val latencyOffsetMs: Double,
    /** Comma-separated 128 ints, or empty for identity. */
    val velocityCurve: String,
    val updatedEpochMs: Long,
)

@Entity(
    tableName = "sessions",
    indices = [
        Index("startEpochMs"),
        Index("localEpochDay"),
        Index("pieceId"),
        Index("mode"),
    ],
)
data class SessionEntity(
    @PrimaryKey val id: String,
    val startEpochMs: Long,
    val durationMs: Long,
    val mode: String,
    val lessonId: String?,
    val pieceId: String?,
    val exerciseId: String?,
    val keyboardProfileId: String?,
    val overallScore: Double?,
    /** SessionSummary as JSON. */
    val summaryJson: String?,
    /** Denormalised from the summary for aggregate queries (0..1). */
    val accuracy: Double?,
    /** Local calendar day the session started on, fixed at save time (the user's zone then). */
    val localEpochDay: Long,
    val xp: Int,
)

/** One judged note (the plan's NoteEvent entity). [seq] keeps the order the engine produced them in. */
@Entity(
    tableName = "scored_notes",
    primaryKeys = ["sessionId", "seq"],
    foreignKeys = [ForeignKey(entity = SessionEntity::class, parentColumns = ["id"], childColumns = ["sessionId"], onDelete = ForeignKey.CASCADE)],
)
data class ScoredNoteEntity(
    val sessionId: String,
    val seq: Int,
    val expectedNoteId: Int?,
    val expectedPitch: Int?,
    val playedPitch: Int?,
    val timingErrorMs: Double?,
    val velocity: Int?,
    val expectedVelocity: Int?,
    val durationMs: Double?,
    val expectedDurationMs: Double?,
    val hand: String?,
    val finger: Int?,
    val measureIndex: Int?,
    /** Bit i set = Verdict.entries[i]. */
    val verdicts: Int,
    val playedAtNanos: Long?,
)

@Entity(tableName = "skill_snapshots")
data class SkillSnapshotEntity(
    @PrimaryKey val epochDay: Long,
    val trebleReading: Double?,
    val bassReading: Double?,
    val rhythm: Double?,
    val technique: Double?,
    val harmony: Double?,
    val ear: Double?,
    val handIndependence: Double?,
    val repertoire: Double?,
)

@Entity(
    tableName = "review_items",
    indices = [Index("dueEpochDay"), Index(value = ["kind", "refId"], unique = true)],
)
data class ReviewItemEntity(
    @PrimaryKey val id: String,
    val kind: String,
    val refId: String,
    val title: String,
    val intervalDays: Double,
    val ease: Double,
    val dueEpochDay: Long,
    val repetitions: Int,
    val lastReviewedEpochDay: Long?,
    val lastGrade: Int?,
    val createdEpochDay: Long,
)

@Entity(
    tableName = "recordings",
    foreignKeys = [ForeignKey(entity = SessionEntity::class, parentColumns = ["id"], childColumns = ["sessionId"], onDelete = ForeignKey.CASCADE)],
)
data class RecordingEntity(
    @PrimaryKey val sessionId: String,
    val midiPath: String,
    val audioPath: String?,
)

@Entity(tableName = "coach_messages", indices = [Index("epochMs")])
data class CoachMessageEntity(
    @PrimaryKey val id: String,
    val epochMs: Long,
    val kind: String,
    val text: String,
    val source: String,
    /** JSON array of session ids. */
    val linkedSessionIds: String,
)

@Entity(tableName = "daily_plans")
data class DailyPlanEntity(
    @PrimaryKey val epochDay: Long,
    /** DailyPlan as JSON. */
    val json: String,
    val source: String,
    val updatedEpochMs: Long,
)

@Entity(tableName = "songs", indices = [Index("wishlistStatus"), Index("linkedPieceId")])
data class SongEntity(
    @PrimaryKey val spotifyTrackId: String,
    val title: String,
    val artist: String,
    val wishlistStatus: String,
    val linkedPieceId: String?,
    val albumArtUrl: String?,
    val addedEpochMs: Long,
)

@Entity(tableName = "user_pieces", indices = [Index("parentPieceId")])
data class UserPieceEntity(
    @PrimaryKey val id: String,
    val title: String,
    val composer: String?,
    val amebGrade: Double?,
    val difficulty: Int,
    val arrangementLevel: String,
    val source: String,
    val fileUri: String?,
    val parentPieceId: String?,
    /** JSON array. */
    val tags: String,
    val updatedEpochMs: Long,
)

/** Scores are kept apart from piece metadata so listing pieces never loads the (possibly large) score JSON. */
@Entity(
    tableName = "user_piece_scores",
    foreignKeys = [ForeignKey(entity = UserPieceEntity::class, parentColumns = ["id"], childColumns = ["pieceId"], onDelete = ForeignKey.CASCADE)],
)
data class UserPieceScoreEntity(
    @PrimaryKey val pieceId: String,
    @ColumnInfo(typeAffinity = ColumnInfo.TEXT) val json: String,
)

@Entity(tableName = "achievements")
data class AchievementEntity(
    @PrimaryKey val type: String,
    val earnedEpochMs: Long,
)

/** Single-row cache of streak and XP counters (row id 0), rebuilt from sessions after each save. */
@Entity(tableName = "progress_counters")
data class ProgressCountersEntity(
    @PrimaryKey val id: Int = 0,
    val currentStreak: Int,
    val longestStreak: Int,
    val lastPracticeEpochDay: Long?,
    val totalXp: Long,
    val totalMs: Long,
    val totalSessions: Int,
    val updatedEpochMs: Long,
)

// ----- Query projections -----

data class DayTotalRow(
    val epochDay: Long,
    val totalMs: Long,
    val sessions: Int,
    val avgAccuracy: Double?,
    val xp: Int,
)

data class RecordingRow(
    val sessionId: String,
    val midiPath: String,
    val audioPath: String?,
    val pieceId: String,
    val startEpochMs: Long,
    val overallScore: Double?,
    val accuracy: Double?,
    val durationMs: Long,
)
