package app.keysagain.remote

import app.keysagain.data.findnotes.NotesFileStore
import app.keysagain.data.findnotes.SongFileConverter
import app.keysagain.model.LibrarySong
import app.keysagain.model.MatchStatus
import app.keysagain.model.NotesSource
import app.keysagain.model.PickedSong
import app.keysagain.model.SongFile
import app.keysagain.model.SpotifyMatch
import app.keysagain.model.TopRange
import app.keysagain.model.remote.FindAllRequest
import app.keysagain.model.remote.FindAllStatus
import app.keysagain.model.remote.FindNotesSyncPull
import app.keysagain.model.remote.MatchAction
import app.keysagain.model.remote.NotesSearchEvent
import app.keysagain.model.remote.NotesSourceToggle
import app.keysagain.model.remote.Stamped
import app.keysagain.model.remote.SyncPullResponse
import app.keysagain.remote.api.BackendException
import app.keysagain.remote.notes.FindAllListener
import app.keysagain.remote.notes.FindAllTransitions
import app.keysagain.remote.notes.FindNotesSync
import app.keysagain.remote.notes.NotesClient
import app.keysagain.remote.notes.NotesQuery
import app.keysagain.remote.settings.RemoteState
import app.keysagain.remote.sync.InMemoryLedgerStore
import app.keysagain.remote.sync.LedgerEntry
import app.keysagain.remote.sync.SyncEngine
import app.keysagain.testing.FakeCoachStore
import app.keysagain.testing.FakeFindNotesRepository
import app.keysagain.testing.FakePieceLibrary
import app.keysagain.testing.FakeProfileRepository
import app.keysagain.testing.FakeReviewRepository
import app.keysagain.testing.FakeSessionRepository
import app.keysagain.testing.FakeSongRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.ZoneOffset

/** Serves library files by hash and records uploads. */
class FakeNotesClient : NotesClient {
    val remoteFiles = HashMap<String, ByteArray>()
    val uploads = mutableListOf<String>()
    val actions = mutableListOf<Pair<String, MatchAction>>()
    var status = FindAllStatus(running = false)
    var searchFlow: (NotesQuery) -> Flow<NotesSearchEvent> = { emptyFlow() }
    var resultBytes: (String) -> ByteArray = { error("no file") }
    override fun search(query: NotesQuery) = searchFlow(query)
    override suspend fun resultFile(resultId: String) = resultBytes(resultId)
    override suspend fun libraryFile(fileHash: String) = remoteFiles[fileHash] ?: throw BackendException(404, "not_found", "No such file")
    override suspend fun uploadLibraryFile(fileHash: String, bytes: ByteArray) { uploads += fileHash; remoteFiles[fileHash] = bytes }
    override suspend fun sources() = emptyList<app.keysagain.model.remote.NotesSourceStatus>()
    override suspend fun setSources(toggles: List<NotesSourceToggle>) = emptyList<app.keysagain.model.remote.NotesSourceStatus>()
    override suspend fun startFindAll(request: FindAllRequest) = status.copy(running = true).also { status = it }
    override suspend fun findAllStatus() = status
    override suspend fun matchAction(spotifyTrackId: String, action: MatchAction): SpotifyMatch {
        actions += spotifyTrackId to action
        return SpotifyMatch(spotifyTrackId, if (action.action == MatchAction.Action.HIDE) MatchStatus.HIDDEN else MatchStatus.FOUND_SAVED)
    }
    override suspend fun playlists() = emptyList<app.keysagain.model.remote.SpotifyPlaylist>()
    override suspend fun follow(playlistIds: List<String>) = emptyList<app.keysagain.model.remote.SpotifyPlaylist>()
    override suspend fun searchSpotify(q: String) = emptyList<app.keysagain.model.remote.SpotifyTrack>()
    override suspend fun pick(trackIds: List<String>) = emptyList<PickedSong>()
    override suspend fun unpick(trackId: String) = Unit
    override suspend fun picked(range: TopRange) = emptyList<PickedSong>()
}

class RecordingConverter : SongFileConverter {
    val converted = mutableListOf<String>()
    override suspend fun convert(song: LibrarySong, file: SongFile, bytes: ByteArray): SongFile {
        converted += file.id
        return file.copy(pieceId = SongFileConverter.pieceIdFor(file))
    }
}

class FindNotesSyncTest {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private val repo = FakeFindNotesRepository()
    private val store = NotesFileStore(Files.createTempDirectory("notes").toFile())
    private val client = FakeNotesClient()
    private val converter = RecordingConverter()
    private val statuses = mutableListOf<FindAllStatus>()
    private val sync = FindNotesSync(repo, store, client, json, converter, object : FindAllListener { override fun onStatus(status: FindAllStatus) { statuses += status } })

