package app.keysagain.coach

import app.keysagain.coach.analysis.BarRange
import app.keysagain.coach.analysis.Finding
import app.keysagain.coach.analysis.TimingDirection
import app.keysagain.coach.digest.CoachContext
import app.keysagain.coach.digest.DigestBuilder
import app.keysagain.coach.digest.PieceFinding
import app.keysagain.coach.plan.LocalPlanner
import app.keysagain.coach.plan.PlanRefs
import app.keysagain.model.CoachSource
import app.keysagain.model.Hand
import app.keysagain.model.Lesson
import app.keysagain.model.LessonType
import app.keysagain.model.PlanBlockKind
import app.keysagain.model.ReviewItem
import app.keysagain.model.ReviewKind
import app.keysagain.model.Session
import app.keysagain.model.SessionMode
import app.keysagain.model.SessionSummary
import app.keysagain.model.SkillAxis
import app.keysagain.model.Stage
import app.keysagain.model.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlannerTest {
    private val today = TestPerformances.now.toLocalDate().toEpochDay()
    private val dayMs = 86_400_000L
    private val nowMs = TestPerformances.now.toInstant().toEpochMilli()
    private val planner = LocalPlanner(TestPerformances.zone)

    private fun ctx(
        minutes: Int = 15,
        stage: Stage = Stage.REBUILD,
        skills: Map<SkillAxis, Double> = SkillAxis.entries.associateWith { 60.0 },
        sessions: List<Session> = emptyList(),
        due: List<ReviewItem> = emptyList(),
        tendencies: List<PieceFinding> = emptyList(),
        lesson: Lesson? = null,
        generators: Set<String>? = null,
    ) = CoachContext(
        today = today,
        profile = UserProfile(dailyMinutes = minutes, stage = stage, skills = skills),
        sessions = sessions,
        pieceTitles = mapOf("ode" to "Ode to Joy", "minuet" to "Minuet in G"),
        due = due,
        currentLesson = lesson,
        upcomingLessons = emptyList(),
        tendencies = tendencies,
        skillHistory = emptyList(),
        generators = generators,
        yesterdayPlan = null,
    )

    private fun odeSession(daysAgo: Int, score: Double, weak: List<Int> = emptyList()) = Session(
        id = "s$daysAgo", startEpochMs = nowMs - daysAgo * dayMs, durationMs = 600_000, mode = SessionMode.PRACTICE_FLOW,
        pieceId = "ode", overallScore = score,
        summary = SessionSummary(64, 50, 4, 2, 0, -12.0, 40.0, 0.8, 0.7, 0.8, weakMeasures = weak),
    )

    @Test
    fun `fifteen minutes follows the template exactly`() {
        val plan = planner.plan(ctx(sessions = listOf(odeSession(1, 72.0))))
        assertEquals(CoachSource.LOCAL_RULES, plan.source)
        assertEquals(listOf(PlanBlockKind.WARM_UP, PlanBlockKind.TECHNIQUE, PlanBlockKind.READING, PlanBlockKind.PIECE, PlanBlockKind.REVIEW), plan.blocks.map { it.kind })
        assertEquals(listOf(2, 3, 3, 5, 2), plan.blocks.map { it.minutes })
        assertEquals("ode", plan.blocks[3].ref)
        assertTrue(plan.blocks[3].title.startsWith("Ode to Joy"))
        assertEquals(today, plan.epochDay)
    }

    @Test
    fun `same input gives the same plan`() {
        val c = ctx(sessions = listOf(odeSession(1, 72.0)))
        assertEquals(planner.plan(c), planner.plan(c))
    }

    @Test
    fun `longer days add an ear or theory block and give the piece the most time`() {
        val plan = planner.plan(ctx(minutes = 30, skills = SkillAxis.entries.associateWith { 60.0 } + (SkillAxis.EAR to 30.0), sessions = listOf(odeSession(1, 72.0))))
        assertEquals(30, plan.blocks.sumOf { it.minutes })
        assertTrue(plan.blocks.any { it.kind == PlanBlockKind.EAR })
        assertEquals(PlanBlockKind.PIECE, plan.blocks.maxBy { it.minutes }.kind)
    }

    @Test
    fun `short days shrink proportionally`() {
        val plan = planner.plan(ctx(minutes = 10))
        assertEquals(10, plan.blocks.sumOf { it.minutes })
        assertTrue(plan.blocks.all { it.minutes >= 1 })
        val five = planner.plan(ctx(minutes = 5))
        assertEquals(5, five.blocks.sumOf { it.minutes })
    }

    @Test
    fun `weak bass reading gets a bass clef sight-reading exercise`() {
        val plan = planner.plan(ctx(skills = SkillAxis.entries.associateWith { 60.0 } + (SkillAxis.BASS_READING to 35.0)))
        val reading = plan.blocks.single { it.kind == PlanBlockKind.READING }
        assertTrue(reading.title, reading.title.contains("bass clef"))
        val spec = PlanRefs.exerciseOrNull(reading.ref)
        assertNotNull(spec)
        assertEquals("sightread", spec!!.generator)
        assertEquals("bass", spec.params["clef"])
        assertEquals("2", spec.params["level"])
    }

    @Test
    fun `most overdue review is chosen and the rest are mentioned`() {
        val due = listOf(
            ReviewItem("rev-new", ReviewKind.PIECE, "ode", "Ode to Joy", dueEpochDay = today),
            ReviewItem("rev-old", ReviewKind.PIECE, "minuet", "Minuet in G", dueEpochDay = today - 4),
        ).sortedBy { it.dueEpochDay }
        val plan = planner.plan(ctx(due = due))
        val review = plan.blocks.single { it.kind == PlanBlockKind.REVIEW }
        assertEquals("rev-old", review.ref)
        assertTrue(review.title, review.title.contains("4 days overdue"))
        assertTrue(plan.note!!, plan.note!!.contains("1 more review item is due"))
    }

    @Test
    fun `timing tendency drives the piece loop and hand-alone technique`() {
        val finding = Finding.BeatTiming(Hand.LEFT, 3, TimingDirection.EARLY, 60, BarRange(9, 12), 4, 2.0)
        val plan = planner.plan(ctx(sessions = listOf(odeSession(1, 72.0)), tendencies = listOf(PieceFinding(finding, "ode", "s1", 1))))
        val piece = plan.blocks.single { it.kind == PlanBlockKind.PIECE }
        assertTrue(piece.title, piece.title.contains("loop bars 9–12 at 70%"))
        val tech = plan.blocks.single { it.kind == PlanBlockKind.TECHNIQUE }
        assertTrue(tech.title, tech.title.contains("left hand alone first"))
        assertEquals("left", PlanRefs.exerciseOrNull(tech.ref)!!.params["hands"])
        assertTrue(plan.note!!, plan.note!!.startsWith("Focus today: left hand rushes on beat 3 in bars 9–12"))
    }

    @Test
    fun `weak measures from the session summary become the loop when there is no finding`() {
        val plan = planner.plan(ctx(sessions = listOf(odeSession(1, 80.0, weak = listOf(4, 5, 6)))))
        val piece = plan.blocks.single { it.kind == PlanBlockKind.PIECE }
        assertTrue(piece.title, piece.title.contains("loop bars 5–7 at 85%"))
    }

    @Test
    fun `current theory lesson replaces the reading block`() {
        val lesson = Lesson("lesson-3", Stage.REBUILD, 1, 3, "Circle of fifths", LessonType.THEORY, "", "circle")
        val plan = planner.plan(ctx(lesson = lesson))
        val theory = plan.blocks.single { it.kind == PlanBlockKind.THEORY }
        assertEquals("lesson-3", theory.ref)
        assertTrue(plan.blocks.none { it.kind == PlanBlockKind.READING })
    }

    @Test
    fun `no piece history falls back to free play`() {
        val plan = planner.plan(ctx(stage = Stage.REAWAKEN))
        assertEquals(PlanBlockKind.FREE, plan.blocks[3].kind)
        assertEquals("fivefinger", PlanRefs.exerciseOrNull(plan.blocks[0].ref)!!.generator)
    }

    @Test
    fun `unavailable generators produce blocks without exercise refs`() {
        val plan = planner.plan(ctx(generators = setOf("sightread")))
        assertNull(plan.blocks.single { it.kind == PlanBlockKind.TECHNIQUE }.ref)
        assertNotNull(plan.blocks.single { it.kind == PlanBlockKind.READING }.ref)
    }

    @Test
    fun `key of the day rotates through the stage keys`() {
        val keys = (0L until 3L).map { LocalPlanner.keyOfDay(Stage.REAWAKEN, it).name }.toSet()
        assertEquals(setOf("C major", "G major", "F major"), keys)
        assertEquals(24, (0L until 24L).map { LocalPlanner.keyOfDay(Stage.RECLAIM, it) }.toSet().size)
    }

    @Test
    fun `allocate always sums to the total`() {
        for (total in 1..60) {
            val out = LocalPlanner.allocate(total, listOf(2.0, 3.0, 3.0, 5.0, 2.0))
            assertEquals(total, out.sum())
        }
    }

    @Test
    fun `digest is compact and carries the key facts`() {
        val finding = Finding.BeatTiming(Hand.LEFT, 3, TimingDirection.EARLY, 60, BarRange(9, 12), 4, 2.0)
        val c = ctx(sessions = listOf(odeSession(0, 72.0, weak = listOf(8, 9))), tendencies = listOf(PieceFinding(finding, "ode", "s0", 0)))
        val json = DigestBuilder.encode(DigestBuilder.build(c, TestPerformances.zone))
        assertTrue(json, json.contains("\"LH rushes beat 3, bars 9–12, ~60ms (Ode to Joy)\""))
        assertTrue(json, json.contains("\"weakBars\":[9,10]"))
        assertTrue(json, json.contains("\"stage\":\"rebuild\""))
        assertTrue("digest too long: ${json.length}", json.length < 1500)
    }
}
