package app.keysagain.importer.findnotes

import app.keysagain.data.findnotes.NotesFileStore
import app.keysagain.data.findnotes.SongFileConverter
import app.keysagain.importer.simplify.ContentSimplifier
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Difficulty
import app.keysagain.model.MatchStatus
import app.keysagain.model.NotesSource
import app.keysagain.model.Piece
import app.keysagain.model.ScoreSource
import app.keysagain.model.remote.MatchAction
import app.keysagain.model.remote.NotesSearchEvent
import app.keysagain.remote.api.BackendException
import app.keysagain.testing.FakeFindNotesRepository
import app.keysagain.testing.FakePieceLibrary
import app.keysagain.testing.TestScores
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** Runs [scope] until [done] (work hops to Dispatchers.Default and back, so virtual time alone isn't enough). */
private fun waitFor(scope: TestScope, done: () -> Boolean) {
    repeat(1000) { scope.advanceUntilIdle(); if (done()) return; Thread.sleep(5) }
    throw AssertionError("timed out")
}

class FindNotesServiceTest {
    private val repo = FakeFindNotesRepository()
    private val store = NotesFileStore(Files.createTempDirectory("notes").toFile())
    private val client = FakeNotesClient()
    private val pieces = FakePieceLibrary()
    private val converter = MidiSongFileConverter(pieces, ContentSimplifier(), repo)
    private var ids = 0
    private val service = FindNotesService(repo, store, client, converter).apply { newId = { "id${++ids}" }; clock = { 1000L + ids } }
    private val bytes = Fixtures.midi().toBytes()

    @Test fun `saving a search result downloads, stores, links and converts`() = runTest {
        client.files["r1"] = bytes
        val file = service.saveResult(Fixtures.result("r1", 91), listOf(1), SongRef("Clocks", "Coldplay", spotifyTrackId = "t1"))

        val song = repo.observeLibrary().first().single()
        assertEquals("Clocks", song.title)
        assertEquals("t1", song.spotifyTrackId)
        assertEquals(file.id, song.preferredFileId)
        assertEquals(NotesFileStore.sha256(bytes), file.fileHash)
        assertTrue(store.exists(file.fileHash))
        assertEquals(SongFileConverter.pieceIdFor(file), file.pieceId)
        val piece = pieces.piece(file.pieceId!!)!!
        assertEquals(ScoreSource.MIDI, piece.source)
        assertEquals(6, piece.difficulty) // MEDIUM -> 6
        assertEquals("Coldplay", piece.composer)
        // Only the piano track (no bass notes below C3).
        assertTrue(pieces.score(piece.id)!!.notes.all { it.pitch >= 60 })

        // Same song again from another source (matched by Spotify id): a second version, not a second song.
        client.files["r2"] = Fixtures.midi(beats = 70).toBytes()
        service.saveResult(Fixtures.result("r2", 80, NotesSource.FREEMIDI), emptyList(), SongRef("Clocks (Remastered)", "Coldplay", spotifyTrackId = "t1"))
        assertEquals(1, repo.observeLibrary().first().size)
        assertEquals(2, repo.allFiles().size)
        // Matched by title + artist when there's no Spotify id.
        assertEquals(song.id, service.songFor(SongRef("clocks", "COLDPLAY")).id)
    }

    @Test fun `edits re-convert only when they change the notes`() = runTest {
        client.files["r1"] = bytes
        val file = service.saveResult(Fixtures.result("r1", 91), listOf(1), SongRef("Clocks", "Coldplay"))
        val before = pieces.score(file.pieceId!!)!!
        val first = before.notes.first().pitch

        service.edit(file.copy(transposeSemitones = 3))
        val after = pieces.score(file.pieceId!!)!!
        assertEquals(first + 3, after.notes.first().pitch)

        service.edit(repo.file(file.id)!!.copy(tempoPercent = 50))
        assertNotEquals(after.tempos.first().bpm, pieces.score(file.pieceId!!)!!.tempos.first().bpm, 0.01)
    }

    @Test fun `arranging makes a new version with a child piece`() = runTest {
        client.files["r1"] = bytes
        val full = service.saveResult(Fixtures.result("r1", 91), listOf(1, 2), SongRef("Clocks", "Coldplay"))
        val easy = service.arrange(full, ArrangementLevel.EASY)
        assertEquals(ArrangementLevel.EASY, easy.arrangementLevel)
        assertNotEquals(full.id, easy.id)
        val piece = pieces.piece(easy.pieceId!!)!!
        assertEquals(full.pieceId, piece.parentPieceId)
        assertEquals(ArrangementLevel.EASY, piece.arrangementLevel)
        assertTrue(piece.title.endsWith("(Easy)"))
        // Asking again returns the same version.
        assertEquals(easy.id, service.arrange(full, ArrangementLevel.EASY).id)
    }

    @Test fun `user imports become versions with the exported MIDI as bytes`() = runTest {
        val piece = Piece("import-1", "My Arrangement", composer = "Me", difficulty = 2, source = ScoreSource.MUSICXML)
        val file = service.saveImportedPiece(piece, TestScores.odeToJoy, SongRef("Ode to Joy", "Beethoven"))
        assertEquals(NotesSource.USER_IMPORT, file.source)
        assertEquals("import-1", file.pieceId)
        assertEquals(Difficulty.EASY, file.difficulty)
        assertTrue(store.exists(file.fileHash))
        assertEquals("Ode to Joy", repo.song(file.librarySongId)!!.title)
    }

    @Test fun `deleting the preferred version falls back`() = runTest {
        client.files["r1"] = bytes
        val a = service.saveResult(Fixtures.result("r1", 91), listOf(1), SongRef("Clocks", "Coldplay"))
        val b = service.arrange(a, ArrangementLevel.MEDIUM)
        service.deleteFile(a)
        assertEquals(b.id, repo.song(a.librarySongId)!!.preferredFileId)
    }

    @Test fun `search holder streams results, records history and handles offline`() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val holder = SearchLogicHolder(scope, repo, client) { 36..96 }
        client.events = { flow {
            emit(NotesSearchEvent.Result(Fixtures.result("a", 60)))
            emit(NotesSearchEvent.SourceDone(NotesSource.BITMIDI, 1))
            emit(NotesSearchEvent.Done(1, false, "https://musescore.com/x"))
        } }
        holder.search("  clocks ")
        scope.advanceUntilIdle()
        assertEquals(listOf("clocks"), repo.history.value)
        assertEquals(setOf("a"), holder.progress.value.results.keys)
        assertTrue(holder.progress.value.done)
        assertEquals(36, client.queries.single().lowestNote)

        client.failAll = BackendException(0, "network", "offline")
        holder.search("yellow")
        scope.advanceUntilIdle()
        assertNotNull(holder.progress.value.error)
        assertTrue(holder.progress.value.museScoreUrl!!.contains("yellow"))
        assertTrue(holder.progress.value.results.isEmpty())
    }

    @Test fun `preview loads tracks, pre-selects the piano part and saves with the choice`() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        client.files["r1"] = bytes
        val preview = PreviewController(scope, client, service, player = null)
        preview.open(Fixtures.result("r1", 77), SongRef("Clocks", "Coldplay"))
        waitFor(scope) { (preview.state.value as? PreviewState.Ready)?.score != null }
        val ready = preview.state.value as PreviewState.Ready
        assertTrue(ready.needsTrackPick)
        assertEquals(listOf(1), ready.chosen)
        assertNotNull(ready.score)
        assertTrue(ready.score!!.notes.isNotEmpty())

        preview.toggleTrack(2)
        waitFor(scope) { (preview.state.value as PreviewState.Ready).chosen == listOf(1, 2) }
        preview.save()
        waitFor(scope) { (preview.state.value as PreviewState.Ready).saved != null }
        val saved = (preview.state.value as PreviewState.Ready).saved!!
        assertEquals(listOf(1, 2), saved.pianoTracks)

        client.files.remove("r9")
        preview.open(Fixtures.result("r9", 50), SongRef("x", null))
        waitFor(scope) { preview.state.value is PreviewState.Failed }
        assertTrue(preview.state.value is PreviewState.Failed)
        preview.close()
        assertEquals(PreviewState.Idle, preview.state.value)
        assertNull(repo.observeLibrary().first().firstOrNull { it.title == "x" })
    }

    @Test fun `picked songs refresh keeps local store in sync`() = runTest {
        // Logic used by the Spotify tab: hidden/confirm actions go through the client.
        repo.upsertPicked(listOf(Fixtures.picked("t1", 1, MatchStatus.REVIEW, Fixtures.result("r", 70))))
        val m = client.matchAction("t1", MatchAction(MatchAction.Action.HIDE))
        repo.upsertPicked(listOf(repo.picked.value["t1"]!!.copy(match = m)))
        assertEquals(MatchStatus.HIDDEN, repo.picked.value["t1"]!!.match.status)
        assertTrue(SpotifyLogic.visible(repo.observePicked().first(), showHidden = false).isEmpty())
    }
}