    private val midi = byteArrayOf(0x4D, 0x54, 0x68, 0x64, 0, 0, 0, 6, 0, 0, 0, 1, 1, (0xE0).toByte())
    private val hash = NotesFileStore.sha256(midi)

    private fun song(id: String = "s1", title: String = "Clocks") = LibrarySong(id, title, "Coldplay", preferredFileId = "f1", addedAtMs = 1)
    private fun file(id: String = "f1", source: NotesSource = NotesSource.BITMIDI, h: String = hash) =
        SongFile(id, "s1", source, originalUrl = "https://bitmidi.com/x.mid", fileHash = h, addedAtMs = 2)

    @Test fun `push sends changed songs and files once, without device-specific fields`() = runTest {
        repo.upsertSong(song())
        repo.upsertFile(file().copy(localPath = "/data/x.mid", pieceId = "notes-f1"))
        val book = HashMap<String, LedgerEntry>()

        val first = sync.collectPush(book, 100)
        assertEquals(1, first.request.songs.size)
        val pushedFile = first.request.files.single()
        assertNull(pushedFile.value.localPath)
        assertNull(pushedFile.value.pieceId)
        assertEquals(100, pushedFile.updatedAtMs)
        book.putAll(first.ledger)

        assertTrue(sync.collectPush(book, 200).isEmpty)
        // A converted piece or new local path is not an edit.
        repo.upsertFile(file().copy(localPath = "/other/x.mid", pieceId = "p2"))
        assertTrue(sync.collectPush(book, 200).isEmpty)

        repo.upsertSong(song().copy(favourite = true))
        val second = sync.collectPush(book, 300)
        assertTrue(second.request.songs.single().value.favourite)
        assertTrue(second.request.files.isEmpty())
    }

    @Test fun `deletions go up as tombstones once`() = runTest {
        repo.upsertSong(song()); repo.upsertFile(file())
        val book = HashMap<String, LedgerEntry>()
        book.putAll(sync.collectPush(book, 1).ledger)
        repo.deleteSong("s1")
        val p = sync.collectPush(book, 2)
        assertTrue(p.request.songs.single().deleted)
        assertEquals("s1", p.request.songs.single().value.id)
        assertTrue(p.request.files.single().deleted)
        book.putAll(p.ledger)
        assertTrue(sync.collectPush(book, 3).isEmpty)
    }

    @Test fun `pull applies newer records only (last write wins)`() = runTest {
        val book = HashMap<String, LedgerEntry>()
        book["${FindNotesSync.SONG}s1"] = LedgerEntry("x", 500)
        repo.upsertSong(song(title = "Local edit"))
        sync.apply(FindNotesSyncPull(songs = listOf(Stamped(song(title = "Old server copy"), 400))), book)
        assertEquals("Local edit", repo.song("s1")!!.title)
        sync.apply(FindNotesSyncPull(songs = listOf(Stamped(song(title = "Newer"), 600))), book)
        assertEquals("Newer", repo.song("s1")!!.title)
        sync.apply(FindNotesSyncPull(songs = listOf(Stamped(song(), 700, deleted = true))), book)
        assertNull(repo.song("s1"))
        assertEquals(FindNotesSync.DELETED, book["${FindNotesSync.SONG}s1"]!!.hash)
    }

    @Test fun `pulled file is downloaded, verified, stored and converted`() = runTest {
        client.remoteFiles[hash] = midi
        val book = HashMap<String, LedgerEntry>()
        sync.apply(FindNotesSyncPull(songs = listOf(Stamped(song(), 10)), files = listOf(Stamped(file(), 10))), book)
        assertNull(repo.file("f1")!!.localPath)

        val r = sync.transfer(book)
        assertEquals(1, r.downloaded); assertEquals(1, r.converted)
        val f = repo.file("f1")!!
        assertEquals(store.fileFor(hash).absolutePath, f.localPath)
        assertEquals("notes-f1", f.pieceId)
        assertArrayEquals(midi, store.read(hash))
        assertTrue("backend files aren't uploaded back", client.uploads.isEmpty())

        // Nothing to do next time.
        assertEquals(FindNotesSync.TransferResult(0, 0, 0, 0), sync.transfer(book))
    }

    @Test fun `a download that fails its checksum is not stored`() = runTest {
        client.remoteFiles[hash] = midi + byteArrayOf(9)
        val book = HashMap<String, LedgerEntry>()
        sync.apply(FindNotesSyncPull(songs = listOf(Stamped(song(), 10)), files = listOf(Stamped(file(), 10))), book)
        val r = sync.transfer(book)
        assertEquals(1, r.failed)
        assertFalse(store.exists(hash))
        assertNull(repo.file("f1")!!.pieceId)
    }

