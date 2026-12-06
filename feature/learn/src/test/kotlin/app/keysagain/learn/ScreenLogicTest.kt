package app.keysagain.learn

import app.keysagain.learn.gym.EvennessAnalysis
import app.keysagain.learn.gym.GymSettings
import app.keysagain.learn.gym.GymSpecs
import app.keysagain.learn.home.PlanProgress
import app.keysagain.learn.home.Streaks
import app.keysagain.learn.library.LibraryFilter
import app.keysagain.learn.library.LibraryLogic
import app.keysagain.learn.path.LessonLauncher
import app.keysagain.learn.path.LessonStatus
import app.keysagain.learn.path.LocalCurriculum
import app.keysagain.learn.path.PathLogic
import app.keysagain.learn.practice.SummaryMath
import app.keysagain.learn.sight.SightLevels
import app.keysagain.learn.studio.AutoSpeed
import app.keysagain.learn.theory.ChordReader
import app.keysagain.learn.common.LearnRoutes
import app.keysagain.learn.music.Key
import app.keysagain.model.DailyPlan
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Hand
import app.keysagain.model.HandsSetting
import app.keysagain.model.Mode
import app.keysagain.model.Piece
import app.keysagain.model.PlanBlock
import app.keysagain.model.PlanBlockKind
import app.keysagain.model.ScoreSource
import app.keysagain.model.ScoredNote
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.Stage
import app.keysagain.model.UserProfile
import app.keysagain.model.Verdict
import app.keysagain.ui.Routes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenLogicTest {
    @Test fun streaks() {
        assertEquals(3, Streaks.current(setOf(10, 9, 8, 5), 10))
        assertEquals(3, Streaks.current(setOf(9, 8, 7), 10)) // not yet practised today
        assertEquals(0, Streaks.current(setOf(7), 10))
    }

    @Test fun planProgressMatchesSessionsToBlocks() {
        val plan = DailyPlan(1, listOf(
            PlanBlock(PlanBlockKind.WARM_UP, 2, "Warm up"), PlanBlock(PlanBlockKind.TECHNIQUE, 3, "Scale"),
            PlanBlock(PlanBlockKind.PIECE, 5, "Piece", ref = "p1"), PlanBlock(PlanBlockKind.EAR, 2, "Ear"),
        ))
        val sessions = listOf(
            Session("a", 1, 1, SessionMode.TECHNIQUE), Session("b", 2, 1, SessionMode.PRACTICE_FLOW, pieceId = "p1"),
        )
        assertEquals(listOf(true, false, true, false), PlanProgress.items(plan, sessions).map { it.done })
    }

    @Test fun pathGatesAndPromotion() {
        val lessons = LocalCurriculum.lessons()
        val fresh = PathLogic.build(lessons, emptyList(), UserProfile())
        assertTrue(fresh.first().unlocked)
        assertTrue(fresh.drop(1).none { it.unlocked })
        assertEquals(LessonStatus.NEXT, fresh.first().lessons.first().status)
        assertEquals(LessonStatus.LOCKED, fresh.first().lessons.last { it.lesson.isGate }.status)
        // Pass every Reawaken lesson and the gate: Rebuild unlocks and the stage moves on.
        val reawaken = LocalCurriculum.lessonsFor(Stage.REAWAKEN)
        val sessions = reawaken.mapIndexed { i, l -> Session("s$i", i.toLong(), 1, SessionMode.LESSON, lessonId = l.id, overallScore = 90.0) }
        val after = PathLogic.build(lessons, sessions, UserProfile())
        assertTrue(after[0].gatePassed)
        assertTrue(after[1].unlocked)
        assertEquals(Stage.REBUILD, PathLogic.stageAfterGates(after, Stage.REAWAKEN))
        // Placement straight into Reclaim unlocks the earlier stages too.
        val placed = PathLogic.build(lessons, emptyList(), UserProfile(stage = Stage.RECLAIM))
        assertTrue(placed.take(3).all { it.unlocked })
        assertTrue(!placed[3].unlocked)
    }

    @Test fun lessonLauncherRoutes() {
        for (l in LocalCurriculum.lessons()) {
            val r = LessonLauncher.route(l, pieceExists = false)
            assertTrue("${l.id} -> $r", r.isNotBlank())
        }
        val technique = LocalCurriculum.lessons().first { it.contentRef.startsWith("exercise:") }
        val route = LessonLauncher.route(technique, false)
        assertTrue(route.startsWith(Routes.STUDIO + "?"))
        assertTrue(route.contains("lessonId=${technique.id}"))
        val theory = LocalCurriculum.lessons().first { it.contentRef == "theory:chords" }
        assertEquals("theory?topic=chords&lessonId=${theory.id}", LessonLauncher.route(theory, false))
    }

    @Test fun exerciseArgumentRoundTripsThroughBothEncoders() {
        val spec = ExerciseSpec("id 1", "scale", mapOf("key" to "0M", "progression" to "I-IV V"), 9)
        val json = LearnRoutes.json.encodeToString(ExerciseSpec.serializer(), spec)
        assertEquals(spec, LearnRoutes.decodeExercise(json))
        assertEquals(spec, LearnRoutes.decodeExercise(java.net.URLEncoder.encode(json, "UTF-8")))
        assertEquals(spec, LearnRoutes.decodeExercise(java.net.URLDecoder.decode(LearnRoutes.encode(json), "UTF-8")))
    }

    @Test fun libraryFilters() {
        val pieces = listOf(
            Piece("a", "Minuet in G", "Bach", amebGrade = 2.0, difficulty = 3, source = ScoreSource.BUILT_IN),
            Piece("b", "My Song", source = ScoreSource.MIDI, difficulty = 6),
            Piece("c", "Für Elise", "Beethoven", amebGrade = 5.0, difficulty = 6, source = ScoreSource.BUILT_IN, tags = listOf("classical")),
        )
        val sessions = listOf(Session("s", 0, 1, SessionMode.PRACTICE_FLOW, pieceId = "c", overallScore = 77.0))
        assertEquals(listOf("a", "b", "c"), LibraryLogic.rows(pieces, sessions, "", LibraryFilter.ALL).map { it.piece.id })
        assertEquals(listOf("b"), LibraryLogic.rows(pieces, sessions, "", LibraryFilter.MINE).map { it.piece.id })
        assertEquals(listOf("c"), LibraryLogic.rows(pieces, sessions, "beeth", LibraryFilter.ALL).map { it.piece.id })
        assertEquals(listOf("c"), LibraryLogic.rows(pieces, sessions, "", LibraryFilter.PRACTISED).map { it.piece.id })
        assertEquals(77.0, LibraryLogic.rows(pieces, sessions, "classical", LibraryFilter.ALL).single().bestScore!!, 1e-9)
    }

    @Test fun autoSpeedAndSightLevels() {
        assertEquals(85, AutoSpeed.next(80, 5, 100))
        assertEquals(100, AutoSpeed.next(98, 5, 100))
        assertEquals(null, AutoSpeed.next(100, 5, 100))
        assertEquals(5, SightLevels.next(4, 90.0))
        assertEquals(3, SightLevels.next(4, 30.0))
        assertEquals(1, SightLevels.next(1, 10.0))
    }

    @Test fun evennessIgnoresConstantOffsetAndFindsTheWeakFinger() {
        fun note(i: Int, finger: Int, err: Double, vel: Int) = ScoredNote("s", i, 60 + i, 60 + i, err, vel, null, 200.0, 200.0, Hand.RIGHT, finger, 0, emptySet(), i * 1_000L)
        val even = (0 until 10).map { note(it, it % 5 + 1, 40.0, 80) }
        val e1 = EvennessAnalysis.analyze(even)
        assertEquals(0.0, e1.timingSdMs, 1e-9)
        assertEquals(100.0, e1.score, 1e-9)
        val uneven = (0 until 15).map { note(it, it % 5 + 1, if (it % 5 == 3) 60.0 else 0.0, if (it % 5 == 3) 50 else 80) }
        val e2 = EvennessAnalysis.analyze(uneven)
        assertEquals(4, e2.weakestFinger!!.finger)
        assertTrue(e2.score < 80)
        assertEquals(5, e2.fingers.size)
    }

    @Test fun gymSpecsAndChordReader() {
        val spec = GymSpecs.spec(GymSettings(key = Key(7, Mode.MAJOR), hands = HandsSetting.BOTH, motion = "contrary", octaves = 2))
        assertEquals("7M", spec.params["key"])
        assertEquals("contrary", spec.params["motion"])
        val reading = ChordReader.read(setOf(43, 59, 62, 65), Key(0, Mode.MAJOR), emptyList())
        assertEquals("G7", reading.symbol)
        assertEquals("V7", reading.roman)
    }

    @Test fun heatmapAndSummaryFromNotes() {
        fun n(id: Int?, m: Int, verdicts: Set<Verdict>, played: Int? = 60) = ScoredNote("s", id, if (id == null) null else 60, played, 0.0, 80, null, null, null, Hand.RIGHT, null, m, verdicts, 0)
        val notes = listOf(n(1, 0, emptySet()), n(2, 0, emptySet()), n(3, 1, setOf(Verdict.MISSED), null), n(4, 1, emptySet()), n(null, 1, setOf(Verdict.EXTRA)))
        val heat = SummaryMath.heatmap(notes)
        assertEquals(0f, heat[0])
        assertEquals(1f, heat[1]) // one missed + one extra over two notes
        val s = SummaryMath.fromNotes(notes)
        assertEquals(4, s.notesExpected)
        assertEquals(3, s.notesCorrect)
        assertEquals(listOf(1), s.weakMeasures)
    }
}
