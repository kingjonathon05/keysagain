package app.keysagain.content

import app.keysagain.content.exercise.ContentExerciseGenerator
import app.keysagain.content.exercise.EarTraining
import app.keysagain.content.exercise.ExerciseRefs
import app.keysagain.content.exercise.TheoryAnswer
import app.keysagain.content.exercise.TheoryBank
import app.keysagain.content.exercise.TheoryTopic
import app.keysagain.content.theory.MusicKey
import app.keysagain.model.Hand
import app.keysagain.model.NoteEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingAndEarTest {
    private val gen = ContentExerciseGenerator()

    @Test fun `sight-reading never repeats across seeds and respects its level`() {
        for (level in 1..8) {
            val seen = HashSet<String>()
            repeat(60) { seed ->
                val s = gen.generate(ExerciseRefs.spec("sightread", mapOf("level" to "$level"), seed.toLong()))
                ScoreAssertions.assertWellFormed(s, checkXml = seed < 5)
                seen += s.notes.joinToString(",") { "${it.pitch}@${it.startTick}/${it.durationTicks}" }
                val fifths = s.keySignatures.first().fifths
                val max = intArrayOf(0, 1, 1, 1, 2, 3, 4, 5)[level - 1]
                assertTrue("level $level key ${fifths}", kotlin.math.abs(fifths) <= max)
                // Each bar of each hand never overflows its measure.
                for (hand in Hand.entries) for (m in s.measures) {
                    val inBar = s.notes.filter { it.hand == hand && it.measureIndex == m.index && it.voice == 1 }
                    assertTrue("level $level bar overflow", inBar.all { it.endTick <= m.startTick + m.lengthTicks })
                }
                if (level <= 2) assertTrue("level $level right hand only", s.notes.all { it.hand == Hand.RIGHT })
                if (level >= 4) assertTrue("level $level hands together", s.notes.any { it.hand == Hand.LEFT })
                // Ends on the tonic.
                val last = s.notes.filter { it.hand == Hand.RIGHT || level == 3 }.maxBy { it.startTick }
                assertEquals("level $level ends on tonic", MusicKey(fifths, s.keySignatures.first().mode).tonic, Math.floorMod(last.pitch, 12))
            }
            assertTrue("level $level unique exercises (${seen.size})", seen.size >= 58)
        }
    }

    @Test fun `rhythm exercises fill every bar`() {
        for (level in 1..8) repeat(10) { seed ->
            val s = gen.generate(ExerciseRefs.spec("rhythm", mapOf("level" to "$level"), seed.toLong()))
            ScoreAssertions.assertWellFormed(s, checkXml = seed < 2)
            for (m in s.measures) for (hand in Hand.entries) {
                val notes = s.notes.filter { it.hand == hand && it.measureIndex == m.index }
                assertTrue(notes.all { it.endTick <= m.startTick + m.lengthTicks })
            }
            if (level == 8) assertTrue(s.notes.any { it.hand == Hand.LEFT })
        }
    }

    @Test fun `note reading stays in range and never repeats a note twice running`() {
        val s = gen.generate(ExerciseRefs.spec("notereading", mapOf("clef" to "treble", "level" to "1", "count" to "40"), 3))
        assertTrue(s.notes.all { it.pitch in 60..67 })
        assertTrue(s.notes.zipWithNext().none { (a, b) -> a.pitch == b.pitch })
        val bass = gen.generate(ExerciseRefs.spec("notereading", mapOf("clef" to "bass", "level" to "3"), 3))
        assertTrue(bass.notes.all { it.hand == Hand.LEFT && it.pitch in 40..60 })
    }

    @Test fun `ear items check answers`() {
        val iv = EarTraining.interval(3, 7)
        val answer = iv.answer
        assertTrue(iv.isCorrect(answer))
        assertTrue("an octave higher is fine", iv.isCorrect(answer.map { a -> IntArray(a.size) { a[it] + 12 } }))
        assertFalse(iv.isCorrect(answer.map { a -> IntArray(a.size) { a[it] + 1 } }))
        val chord = EarTraining.chord(2, 4)
        assertTrue(chord.isCorrect(listOf(chord.answer[0].map { it - 12 }.toIntArray())))
        val prog = EarTraining.progression(2, 5)
        assertEquals(4, prog.answer.size)
        assertTrue(prog.isCorrect(prog.answer))
        assertTrue(prog.choices.contains(prog.label))
        val mel = EarTraining.melody(4, 9)
        assertTrue(mel.isCorrect(mel.answer))
        assertEquals(6, mel.answer.size)
    }

    @Test fun `theory banks are answerable by playing`() {
        for (topic in TheoryTopic.entries) for (level in 1..4) {
            val qs = TheoryBank.questions(topic, level, 1, 8)
            assertTrue("$topic $level has questions", qs.size >= 3)
            for (q in qs) {
                assertTrue(q.prompt.isNotBlank() && q.explanation.isNotBlank())
                // The model answer, played back as moments, must satisfy the checker.
                val model = q.modelAnswer()
                ScoreAssertions.assertWellFormed(model)
                val moments = model.notes.groupBy { it.startTick }.toSortedMap().values.map { g -> g.map { it.pitch }.toIntArray() }
                assertTrue("$topic L$level '${q.prompt}' model answer passes", q.check(moments))
                assertFalse("$topic empty answer fails", q.check(emptyList()))
            }
        }
        val cadence = TheoryBank.question(TheoryTopic.CADENCES, 1, 3)
        assertFalse(cadence.check(listOf(intArrayOf(60, 64, 67))))
    }

    @Test fun `moments group near-simultaneous notes`() {
        val ev = listOf(
            NoteEvent.NoteOn(60, 80, 0), NoteEvent.NoteOn(64, 80, 20_000_000), NoteEvent.NoteOn(67, 80, 40_000_000),
            NoteEvent.NoteOff(60, 300_000_000), NoteEvent.NoteOn(62, 80, 500_000_000),
        )
        val m = TheoryAnswer.momentsFrom(ev)
        assertEquals(2, m.size)
        assertEquals(listOf(60, 64, 67), m[0].toList())
    }
}