    @Test fun `edits from another device re-convert, unchanged pulls keep the piece`() = runTest {
        store.write(midi)
        repo.upsertSong(song())
        repo.upsertFile(file().copy(localPath = store.fileFor(hash).absolutePath, pieceId = "notes-f1"))
        val book = HashMap<String, LedgerEntry>()
        sync.apply(FindNotesSyncPull(files = listOf(Stamped(file().copy(displayName = "Renamed"), 10))), book)
        assertEquals("notes-f1", repo.file("f1")!!.pieceId)
        assertEquals(store.fileFor(hash).absolutePath, repo.file("f1")!!.localPath)

        sync.apply(FindNotesSyncPull(files = listOf(Stamped(file().copy(transposeSemitones = 2), 20))), book)
        assertNull(repo.file("f1")!!.pieceId)
        sync.transfer(book)
        assertEquals(listOf("f1"), converter.converted)
    }

    @Test fun `user imports are backed up once`() = runTest {
        val (h, path) = store.write(midi)
        repo.upsertSong(song())
        repo.upsertFile(file(source = NotesSource.USER_IMPORT, h = h).copy(localPath = path, pieceId = "notes-f1"))
        val book = HashMap<String, LedgerEntry>()
        assertEquals(1, sync.transfer(book).uploaded)
        assertEquals(0, sync.transfer(book).uploaded)
        assertEquals(listOf(h), client.uploads)
    }

    @Test fun `picked songs, match edits and find-all status`() = runTest {
        val book = HashMap<String, LedgerEntry>()
        val picked = PickedSong("t1", "Clocks", "Coldplay", topRank = 1, addedAtMs = 1, match = SpotifyMatch("t1", MatchStatus.REVIEW))
        sync.apply(FindNotesSyncPull(picked = listOf(Stamped(picked, 5)), findAll = FindAllStatus(running = false, total = 3, saved = 2)), book)
        assertEquals(MatchStatus.REVIEW, repo.picked.value["t1"]!!.match.status)
        assertEquals(1, statuses.size)
        assertTrue("pulled matches aren't echoed", sync.collectPush(book, 10).isEmpty)

        // Hidden offline: goes up as a match edit.
        repo.upsertPicked(listOf(picked.copy(match = picked.match.copy(status = MatchStatus.HIDDEN))))
        val p = sync.collectPush(book, 11)
        assertEquals(MatchStatus.HIDDEN, p.request.matches.single().value.status)

        sync.apply(FindNotesSyncPull(picked = listOf(Stamped(picked, 12, deleted = true))), book)
        assertTrue(repo.picked.value.isEmpty())
    }

    @Test fun `find-all notifies once on running to done`() {
        var state: Pair<Boolean, Long?> = false to null
        val t = FindAllTransitions({ state }, { r, n -> state = r to n })
        assertFalse(t.shouldNotify(FindAllStatus(running = false, total = 4, finishedAtMs = 1)))   // never saw it running
        assertFalse(t.shouldNotify(FindAllStatus(running = true, total = 4, startedAtMs = 2)))
        assertFalse(t.shouldNotify(FindAllStatus(running = true, total = 4, done = 2, startedAtMs = 2)))
        assertTrue(t.shouldNotify(FindAllStatus(running = false, total = 4, done = 4, saved = 3, startedAtMs = 2, finishedAtMs = 9)))
        assertFalse(t.shouldNotify(FindAllStatus(running = false, total = 4, done = 4, saved = 3, startedAtMs = 2, finishedAtMs = 9)))
        assertEquals("Found notes for 3 songs", app.keysagain.remote.notes.findAllMessage(FindAllStatus(false, total = 4, saved = 3)).first)
    }

    @Test fun `sync engine carries find notes both ways`() = runTest {
        val api = FakeBackendApi()
        val settings = InMemorySettings(RemoteState("https://b", "dev_1", "kad_t"))
        val engine = SyncEngine(
            api, settings, InMemoryLedgerStore(), FakeSessionRepository(), FakeProfileRepository(), FakeReviewRepository(),
            FakeSongRepository(), FakeCoachStore(), FakePieceLibrary(), json, { 1_000L }, { ZoneOffset.UTC }, findNotes = sync,
        )
        repo.upsertSong(song("local", "Mine"))
        client.remoteFiles[hash] = midi
        api.pullResponse = { since ->
            SyncPullResponse(since + 1, serverTimeMs = 0, findNotes = FindNotesSyncPull(songs = listOf(Stamped(song(), 50)), files = listOf(Stamped(file(), 50))))
        }
        engine.sync()
        assertEquals("local", api.pushes.single().findNotes!!.songs.single().value.id)
        assertEquals("notes-f1", repo.file("f1")!!.pieceId)
        engine.sync()
        assertEquals("pulled records are not pushed back", 1, api.pushes.size)
    }
}
