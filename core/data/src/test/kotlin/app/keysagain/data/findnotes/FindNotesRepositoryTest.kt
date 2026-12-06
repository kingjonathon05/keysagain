package app.keysagain.data.findnotes

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.keysagain.data.TimeSource
import app.keysagain.data.db.KeysAgainDatabase
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Difficulty
import app.keysagain.model.LibrarySong
import app.keysagain.model.MatchStatus
import app.keysagain.model.NotesSource
import app.keysagain.model.PickedSong
import app.keysagain.model.SongFile
import app.keysagain.model.SpotifyMatch
import app.keysagain.model.TopRange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class FindNotesRepositoryTest {
    private class FakeTime(var now: Long) : TimeSource {
        override fun nowMs() = now
        override fun zone(): ZoneId = ZoneOffset.UTC
    }

    private lateinit var context: Context
    private lateinit var db: KeysAgainDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var repo: RoomFindNotesRepository
    private val time = FakeTime(1_000)

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, KeysAgainDatabase::class.java).allowMainThreadQueries().build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val prefs = PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(context.filesDir, "fn_${System.nanoTime()}.preferences_pb") })
        repo = RoomFindNotesRepository(db, prefs, time)
    }

    @After fun tearDown() { db.close(); scope.cancel() }

    private fun file(id: String, song: String, added: Long) = SongFile(
        id = id, librarySongId = song, source = NotesSource.BITMIDI, originalUrl = "https://x/$id.mid", fileHash = "h$id",
        pianoTracks = listOf(1, 3), pieceId = "notes-$id", arrangementLevel = ArrangementLevel.MEDIUM, transposeSemitones = -2,
        tempoPercent = 80, trimStartMs = 1000, trimEndMs = 9000, displayName = "v $id", matchScore = 91, difficulty = Difficulty.HARD,
        durationSec = 200, addedAtMs = added,
    )

    @Test fun songsAndFilesRoundTrip() = runTest {
        val song = LibrarySong("s1", "Clocks", "Coldplay", preferredFileId = "f1", difficulty = Difficulty.MEDIUM, favourite = true, spotifyTrackId = "t1", addedAtMs = 5, updatedAtMs = 6)
        repo.upsertSong(song)
        repo.upsertFile(file("f1", "s1", 10))
        repo.upsertFile(file("f2", "s1", 20))
        assertEquals(song, repo.song("s1"))
        assertEquals(listOf(song), repo.observeLibrary().first())
        assertEquals(file("f1", "s1", 10), repo.file("f1"))
        assertEquals(listOf("f1", "f2"), repo.observeFiles("s1").first().map { it.id })
        assertEquals(2, repo.allFiles().size)

        // Deleting the preferred file falls back to the remaining version.
        time.now = 99
        repo.deleteFile("f1")
        val after = repo.song("s1")!!
        assertEquals("f2", after.preferredFileId)
        assertEquals(99, after.updatedAtMs)

        repo.deleteSong("s1")
        assertNull(repo.song("s1"))
        assertTrue(repo.allFiles().isEmpty())
    }

    @Test fun pickedSongsKeepEmbeddedMatchAndOrder() = runTest {
        val match = SpotifyMatch("a", MatchStatus.REVIEW, librarySongId = "s9", lastSearchedMs = 42)
        repo.upsertPicked(listOf(
            PickedSong("a", "A", "X", topRank = 3, addedAtMs = 1, fromPlaylists = listOf("p1"), match = match),
            PickedSong("b", "B", "X", topRank = 1, addedAtMs = 1),
            PickedSong("c", "C", "X", topRank = null, lastPlayedMs = 50, addedAtMs = 1),
            PickedSong("d", "D", "X", topRank = null, addedAtMs = 9),
        ))
        val list = repo.observePicked().first()
        assertEquals(listOf("b", "a", "c", "d"), list.map { it.spotifyTrackId })
        assertEquals(match, list[1].match)
        assertEquals(listOf("p1"), list[1].fromPlaylists)
        repo.removePicked(setOf("a", "c"))
        assertEquals(listOf("b", "d"), repo.observePicked().first().map { it.spotifyTrackId })
    }

    @Test fun searchHistoryIsMostRecentFirstAndDeduplicated() = runTest {
        time.now = 1; repo.addSearchHistory("clair de lune")
        time.now = 2; repo.addSearchHistory("  river   flows ")
        time.now = 3; repo.addSearchHistory("clair de lune")
        repo.addSearchHistory("   ")
        assertEquals(listOf("clair de lune", "river flows"), repo.observeSearchHistory().first())
    }

    @Test fun settingsPersistWithDefaults() = runTest {
        assertEquals(85, repo.settings.first().autoSaveThreshold)
        repo.updateSettings { it.copy(enabledSources = setOf(NotesSource.MUTOPIA), autoSaveThreshold = 140, topRange = TopRange.SHORT) }
        val s = repo.settings.first()
        assertEquals(setOf(NotesSource.MUTOPIA), s.enabledSources)
        assertEquals(100, s.autoSaveThreshold)
        assertEquals(TopRange.SHORT, s.topRange)
    }

    @Test fun fileStoreIsContentAddressedAndVerifies() = runTest {
        val store = NotesFileStore(File(context.filesDir, "notes-test"))
        val bytes = "MThd-fake".toByteArray()
        val (hash, path) = store.write(bytes)
        assertEquals(NotesFileStore.sha256(bytes), hash)
        assertTrue(path.endsWith("$hash.mid"))
        assertArrayEquals(bytes, store.read(hash))
        val failed = runCatching { store.write(bytes, expectedHash = "deadbeef") }.exceptionOrNull()
        assertTrue(failed is HashMismatchException)
    }
}
