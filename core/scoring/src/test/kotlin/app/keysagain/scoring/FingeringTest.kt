package app.keysagain.scoring

import app.keysagain.model.Hand
import app.keysagain.model.Measure
import app.keysagain.model.Pitch
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.TimeSignature
import app.keysagain.scoring.fingering.DpFingeringGenerator
import app.keysagain.testing.ScoringTestScores
import app.keysagain.testing.TestScores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FingeringTest {
    private val gen = DpFingeringGenerator()

    private fun melody(hand: Hand, vararg names: String, fingers: Map<Int, Int> = emptyMap()): Score {
        val notes = names.mapIndexed { i, n -> ScoreNote(i, Pitch.parse(n), i * 240L, 240L, hand, measureIndex = i / 8, finger = fingers[i]) }
        return Score("m", "m", notes = notes, measures = listOf(Measure(0, 1, 0, 1920, TimeSignature(4, 4))))
    }

    private fun fingersOf(score: Score) = score.notes.sortedBy { it.startTick }.map { it.finger }

    @Test fun cMajorScaleRightHandAscending() {
        val s = gen.assign(melody(Hand.RIGHT, "C4", "D4", "E4", "F4", "G4", "A4", "B4", "C5"))
        assertEquals(listOf(1, 2, 3, 1, 2, 3, 4, 5), fingersOf(s))
    }

    @Test fun cMajorScaleLeftHandAscending() {
        val s = gen.assign(melody(Hand.LEFT, "C3", "D3", "E3", "F3", "G3", "A3", "B3", "C4"))
        assertEquals(listOf(5, 4, 3, 2, 1, 3, 2, 1), fingersOf(s))
    }

    @Test fun cMajorScaleRightHandDescendingCrossesOver() {
        val s = gen.assign(melody(Hand.RIGHT, "C5", "B4", "A4", "G4", "F4", "E4", "D4", "C4"))
        assertEquals(listOf(5, 4, 3, 2, 1, 3, 2, 1), fingersOf(s))
    }

    @Test fun fiveFingerPatternStaysInPosition() {
        val s = gen.assign(melody(Hand.RIGHT, "C4", "D4", "E4", "F4", "G4", "F4", "E4", "D4", "C4"))
        assertEquals(listOf(1, 2, 3, 4, 5, 4, 3, 2, 1), fingersOf(s))
    }

    @Test fun thumbAvoidsBlackKeysInDMajor() {
        val s = gen.assign(melody(Hand.RIGHT, "D4", "E4", "F#4", "G4", "A4", "B4", "C#5", "D5"))
        val f = fingersOf(s)
        val notes = s.notes.sortedBy { it.startTick }
        assertTrue("no thumb on black: $f", notes.indices.none { f[it] == 1 && Pitch.isBlack(notes[it].pitch) })
        assertEquals(listOf(1, 2, 3, 1, 2, 3, 4, 5), f)
    }

    @Test fun triadsUseStandardShapes() {
        val rh = gen.fingerHand(listOf(60, 64, 67).mapIndexed { i, p -> ScoreNote(i, p, 0, 480, Hand.RIGHT, measureIndex = 0) }, Hand.RIGHT)
        assertEquals(mapOf(0 to 1, 1 to 3, 2 to 5), rh)
        val lh = gen.fingerHand(listOf(48, 52, 55).mapIndexed { i, p -> ScoreNote(i, p, 0, 480, Hand.LEFT, measureIndex = 0) }, Hand.LEFT)
        assertEquals(mapOf(0 to 5, 1 to 3, 2 to 1), lh)
    }

    @Test fun chordFingersAreOrderedByPitch() {
        val s = gen.assign(ScoringTestScores.chordProgression)
        for (hand in Hand.entries) {
            s.notes.filter { it.hand == hand }.groupBy { it.startTick }.values.forEach { chord ->
                val sorted = chord.sortedBy { it.pitch }.map { it.finger!! }
                val expectedOrder = if (hand == Hand.RIGHT) sorted.sorted() else sorted.sortedDescending()
                assertEquals(expectedOrder, sorted)
                assertEquals(sorted.size, sorted.toSet().size)
            }
        }
    }

    @Test fun respectsExistingFingers() {
        // The editor wrote a 4 on F: the generator must keep it and continue sensibly (thumb on G).
        val s = gen.assign(melody(Hand.RIGHT, "C4", "D4", "E4", "F4", "G4", "A4", "B4", "C5", fingers = mapOf(3 to 4)))
        val f = fingersOf(s)
        assertEquals(4, f[3])
        assertEquals(1, f[4])
        assertEquals(listOf(1, 2, 3, 4), f.take(4))
        // Fingers that agree with the optimum change nothing.
        val same = gen.assign(melody(Hand.RIGHT, "C4", "D4", "E4", "F4", "G4", "A4", "B4", "C5", fingers = mapOf(3 to 1)))
        assertEquals(listOf(1, 2, 3, 1, 2, 3, 4, 5), fingersOf(same))
    }

    @Test fun everyNoteGetsAFingerInRange() {
        val s = gen.assign(TestScores.odeToJoy)
        assertTrue(s.notes.all { it.finger in 1..5 })
        assertEquals(TestScores.odeToJoy.notes.map { it.id }, s.notes.map { it.id })
    }

    @Test fun wideLeapsStillProduceValidFingering() {
        val s = gen.assign(melody(Hand.RIGHT, "C4", "C5", "C4", "G5", "C3", "E6"))
        assertTrue(s.notes.all { it.finger in 1..5 })
    }

    @Test fun repeatedNotesKeepTheFinger() {
        val s = gen.assign(melody(Hand.RIGHT, "E4", "E4", "F4", "G4", "G4", "F4", "E4", "D4", "C4"))
        val f = fingersOf(s)
        assertEquals(f[0], f[1])
        assertEquals(f[3], f[4])
        // Stays in one five-finger position: descends G-F-E-D-C as 5-4-3-2-1 with no crossings.
        assertEquals(listOf(5, 4, 3, 2, 1), f.subList(4, 9))
        assertTrue("ascent without crossings: $f", f.subList(0, 4).zipWithNext().all { (a, b) -> a!! <= b!! })
    }

    @Test fun bigChordsLeaveInnerNotesWhenMoreThanFive() {
        val notes = listOf(48, 52, 55, 60, 64, 67).mapIndexed { i, p -> ScoreNote(i, p, 0, 480, Hand.RIGHT, measureIndex = 0) }
        val m = gen.fingerHand(notes, Hand.RIGHT)
        assertTrue(m.size == 5)
        assertEquals(1, m[0])
        assertEquals(5, m[5])
    }

    @Test fun emptyScoreUnchanged() {
        val empty = Score("e", "e", notes = emptyList(), measures = emptyList())
        assertEquals(empty, gen.assign(empty))
    }
}
