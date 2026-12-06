package app.keysagain.data.findnotes

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.keysagain.data.db.KeysAgainDatabase
import app.keysagain.model.LibrarySong
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Schema 1 -> 2 (Find Notes tables) keeps existing rows and validates against the exported 2.json. */
@RunWith(RobolectricTestRunner::class)
class FindNotesMigrationTest {
    private val dbName = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), KeysAgainDatabase::class.java)

    @Test fun migrate1To2KeepsDataAndAddsTables() {
        helper.createDatabase(dbName, 1).apply {
            execSQL("INSERT INTO songs (spotifyTrackId, title, artist, wishlistStatus, linkedPieceId, albumArtUrl, addedEpochMs) VALUES ('t1', 'Clocks', 'Coldplay', 'WANT', NULL, NULL, 5)")
            execSQL("INSERT INTO achievements (type, earnedEpochMs) VALUES ('FIRST_SESSION', 7)")
            close()
        }
        // Validates the migrated schema against schemas/.../2.json (AutoMigration 1 -> 2).
        helper.runMigrationsAndValidate(dbName, 2, true).apply {
            query("SELECT title FROM songs WHERE spotifyTrackId = 't1'").use { c -> c.moveToFirst(); assertEquals("Clocks", c.getString(0)) }
            query("SELECT COUNT(*) FROM library_songs").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
            close()
        }

        // The real database opens the migrated file and the new DAO works.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.databaseBuilder(context, KeysAgainDatabase::class.java, dbName).allowMainThreadQueries().build()
        try {
            runBlocking {
                assertEquals("Clocks", db.songs().observeAll().first().single().title)
                db.findNotes().upsertSong(LibrarySong("s1", "Clocks", "Coldplay", addedAtMs = 1).toEntity())
                assertEquals("s1", db.findNotes().observeSongs().first().single().id)
            }
        } finally { db.close() }
    }
}
