package app.keysagain.learn

import app.keysagain.learn.music.ExerciseParams
import app.keysagain.learn.music.Key
import app.keysagain.learn.music.LocalExercises
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Hand
import app.keysagain.model.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExercisesTest {
    private fun spec(gen: String, vararg p: Pair<String, String>, seed: Long = 0) = ExerciseSpec("x", gen, p.toMap(), seed)

    @Test fun cMajorScaleOneOctaveRightHand() {
        val s = LocalExercises.generate(spec(ExerciseParams.SCALE, ExerciseParams.KEY to "0M", ExerciseParams.HANDS to "RIGHT"))
        assertEquals(listOf(60, 62, 64, 65, 67, 69, 71, 72, 71, 69, 67, 65, 64, 62, 60), s.notes.map { it.pitch })
        assertEquals(listOf(1, 2, 3, 1, 2, 3, 4, 5), s.notes.take(8).map { it.finger })
        assertTrue(s.notes.all { it.hand == Hand.RIGHT })
    }

    @Test fun contraryMotionMirrorsHands() {
        val s = LocalExercises.generate(spec(ExerciseParams.SCALE, ExerciseParams.KEY to "0M", ExerciseParams.HANDS to "BOTH", ExerciseParams.MOTION to "contrary"))
        val rh = s.notesFor(Hand.RIGHT).map { it.pitch }
        val lh = s.notesFor(Hand.LEFT).map { it.pitch }
        assertEquals(rh.size, lh.size)
        assertEquals(60, rh.first()); assertEquals(60, lh.first())
        for (i in 1..7) { assertTrue(rh[i] > rh[i - 1]); assertTrue(lh[i] < lh[i - 1]) }
        assertEquals(listOf(60, 59, 57, 55, 53, 52, 50, 48), lh.take(8))
    }

    @Test fun harmonicMinorAndMeasures() {
        val s = LocalExercises.generate(spec(ExerciseParams.SCALE, ExerciseParams.KEY to Key(9, Mode.MINOR).id(), ExerciseParams.OCTAVES to "2"))
        assertTrue(s.notes.any { it.pitch % 12 == 8 }) // G# leading note
        assertTrue(s.notes.none { it.pitch % 12 == 7 })
        assertTrue(s.notes.all { it.measureIndex < s.measures.size })
        assertEquals(0, s.keySignatures.first().fifths)
    }

    @Test fun sightReadingIsDeterministicPerSeedAndVaries() {
        val a = LocalExercises.generate(spec(ExerciseParams.SIGHT_READ, ExerciseParams.LEVEL to "4", seed = 7))
        val b = LocalExercises.generate(spec(ExerciseParams.SIGHT_READ, ExerciseParams.LEVEL to "4", seed = 7))
        val c = LocalExercises.generate(spec(ExerciseParams.SIGHT_READ, ExerciseParams.LEVEL to "4", seed = 8))
        assertEquals(a.notes, b.notes)
        assertNotEquals(a.notes, c.notes)
        for (level in 1..10) for (seed in 0L until 20L) {
            val s = LocalExercises.generate(spec(ExerciseParams.SIGHT_READ, ExerciseParams.LEVEL to "$level", seed = seed))
            val barTicks = s.measures.first().lengthTicks
            // Every bar of the right hand is exactly full.
            s.notesFor(Hand.RIGHT).groupBy { it.measureIndex }.forEach { (_, ns) -> assertEquals(barTicks, ns.sumOf { it.durationTicks }) }
            assertTrue(s.notes.all { it.pitch in 21..108 })
        }
    }

    @Test fun otherGenerators() {
        for (g in ExerciseParams.ALL) {
            val s = LocalExercises.generate(spec(g, ExerciseParams.HANDS to "BOTH", ExerciseParams.KEY to "2M"))
            assertTrue("$g empty", s.notes.isNotEmpty())
        }
        val prog = LocalExercises.generate(spec(ExerciseParams.CHORD_PROGRESSION, ExerciseParams.PROGRESSION to "ii7-V7-Imaj7"))
        assertEquals(listOf("Dm7", "G7", "Cmaj7"), prog.chordSymbols.map { it.symbol })
        val hanon = LocalExercises.generate(spec(ExerciseParams.HANON, ExerciseParams.NUMBER to "1", ExerciseParams.HANDS to "RIGHT"))
        assertEquals(listOf(60, 64, 65, 67, 69, 67, 65, 64), hanon.notes.take(8).map { it.pitch })
    }
}
