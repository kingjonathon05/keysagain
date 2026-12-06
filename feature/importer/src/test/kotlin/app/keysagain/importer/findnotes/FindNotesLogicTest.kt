package app.keysagain.importer.findnotes

import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Difficulty
import app.keysagain.model.LibrarySong
import app.keysagain.model.MatchStatus
import app.keysagain.model.NotesSource
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SongFile
import app.keysagain.model.TrackInfo
import app.keysagain.model.remote.NotesSearchEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FindNotesLogicTest {
    @Test fun `search progress accumulates streamed events`() {
        var p = SearchProgress.start("clocks", listOf(NotesSource.BITMIDI, NotesSource.FREEMIDI, NotesSource.MUTOPIA))
        assertEquals(SourcePhase.WAITING, p.sources[NotesSource.BITMIDI]!!.phase)
        p = p.reduce(NotesSearchEvent.Result(Fixtures.result("a", 70)))
        p = p.reduce(NotesSearchEvent.Result(Fixtures.result("b", 90, NotesSource.FREEMIDI)))
        p = p.reduce(NotesSearchEvent.SourceDone(NotesSource.BITMIDI, 1))
        p = p.reduce(NotesSearchEvent.SourceDone(NotesSource.FREEMIDI, 1, error = "layout changed"))
        p = p.reduce(NotesSearchEvent.Merged(removedId = "a", intoId = "b", source = NotesSource.BITMIDI))
        assertEquals(setOf("b"), p.results.keys)
        assertEquals(listOf(NotesSource.BITMIDI), p.results["b"]!!.alsoOn)
        assertEquals(SourcePhase.FAILED, p.sources[NotesSource.FREEMIDI]!!.phase)
        assertTrue(p.running)
        p = p.reduce(NotesSearchEvent.Done(1, false, "https://musescore.com/sheetmusic?text=clocks"))
        assertFalse(p.running)
        assertEquals(SourcePhase.DONE, p.sources[NotesSource.MUTOPIA]!!.phase)
        assertEquals("https://musescore.com/sheetmusic?text=clocks", p.museScoreUrl)
    }

    @Test fun `results are best match first and filtered`() {
        val piano = listOf(TrackInfo(0, noteCount = 100, isDrums = false, lowestNote = 40, highestNote = 80, isPianoLike = true, role = "piano"))
        val guitar = listOf(TrackInfo(0, noteCount = 100, isDrums = false, lowestNote = 60, highestNote = 80, program = 25, role = "melody"))
        val all = listOf(
            Fixtures.result("low", 40, tracks = piano),
            Fixtures.result("top", 95, NotesSource.MUTOPIA, Difficulty.EASY, tracks = guitar).copy(breakdown = app.keysagain.model.MatchBreakdown(40, 20, 15, 0, 10)),
            Fixtures.result("mid", 70, NotesSource.FREEMIDI, Difficulty.HARD, tracks = piano),
        )
        assertEquals(listOf("top", "mid", "low"), SearchLogic.visible(all, SearchFilters()).map { it.id })
        assertEquals(listOf("mid", "low"), SearchLogic.visible(all, SearchFilters(pianoOnly = true)).map { it.id })
        assertEquals(listOf("top"), SearchLogic.visible(all, SearchFilters(sources = setOf(NotesSource.MUTOPIA))).map { it.id })
        assertEquals(listOf("mid"), SearchLogic.visible(all, SearchFilters(difficulty = Difficulty.HARD)).map { it.id })
        assertEquals(listOf("mid", "low"), SearchLogic.visible(all, SearchFilters(bothHands = true)).map { it.id })
    }

    @Test fun `suggestions mix history and picked spotify songs`() {
        val picked = listOf(Fixtures.picked("1", 1).copy(title = "Clocks", artist = "Coldplay"), Fixtures.picked("2", 2, MatchStatus.HIDDEN).copy(title = "Clocktower"))
        val s = SearchLogic.suggestions("clo", listOf("clocks coldplay", "river flows"), picked)
        assertEquals(listOf("clocks coldplay"), s) // Spotify "Clocks Coldplay" is the same text; hidden songs are skipped
        assertEquals(listOf("clocks coldplay", "river flows"), SearchLogic.suggestions("", listOf("clocks coldplay", "river flows"), emptyList()))
    }

    @Test fun `library rows join files and practice history`() {
        val songs = listOf(
            LibrarySong("s1", "Clocks", "Coldplay", preferredFileId = "f2", difficulty = Difficulty.MEDIUM, favourite = true, addedAtMs = 1),
            LibrarySong("s2", "Arabesque", null, addedAtMs = 2),
            LibrarySong("s3", "Yellow", "Coldplay", addedAtMs = 3),
        )
        val files = listOf(
            SongFile("f1", "s1", NotesSource.BITMIDI, fileHash = "a", pieceId = "p1", addedAtMs = 1),
            SongFile("f2", "s1", NotesSource.FREEMIDI, fileHash = "b", pieceId = "p2", addedAtMs = 2),
            SongFile("f3", "s1", NotesSource.FREEMIDI, fileHash = "b", pieceId = "p3", arrangementLevel = ArrangementLevel.EASY, addedAtMs = 3),
            SongFile("f4", "s2", NotesSource.MUTOPIA, fileHash = "c", difficulty = Difficulty.EASY, addedAtMs = 4),
        )
        val sessions = listOf(
            Session("x1", 100, 1000, SessionMode.PRACTICE_FLOW, pieceId = "p1", overallScore = 60.0),
            Session("x2", 300, 1000, SessionMode.PRACTICE_FLOW, pieceId = "p3", overallScore = 88.0),
            Session("x3", 200, 1000, SessionMode.PRACTICE_FLOW, pieceId = "other", overallScore = 99.0),
        )
        val rows = LibraryLogic.rows(songs, files, sessions)
        val clocks = rows.first { it.song.id == "s1" }
        assertEquals("f2", clocks.preferred!!.id)
        assertEquals(NotesSource.FREEMIDI, clocks.source)
        assertEquals(88.0, clocks.bestScore!!, 0.0)
        assertEquals(300L, clocks.lastPractisedMs)
        assertTrue(clocks.hasEasier)
        assertEquals("p2", clocks.pieceId)
        val arabesque = rows.first { it.song.id == "s2" }
        assertEquals(Difficulty.EASY, arabesque.difficulty)
        assertNull(arabesque.pieceId)
        assertNull(arabesque.bestScore)

        assertEquals(listOf("Arabesque", "Clocks", "Yellow"), LibraryLogic.sections(rows, LibraryView.ALL).single().rows.map { it.song.title })
        assertEquals(listOf("Coldplay", "Unknown artist"), LibraryLogic.sections(rows, LibraryView.ARTIST).map { it.header })
        assertEquals(listOf("Easy", "Medium", "Not rated"), LibraryLogic.sections(rows, LibraryView.DIFFICULTY).map { it.header })
        assertEquals(listOf("Clocks"), LibraryLogic.sections(rows, LibraryView.FAVOURITES).single().rows.map { it.song.title })
        assertEquals(listOf("Clocks"), LibraryLogic.sections(rows, LibraryView.RECENT).single().rows.map { it.song.title })
        assertEquals(listOf("Yellow"), LibraryLogic.sections(rows, LibraryView.ALL, "yell").single().rows.map { it.song.title })
    }

    @Test fun `spotify songs follow the plan's order and statuses`() {
        val best = Fixtures.result("r", 70)
        val list = listOf(
            Fixtures.picked("new", null, added = 50),
            Fixtures.picked("old", null, added = 10),
            Fixtures.picked("played", null).copy(lastPlayedMs = 99),
            Fixtures.picked("top2", 2, MatchStatus.REVIEW, best),
            Fixtures.picked("top1", 1, MatchStatus.FOUND_SAVED),
            Fixtures.picked("hidden", 3, MatchStatus.HIDDEN),
        )
        assertEquals(listOf("top1", "top2", "played", "new", "old"), SpotifyLogic.visible(list, showHidden = false).map { it.spotifyTrackId })
        assertEquals(6, SpotifyLogic.visible(list, showHidden = true).size)
        assertEquals(listOf("top2"), SpotifyLogic.reviewQueue(list).map { it.spotifyTrackId })
        assertEquals(PickedStatus.REVIEW, SpotifyLogic.status(list[3]))
        assertEquals(PickedStatus.SEARCHING, SpotifyLogic.status(list[0], searching = true))
        assertEquals(PickedStatus.SAVED, SpotifyLogic.status(list[4]))
        val alt = Fixtures.picked("x", 1).let { it.copy(match = it.match.copy(bestResult = best, alternatives = listOf(best, Fixtures.result("r2", 60)))) }
        assertEquals(listOf("r", "r2"), SpotifyLogic.candidates(alt).map { it.id })
    }

    @Test fun `preview schedule stops at 30 seconds and releases held notes`() {
        val smf = Fixtures.midi(beats = 80) // 40 s at 120 BPM
        val notes = PreviewPlayer.schedule(smf, 30_000)
        assertTrue(notes.all { it.atMs <= 30_000 })
        assertTrue(notes.none { it.note == 36 && it.velocity == 100 }) // drums dropped
        val ons = notes.count { it.on }
        val offs = notes.count { !it.on }
        assertEquals(ons, offs)
        assertEquals(120, ons) // 60 beats x (piano + bass)
    }

    @Test fun `difficulty scale round trips`() {
        Difficulty.entries.forEach { assertEquals(it, DifficultyScale.fromPiece(DifficultyScale.toPiece(it))) }
    }
}
