package app.keysagain.data.db

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import app.keysagain.data.findnotes.FindNotesDao
import app.keysagain.data.findnotes.LibrarySongEntity
import app.keysagain.data.findnotes.PickedSongEntity
import app.keysagain.data.findnotes.SearchHistoryEntity
import app.keysagain.data.findnotes.SongFileEntity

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
        // Version 2: Find Notes library, files, Spotify picks and search history.
        LibrarySongEntity::class,
        SongFileEntity::class,
        PickedSongEntity::class,
        SearchHistoryEntity::class,
    ],
    version = KeysAgainDatabase.VERSION,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2), // adds the four Find Notes tables; nothing existing changes
    ],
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
    abstract fun findNotes(): FindNotesDao

    companion object {
        const val VERSION = 2
        const val NAME = "keysagain.db"

        /** Manual migrations, oldest first. None so far: 1 -> 2 is an AutoMigration. */
        val MIGRATIONS: Array<Migration> = emptyArray()
    }
}
