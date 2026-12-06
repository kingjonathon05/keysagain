package app.keysagain.learn

import app.keysagain.learn.quiz.Answer
import app.keysagain.learn.quiz.AnswerJudge
import app.keysagain.learn.quiz.Outcome
import app.keysagain.learn.quiz.Question
import app.keysagain.learn.quiz.QuestionBank
import app.keysagain.learn.quiz.QuizStats
import app.keysagain.learn.quiz.RhythmMath
import app.keysagain.learn.quiz.Topic
import app.keysagain.model.SkillAxis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QuizTest {
    private fun q(a: Answer) = Question("q", "p", a, SkillAxis.HARMONY)
    private val ms = 1_000_000L

    @Test fun singleNotes() {
        assertEquals(Outcome.RIGHT, AnswerJudge(q(Answer.Note(61, false))).onNote(61, 0, emptySet()).outcome)
        assertEquals(Outcome.WRONG, AnswerJudge(q(Answer.Note(61, false))).onNote(73, 0, emptySet()).outcome)
        assertEquals(Outcome.RIGHT, AnswerJudge(q(Answer.Note(61, true))).onNote(73, 0, emptySet()).outcome)
    }

    @Test fun chordsAccumulateAndCheckBass() {
        val j = AnswerJudge(q(Answer.ChordTones(setOf(0, 4, 7))))
        assertEquals(Outcome.PENDING, j.onNote(60, 0, setOf(60)).outcome)
        assertEquals(Outcome.PENDING, j.onNote(64, 10 * ms, setOf(60, 64)).outcome)
        assertEquals(Outcome.RIGHT, j.onNote(55, 20 * ms, setOf(60, 64, 55)).outcome)
        assertEquals(Outcome.WRONG, AnswerJudge(q(Answer.ChordTones(setOf(0, 4, 7)))).onNote(63, 0, setOf(63)).outcome)
        val inv = AnswerJudge(q(Answer.ChordTones(setOf(0, 4, 7), bass = 4)))
        inv.onNote(60, 0, setOf(60)); inv.onNote(64, ms, setOf(60, 64))
        assertEquals(Outcome.WRONG, inv.onNote(67, 2 * ms, setOf(60, 64, 67)).outcome)
        val inv2 = AnswerJudge(q(Answer.ChordTones(setOf(0, 4, 7), bass = 4)))
        inv2.onNote(52, 0, setOf(52)); inv2.onNote(60, ms, setOf(52, 60))
        assertEquals(Outcome.RIGHT, inv2.onNote(67, 2 * ms, setOf(52, 60, 67)).outcome)
    }

    @Test fun chordWindowAllowsRolledChordsWithoutHeldState() {
        val j = AnswerJudge(q(Answer.ChordTones(setOf(0, 4, 7))))
        j.onNote(60, 0, emptySet()); j.onNote(64, 200 * ms, emptySet())
        assertEquals(Outcome.RIGHT, j.onNote(67, 400 * ms, emptySet()).outcome)
        val slow = AnswerJudge(q(Answer.ChordTones(setOf(0, 4, 7))))
        slow.onNote(60, 0, emptySet()); slow.onNote(64, 900 * ms, emptySet())
        assertEquals(Outcome.PENDING, slow.onNote(67, 1800 * ms, emptySet()).outcome)
    }

    @Test fun sequencesAndRhythm() {
        val j = AnswerJudge(q(Answer.Notes(listOf(60, 62, 64))))
        assertEquals(Outcome.PENDING, j.onNote(60, 0, emptySet()).outcome)
        assertEquals(Outcome.WRONG, j.onNote(63, 0, emptySet()).outcome)
        val r = AnswerJudge(q(Answer.Notes(listOf(60, 60, 60), rhythmMs = listOf(500, 250))))
        r.onNote(60, 0, emptySet()); r.onNote(60, 1000 * ms, emptySet())
        assertEquals(Outcome.RIGHT, r.onNote(60, 1500 * ms, emptySet()).outcome) // same shape at half speed
        val bad = AnswerJudge(q(Answer.Notes(listOf(60, 60, 60), rhythmMs = listOf(500, 250))))
        bad.onNote(60, 0, emptySet()); bad.onNote(60, 250 * ms, emptySet())
        assertEquals(Outcome.WRONG, bad.onNote(60, 750 * ms, emptySet()).outcome)
        assertEquals(0.0, RhythmMath.relativeError(listOf(500, 500), listOf(0, 500 * ms, 1000 * ms)), 1e-9)
    }

    @Test fun everyTopicGeneratesAnswerableQuestionsAtEveryLevel() {
        val rnd = Random(42)
        for (topic in Topic.entries) for (level in 1..QuestionBank.MAX_LEVEL) repeat(5) {
            val question = QuestionBank.generate(topic, level, rnd)
            assertTrue(question.prompt.isNotBlank())
            when (val a = question.answer) {
                is Answer.Note -> assertTrue("$topic $a", a.anyOctave || a.note in 21..108)
                is Answer.ChordTones -> { assertTrue(a.pcs.size >= 3); a.bass?.let { assertTrue(it in a.pcs) } }
                is Answer.Notes -> { assertTrue(a.notes.isNotEmpty()); a.rhythmMs?.let { assertEquals(a.notes.size - 1, it.size) } }
            }
            // The expected answer must be judged right when played.
            val j = AnswerJudge(question)
            val outcome = when (val a = question.answer) {
                is Answer.Note -> j.onNote(if (a.anyOctave) 60 + a.note.mod(12) else a.note, 0, emptySet()).outcome
                is Answer.ChordTones -> {
                    val notes = a.pcs.map { 60 + it }.sorted().let { ns -> if (a.bass != null) listOf(48 + a.bass) + ns.filter { it.mod(12) != a.bass } else ns }
                    var o = Outcome.PENDING
                    notes.forEachIndexed { i, n -> o = j.onNote(n, i.toLong(), notes.take(i + 1).toSet()).outcome }
                    o
                }
                is Answer.Notes -> {
                    var t = 0L; var o = Outcome.PENDING
                    a.notes.forEachIndexed { i, n -> o = j.onNote(n, t * ms, emptySet()).outcome; t += a.rhythmMs?.getOrNull(i) ?: 500 }
                    o
                }
            }
            assertEquals("$topic L$level ${question.prompt}", Outcome.RIGHT, outcome)
        }
    }

    @Test fun statsTrackNotesPerMinute() {
        var s = QuizStats()
        repeat(30) { s = s.record(it % 3 != 0, 1000) }
        assertEquals(20, s.correct)
        assertEquals(20.0, s.notesPerMinute(60_000), 1e-9)
        assertEquals(2, s.bestStreak)
    }
}
