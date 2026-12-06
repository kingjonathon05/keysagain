package app.keysagain.content

import app.keysagain.content.arrange.ArrangementSimplifier
import app.keysagain.content.curriculum.ContentCurriculum
import app.keysagain.content.curriculum.ContentRef
import app.keysagain.content.exercise.ContentExerciseGenerator
import app.keysagain.content.library.BuiltInPieces
import app.keysagain.content.plan.DailySessionPlanner
import app.keysagain.content.plan.PlannerInput
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Hand
import app.keysagain.model.PlanBlockKind
import app.keysagain.model.ReviewItem
import app.keysagain.model.ReviewKind
import app.keysagain.model.Stage
import app.keysagain.model.UserProfile
import app.keysagain.testing.TestScores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimplifierAndPlannerTest {
    @Test fun `easy arrangement is melody over roots`() {
        for (p in BuiltInPieces.all) {
            val easy = ArrangementSimplifier.simplify(p.score, ArrangementLevel.EASY)
            ScoreAssertions.assertWellFormed(easy)
            for (hand in Hand.entries) {
                val byOnset = easy.notes.filter { it.hand == hand }.groupBy { it.startTick }
                assertTrue("${p.id} $hand one note at a time", byOnset.values.all { it.size == 1 })
            }
            val rh = easy.notes.filter { it.hand == Hand.RIGHT }
            assertTrue("${p.id} melody does not overlap", rh.zipWithNext().all { (a, b) -> a.endTick <= b.startTick })
            assertTrue(rh.all { it.pitch in 55..84 })
            assertTrue(easy.notes.filter { it.hand == Hand.LEFT }.all { it.pitch in 41..59 })
            assertTrue(easy.notes.size <= p.score.notes.size)
        }
        val prelude = BuiltInPieces.get("prelude-in-c")!!.score
        val easy = ArrangementSimplifier.simplify(prelude, ArrangementLevel.EASY)
        assertEquals("prelude-in-c@easy", easy.id)
        // Bass roots C, C, B, C on the first four bars.
        assertEquals(listOf(48, 48, 59, 48), easy.notes.filter { it.hand == Hand.LEFT && it.startTick % (480 * 4) == 0L }.take(4).map { it.pitch })
    }

    @Test fun `medium arrangement thins chords to two notes per hand`() {
        for (id in listOf("ii-v-i-study", "pedal-chorale", "gymnopedie-1", "twelve-bar-blues-in-c")) {
            val full = BuiltInPieces.get(id)!!.score
            val med = ArrangementSimplifier.simplify(full, ArrangementLevel.MEDIUM)
            ScoreAssertions.assertWellFormed(med)
            for (hand in Hand.entries) assertTrue("$id $hand ≤2", med.notes.filter { it.hand == hand }.groupBy { it.startTick to it.voice }.values.all { it.size <= 2 })
            // The melody (top RH note at each onset) survives.
            val topFull = full.notes.filter { it.hand == Hand.RIGHT && !it.tiedFromPrevious }.groupBy { it.startTick }.mapValues { (_, g) -> g.maxOf { it.pitch } }
            val topMed = med.notes.filter { it.hand == Hand.RIGHT }.groupBy { it.startTick }.mapValues { (_, g) -> g.maxOf { it.pitch } }
            assertEquals(topFull, topMed)
        }
        val full = ArrangementSimplifier.simplify(BuiltInPieces.get("prelude-in-c")!!.score, ArrangementLevel.FULL)
        assertEquals(BuiltInPieces.get("prelude-in-c")!!.score.notes.count { !it.tiedFromPrevious }, full.notes.size)
    }

    @Test fun `single-staff imports get split and lead sheets get roots`() {
        val oneHand = TestScores.fromPitches("import", listOf(72, 74, 76, 77)).let { s ->
            s.copy(notes = (s.notes + s.notes.map { it.copy(id = it.id + 100, pitch = it.pitch - 36) }).sortedWith(compareBy({ it.startTick }, { it.pitch })).mapIndexed { i, n -> n.copy(id = i) })
        }
        val split = ArrangementSimplifier.splitHandsIfNeeded(oneHand)
        assertEquals(4, split.notes.count { it.hand == Hand.LEFT })
        val ballad = BuiltInPieces.get("pop-ballad-in-g")!!.score
        val leadSheet = ballad.copy(notes = ballad.notes.filter { it.hand == Hand.RIGHT })
        val easy = ArrangementSimplifier.simplify(leadSheet, ArrangementLevel.EASY)
        val roots = easy.notes.filter { it.hand == Hand.LEFT }
        assertTrue(roots.isNotEmpty())
        assertEquals(7, roots.first().pitch % 12) // G
    }

    @Test fun `arranged piece links to its parent`() {
        val b = BuiltInPieces.get("canon-in-d")!!
        val (piece, score) = ArrangementSimplifier.arrange(b.piece, b.score, ArrangementLevel.EASY)
        assertEquals("canon-in-d@easy", piece.id)
        assertEquals(piece.id, score.id)
        assertEquals("canon-in-d", piece.parentPieceId)
        assertEquals(ArrangementLevel.EASY, piece.arrangementLevel)
        assertTrue(piece.difficulty <= ArrangementSimplifier.estimateDifficulty(b.score))
    }

    private val curriculum = ContentCurriculum()
    private val planner = DailySessionPlanner(curriculum)
    private val gen = ContentExerciseGenerator()

    @Test fun `default plan is the 15-minute template`() {
        val plan = planner.plan(PlannerInput(20_000, UserProfile()))
        assertEquals(listOf(PlanBlockKind.WARM_UP, PlanBlockKind.TECHNIQUE, PlanBlockKind.READING, PlanBlockKind.PIECE, PlanBlockKind.REVIEW), plan.blocks.map { it.kind })
        assertEquals(listOf(2, 3, 3, 5, 2), plan.blocks.map { it.minutes })
    }

    @Test fun `plans scale with daily minutes`() {
        for (m in 5..120) {
            val plan = planner.plan(PlannerInput(20_001, UserProfile(dailyMinutes = m)))
            assertEquals("minutes $m", m, plan.blocks.sumOf { it.minutes })
            assertTrue(plan.blocks.all { it.minutes >= 1 })
            if (m >= 25) assertTrue(plan.blocks.any { it.kind == PlanBlockKind.EAR || it.kind == PlanBlockKind.THEORY })
            if (m >= 40) assertTrue(plan.blocks.any { it.kind == PlanBlockKind.EAR } && plan.blocks.any { it.kind == PlanBlockKind.THEORY })
        }
        val thirty = planner.plan(PlannerInput(1, UserProfile(dailyMinutes = 30))).blocks
        assertTrue("piece stays the longest block", thirty.maxBy { it.minutes }.kind == PlanBlockKind.PIECE)
    }

    @Test fun `every block ref resolves, for every stage and many days`() {
        for (stage in Stage.entries) for (day in 19_000L..19_060L) {
            val plan = planner.plan(PlannerInput(day, UserProfile(stage = stage, dailyMinutes = 45)))
            for (b in plan.blocks) {
                assertNotNull(b.ref)
                val ref = b.ref!!
                when {
                    ref.startsWith("exercise:") || ref.startsWith("theory:") -> {
                        val parsed = ContentRef.parse(ref)
                        if (parsed is ContentRef.ExerciseRef) gen.generate(parsed.spec)
                    }
                    else -> assertNotNull("$stage $day ${b.kind} $ref", BuiltInPieces.get(ref))
                }
            }
        }
        val due = ReviewItem("r1", ReviewKind.PIECE, "minuet-in-g", "Minuet in G", dueEpochDay = 5)
        val plan = planner.plan(PlannerInput(10, UserProfile(stage = Stage.RECLAIM), currentPieceId = "fur-elise", dueReviews = listOf(due)))
        assertEquals("r1", plan.blocks.first { it.kind == PlanBlockKind.REVIEW }.ref)
        assertEquals("fur-elise", plan.blocks.first { it.kind == PlanBlockKind.PIECE }.ref)
    }
}
