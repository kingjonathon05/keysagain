package app.keysagain.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration

/**
 * The app's single Room database.
 *
 * Migration policy (see core/data/README.md):
 * - Schemas are exported to `core/data/schemas` and committed.
 * - Every version bump ships an AutoMigration (declared on @Database) or a manual [Migration] in [MIGRATIONS].
 * - User data is never dropped on upgrade; destructive fallback only applies to downgrades (dev builds).
 */
@Database(
    entities = [
        KeyboardProfileEntity::class,
        SessionEntity::class,
        ScoredNoteEntity::class,
        SkillSnapshotEntity::class,
        ReviewItemEntity::class,
        RecordingEntity::class,
        CoachMessageEntity::class,
        DailyPlanEntity::class,
        SongEntity::class,
        UserPieceEntity::class,
        UserPieceScoreEntity::class,
        AchievementEntity::class,
        ProgressCountersEntity::class,
    ],
    version = KeysAgainDatabase.VERSION,
    exportSchema = true,
)
abstract class KeysAgainDatabase : RoomDatabase() {
    abstract fun sessions(): SessionDao
    abstract fun keyboards(): KeyboardProfileDao
    abstract fun skills(): SkillSnapshotDao
    abstract fun reviews(): ReviewDao
    abstract fun coach(): CoachDao
    abstract fun songs(): SongDao
    abstract fun userPieces(): UserPieceDao
    abstract fun progress(): ProgressDao

    companion object {
        const val VERSION = 1
        const val NAME = "keysagain.db"

        /** Manual migrations, oldest first. Empty at version 1. */
        val MIGRATIONS: Array<Migration> = emptyArray()
    }
}
