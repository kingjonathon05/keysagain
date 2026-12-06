package app.keysagain.content

import app.keysagain.content.curriculum.ContentCurriculum
import app.keysagain.content.curriculum.ContentRef
import app.keysagain.content.curriculum.GateSpecs
import app.keysagain.content.curriculum.PostureGuides
import app.keysagain.content.curriculum.RelearnPath
import app.keysagain.content.curriculum.StyleTrack
import app.keysagain.content.exercise.ContentExerciseGenerator
import app.keysagain.content.exercise.TheoryBank
import app.keysagain.content.library.BuiltInPieces
import app.keysagain.content.library.ContentPieceLibrary
import app.keysagain.model.Hand
import app.keysagain.model.LessonType
import app.keysagain.model.Piece
import app.keysagain.model.ScoreSource
import app.keysagain.model.Stage
import app.keysagain.testing.FakeUserPieceStore
import app.keysagain.testing.TestScores
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryAndCurriculumTest {
    private val curriculum = ContentCurriculum()
    private val gen = ContentExerciseGenerator()

    @Test fun `built-in library builds, bar-checks and engraves`() {
        val all = BuiltInPieces.all
        assertTrue("at least 20 pieces", all.size >= 20)
        assertEquals(all.size, all.map { it.id }.toSet().size)
        for (p in all) {
            val s = p.score
            ScoreAssertions.assertWellFormed(s)
            assertEquals(ScoreSource.BUILT_IN, s.source)
            assertEquals(p.id, s.id)
            assertNotNull(p.piece.amebGrade)
            assertTrue(p.piece.difficulty in 1..10)
            assertTrue("${p.id} has both hands", s.notes.any { it.hand == Hand.LEFT } && s.notes.any { it.hand == Hand.RIGHT })
            assertTrue("${p.id} spellings agree", s.notes.all { app.keysagain.model.Pitch.parse(it.spelling!!) == it.pitch })
        }
        for (stage in Stage.entries) assertTrue("$stage has pieces", BuiltInPieces.forStage(stage).isNotEmpty())
        val ode = BuiltInPieces.get("ode-to-joy")!!.score.notes.filter { it.hand == Hand.RIGHT }.take(8).map { it.pitch }
        assertEquals(listOf(64, 64, 65, 67, 67, 65, 64, 62), ode)
        val elise = BuiltInPieces.get("fur-elise")!!.score
        assertEquals(240L, elise.measures.first().lengthTicks)
        assertEquals(listOf(76, 75, 76, 75, 76, 71, 74, 72, 69), elise.notes.filter { it.hand == Hand.RIGHT }.take(9).map { it.pitch })
        val prelude = BuiltInPieces.get("prelude-in-c")!!.score
        assertEquals(19, prelude.measures.size)
        assertEquals(19, prelude.chordSymbols.size)
    }

    @Test fun `library merges built-ins with user pieces`() = runTest {
        val store = FakeUserPieceStore()
        val lib = ContentPieceLibrary(store)
        assertEquals(BuiltInPieces.all.size, lib.observePieces().first().size)
        val userPiece = Piece("my-song", "My Song", source = ScoreSource.MIDI)
        lib.add(userPiece, TestScores.cMajorScale)
        val pieces = lib.observePieces().first()
        assertEquals(BuiltInPieces.all.size + 1, pieces.size)
        assertEquals("my-song", lib.score("my-song")!!.id)
        assertNotNull(lib.score("minuet-in-g"))
        val clash = lib.add(Piece("ode-to-joy", "Ode remix", source = ScoreSource.MIDI), TestScores.odeToJoy)
        assertEquals("user-ode-to-joy", clash.id)
        assertEquals("Ode to Joy", lib.piece("ode-to-joy")!!.title)
        assertTrue(lib.remove("my-song"))
        assertTrue(!lib.remove("ode-to-joy"))
    }

    @Test fun `curriculum integrity`() {
        val lessons = curriculum.lessons()
        assertEquals(lessons.size, lessons.map { it.id }.toSet().size)
        assertEquals(LessonType.entries.toSet(), lessons.map { it.type }.toSet())
        assertEquals(Stage.entries, RelearnPath.stages.map { it.stage })
        for (stage in Stage.entries) {
            val inStage = curriculum.lessonsFor(stage)
            assertTrue("$stage has 15+ lessons", inStage.size >= 15)
            assertEquals("$stage ends with its gate", curriculum.gateFor(stage), inStage.last())
            assertTrue(curriculum.gateFor(stage).isGate && curriculum.gateFor(stage).type == LessonType.GATE_TEST)
            assertEquals(1, inStage.count { it.isGate })
            // Units and orders are contiguous.
            val units = inStage.map { it.unit }.distinct()
            assertEquals((1..units.size).toList(), units)
            assertTrue(inStage.zipWithNext().all { (a, b) -> a.unit < b.unit || (a.unit == b.unit && b.order == a.order + 1) })
            assertTrue("$stage has every non-posture content type", setOf(LessonType.PIECE, LessonType.TECHNIQUE, LessonType.THEORY, LessonType.EAR, LessonType.SIGHT_READING).all { t -> inStage.any { it.type == t } })
        }
        for (l in lessons) {
            assertTrue(l.title.isNotBlank() && l.description.length > 30)
            val d = curriculum.details(l.id)!!
            assertTrue(d.practises.isNotEmpty() && d.focus.isNotEmpty() && d.minutes > 0)
            when (val ref = ContentRef.parse(l.contentRef)) {
                is ContentRef.PieceRef -> assertNotNull("${l.id} piece ${ref.pieceId}", BuiltInPieces.get(ref.pieceId))
                is ContentRef.ExerciseRef -> ScoreAssertions.assertWellFormed(gen.generate(ref.spec), checkXml = false)
                is ContentRef.TheoryRef -> assertTrue(TheoryBank.questions(ref.topic, ref.level, 1, 5).isNotEmpty())
                is ContentRef.PostureRef -> assertNotNull(PostureGuides.get(ref.topic))
                is ContentRef.GateRef -> assertEquals(l.stage, ref.stage)
            }
            assertEquals(l.contentRef, ContentRef.format(ContentRef.parse(l.contentRef)))
        }
        for (track in StyleTrack.entries) assertTrue("$track lessons", curriculum.lessonsFor(track).size >= 4)
        for (stage in Stage.entries) for (req in GateSpecs.forStage(stage).requirements) {
            when (val ref = ContentRef.parse(req.ref)) {
                is ContentRef.PieceRef -> assertNotNull(BuiltInPieces.get(ref.pieceId))
                is ContentRef.ExerciseRef -> gen.generate(ref.spec)
                is ContentRef.TheoryRef -> TheoryBank.question(ref.topic, ref.level, 0)
                else -> error("unexpected gate ref ${req.ref}")
            }
        }
        // Every built-in piece is used by at least one lesson or gate.
        val used = lessons.map { it.contentRef }.toSet() + GateSpecs.all.values.flatMap { it.requirements.map { r -> r.ref } }
        for (p in BuiltInPieces.all) assertTrue("${p.id} used", "piece:${p.id}" in used)
        assertEquals("rb.1.1", curriculum.next(curriculum.gateFor(Stage.REAWAKEN).id)!!.id)
    }

    @Test fun `gate evaluation`() {
        val gate = GateSpecs.forStage(Stage.REAWAKEN)
        val all = gate.requirements.associate { it.ref to 95.0 }
        assertTrue(gate.evaluate(all).passed)
        val one = all + (gate.requirements.first().ref to 50.0)
        val out = gate.evaluate(one)
        assertTrue(!out.passed && out.failing.size == 1)
    }
}
