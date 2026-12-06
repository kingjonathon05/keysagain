package app.keysagain.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.keysagain.data.db.KeysAgainDatabase
import app.keysagain.data.files.RecordingFiles
import app.keysagain.data.progress.ProgressEngine
import app.keysagain.data.progress.ProgressRepository
import app.keysagain.data.repo.DataProfileRepository
import app.keysagain.data.repo.RoomCoachStore
import app.keysagain.data.repo.RoomReviewRepository
import app.keysagain.data.repo.RoomSessionRepository
import app.keysagain.data.repo.RoomSongRepository
import app.keysagain.data.repo.RoomUserPieceStore
import app.keysagain.model.CoachMessage
import app.keysagain.model.CoachMessageKind
import app.keysagain.model.DailyPlan
import app.keysagain.model.Hand
import app.keysagain.model.KeyboardProfile
import app.keysagain.model.ConnectionType
import app.keysagain.model.Piece
import app.keysagain.model.PlanBlock
import app.keysagain.model.PlanBlockKind
import app.keysagain.model.Recording
import app.keysagain.model.ReviewKind
import app.keysagain.model.ScoreSource
import app.keysagain.model.ScoredNote
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionSummary
import app.keysagain.model.SkillAxis
import app.keysagain.model.Song
import app.keysagain.model.Verdict
import app.keysagain.model.WishlistStatus
import app.keysagain.model.midi.SmfFile
import app.keysagain.model.NoteEvent
import app.keysagain.testing.FakePieceLibrary
import app.keysagain.testing.TestScores
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class DatabaseTest {
    private class FakeTime(var now: Long) : TimeSource {
        override fun nowMs() = now
        override fun zone(): ZoneId = ZoneOffset.UTC
    }

    private lateinit var context: Context
    private lateinit var db: KeysAgainDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var time: FakeTime
    private lateinit var profiles: DataProfileRepository
    private lateinit var reviews: RoomReviewRepository
    private lateinit var sessions: RoomSessionRepository
    private lateinit var progress: ProgressRepository
    private lateinit var engine: ProgressEngine
    private lateinit var files: RecordingFiles

    private val day0 = LocalDate.of(2026, 12, 1).toEpochDay()
    private fun at(day: Long, hour: Int = 18) = day * 86_400_000 + hour * 3_600_000L

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, KeysAgainDatabase::class.java).allowMainThreadQueries().build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        time = FakeTime(at(day0, 20))
        val file = File(context.filesDir, "test_${System.nanoTime()}.preferences_pb")
        val prefs = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        profiles = DataProfileRepository(prefs, db, time)
        reviews = RoomReviewRepository(db, time)
        files = RecordingFiles(context)
        val library = FakePieceLibrary(listOf(Piece("minuet", "Minuet in G", source = ScoreSource.BUILT_IN) to TestScores.cMajorScale))
        lateinit var repo: ProgressRepository
        engine = ProgressEngine(db, profiles, reviews, files, { library }, { emptySet() }, { repo }, time, scope)
        repo = ProgressRepository(db, profiles, time)
        progress = repo
        sessions = RoomSessionRepository(db, engine)
    }

    @After fun tearDown() { db.close(); scope.cancel() }

    private fun summary(acc: Double, notes: Int = 40, tempo: Int = 100) =
        SessionSummary(notes, (notes * acc).toInt(), 0, 0, 0, 5.0, 10.0, acc, acc, 0.9, listOf(3, 4), tempo)

    private fun notes(id: String) = listOf(
        ScoredNote(id, 0, 60, 60, -12.5, 70, 80, 400.0, 480.0, Hand.RIGHT, 1, 0, setOf(Verdict.EARLY, Verdict.TOO_SHORT), 123L),
        ScoredNote(id, 1, 48, null, null, null, 80, null, 480.0, Hand.LEFT, 5, 0, setOf(Verdict.MISSED), null),
        ScoredNote(id, null, null, 61, null, 90, null, 100.0, null, null, null, null, setOf(Verdict.EXTRA), 456L),
    )

    @Test fun sessionRoundTripWithNotesAndRecording() = runTest {
        val s = Session("s1", at(day0), 10 * 60_000, SessionMode.PRACTICE_FLOW, pieceId = "minuet", overallScore = 72.0, summary = summary(0.75))
        val take = files.writeMidi("tmp-take", SmfFile.fromNoteEvents(listOf(NoteEvent.NoteOn(60, 80, 0), NoteEvent.NoteOff(60, 500_000_000))))
        sessions.save(s, notes("s1"), Recording("s1", take.midiPath))

        assertEquals(s, sessions.session("s1"))
        assertEquals(notes("s1"), sessions.notes("s1"))
        val rec = sessions.recording("s1")!!
        assertTrue(File(rec.midiPath).isFile)
        assertEquals("s1.mid", File(rec.midiPath).name)
        assertNotNull(files.readMidi(rec))
        assertEquals(listOf(s), sessions.observeSessions().first())
        assertTrue(sessions.observeSessions(at(day0) + 1).first().isEmpty())
        assertEquals(1, progress.observePieceRecordings().first().single().takes.size)

        // Re-saving replaces notes rather than appending.
        sessions.save(s, notes("s1").take(1))
        assertEquals(1, sessions.notes("s1").size)
    }

    @Test fun streaksXpAndSummary() = runTest {
        for (d in 0..2) {
            time.now = at(day0 + d, 21)
            sessions.save(Session("d$d", at(day0 + d), 15 * 60_000, SessionMode.PRACTICE_FLOW, summary = summary(0.9)), emptyList())
        }
        val sum = progress.summary()
        assertEquals(3, sum.streak.current)
        assertEquals(3, sum.streak.longest)
        assertEquals(15, sum.todayMinutes)
        assertTrue(sum.goalMet)
        assertTrue(sum.level.totalXp > 0)
        // 150 per minute-based + 45 accuracy + 100 goal + streak bonus 5,10,15
        assertEquals(3 * (150 + 45 + 100) + 5 + 10 + 15, sum.level.totalXp)

        val totals = progress.observeDayTotals(day0, day0 + 6).first()
        assertEquals(3, totals.size)
        assertEquals(0.9, totals[0].avgAccuracy!!, 1e-9)

        // Two days later the streak is broken but the longest is kept.
        time.now = at(day0 + 4)
        val later = progress.summary()
        assertEquals(0, later.streak.current); assertEquals(3, later.streak.longest)

        val earned = profiles.achievements.first().map { it.type }.toSet()
        assertTrue("first_session" in earned); assertTrue("streak_3" in earned)
    }

    @Test fun learnedPieceBecomesReviewItemAndReviewSessionsGradeIt() = runTest {
        // Not learned yet: low score.
        sessions.save(Session("a", at(day0), 600_000, SessionMode.PRACTICE_FLOW, pieceId = "minuet", overallScore = 60.0, summary = summary(0.6)), emptyList())
        assertTrue(reviews.observeAll().first().isEmpty())

        // Half tempo doesn't count as learned either.
        sessions.save(Session("b", at(day0, 19), 600_000, SessionMode.PRACTICE_FLOW, pieceId = "minuet", overallScore = 95.0, summary = summary(0.95, tempo = 50)), emptyList())
        assertTrue(reviews.observeAll().first().isEmpty())

        sessions.save(Session("c", at(day0, 20), 600_000, SessionMode.PRACTICE_FLOW, pieceId = "minuet", overallScore = 96.0, summary = summary(0.96)), emptyList())
        val item = reviews.observeAll().first().single()
        assertEquals(ReviewKind.PIECE, item.kind)
        assertEquals("Minuet in G", item.title)
        assertEquals(1, item.repetitions)
        assertEquals(day0 + 1, item.dueEpochDay)
        assertTrue(reviews.observeDue(day0).first().isEmpty())
        assertEquals(listOf(item), reviews.observeDue(day0 + 1).first())

        // Review next day: second repetition -> 6 days.
        time.now = at(day0 + 1, 21)
        sessions.save(Session("r", at(day0 + 1), 300_000, SessionMode.REVIEW, pieceId = "minuet", overallScore = 90.0, summary = summary(0.9)), emptyList())
        val reviewed = reviews.observeAll().first().single()
        assertEquals(2, reviewed.repetitions)
        assertEquals(day0 + 7, reviewed.dueEpochDay)

        // Manual grade (lapse).
        reviews.grade(reviewed.id, 1, day0 + 7)
        val lapsed = reviews.observeAll().first().single()
        assertEquals(0, lapsed.repetitions); assertEquals(day0 + 8, lapsed.dueEpochDay)
        assertEquals(1, reviews.observeAllDetailed().first().single().lastGrade)

        val skills = profiles.profile.first().skills
        assertTrue(SkillAxis.REPERTOIRE in skills)
        assertTrue(profiles.observeSkillHistory().first().isNotEmpty())
    }

    @Test fun rebuildRecomputesDerivedData() = runTest {
        for (d in 0..1) sessions.save(Session("x$d", at(day0 + d), 20 * 60_000, SessionMode.EAR, summary = summary(0.8)), emptyList())
        time.now = at(day0 + 1, 22)
        val before = progress.summary()
        profiles.update { it.copy(skills = emptyMap()) }
        db.skills().clear()
        engine.rebuild()
        val after = progress.summary()
        assertEquals(before.level.totalXp, after.level.totalXp)
        assertEquals(2, after.streak.current)
        assertEquals(80.0, profiles.profile.first().skills.getValue(SkillAxis.EAR), 1e-6)
        assertEquals(2, profiles.observeSkillHistory().first().size)
    }

    @Test fun profileKeyboardsAndAchievements() = runTest {
        profiles.update { it.copy(displayName = "J", dailyMinutes = 20, activeKeyboardProfileId = "k1") }
        assertEquals(20, profiles.profile.first().dailyMinutes)
        val k = KeyboardProfile("k1", "DGX-305", ConnectionType.USB_MIDI, latencyOffsetMs = 7.5, velocityCurve = List(128) { 127 - it })
        profiles.saveKeyboardProfile(k)
        assertEquals(listOf(k), profiles.keyboardProfiles.first())
        profiles.deleteKeyboardProfile("k1")
        assertTrue(profiles.keyboardProfiles.first().isEmpty())
        assertNull(profiles.profile.first().activeKeyboardProfileId)

        profiles.award(app.keysagain.model.Achievement("x", 1))
        profiles.award(app.keysagain.model.Achievement("x", 2))
        assertEquals(listOf(app.keysagain.model.Achievement("x", 1)), profiles.achievements.first())
    }

    @Test fun coachSongsAndUserPieces() = runTest {
        val coach = RoomCoachStore(db, time)
        val msg = CoachMessage("m1", 5, CoachMessageKind.FEEDBACK, "Left hand rushes", linkedSessionIds = listOf("a", "b"))
        coach.add(msg)
        assertEquals(listOf(msg), coach.observeMessages().first())
        val plan = DailyPlan(day0, listOf(PlanBlock(PlanBlockKind.WARM_UP, 2, "Five-finger"), PlanBlock(PlanBlockKind.PIECE, 5, "Minuet", ref = "minuet", done = true)), note = "n")
        coach.savePlan(plan)
        assertEquals(plan, coach.observePlan(day0).first())
        assertNull(coach.observePlan(day0 + 1).first())

        val songs = RoomSongRepository(db, time)
        songs.upsert(listOf(Song("t1", "Song 1", "A"), Song("t2", "Song 2", "B")))
        songs.link("t1", "piece-1")
        songs.setStatus("t2", WishlistStatus.LEARNING)
        songs.upsert(listOf(Song("t1", "Song 1 (Remastered)", "A"))) // re-sync keeps local state
        val list = songs.observeWishlist().first().associateBy { it.spotifyTrackId }
        assertEquals(WishlistStatus.HAVE_NOTES, list.getValue("t1").wishlistStatus)
        assertEquals("piece-1", list.getValue("t1").linkedPieceId)
        assertEquals("Song 1 (Remastered)", list.getValue("t1").title)
        assertEquals(WishlistStatus.LEARNING, list.getValue("t2").wishlistStatus)

        val store = RoomUserPieceStore(db, time)
        val piece = Piece("u1", "My import", source = ScoreSource.MIDI, tags = listOf("pop"))
        store.save(piece, TestScores.odeToJoy)
        assertEquals(listOf(piece), store.observePieces().first())
        assertEquals(TestScores.odeToJoy, store.score("u1"))
        store.delete("u1")
        assertNull(store.piece("u1")); assertNull(store.score("u1"))
    }
}
