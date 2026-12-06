package app.keysagain.scoring

import app.keysagain.model.HandsSetting
import app.keysagain.model.ScoringOptions
import app.keysagain.model.SessionMode
import app.keysagain.model.Verdict
import app.keysagain.testing.ScoringTestScores
import app.keysagain.testing.TestScores
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaitModeTest {
    private val harnesses = ArrayList<Harness>()
    private fun harness(score: app.keysagain.model.Score, options: ScoringOptions = ScoringOptions(mode = SessionMode.PRACTICE_WAIT)) =
        Harness(score, options).also { harnesses += it }

    @After fun tearDown() = harnesses.forEach { it.results.stop(); it.feedback.stop(); it.passes.stop() }

    private val scale = TestScores.cMajorScale

    @Test fun positionHaltsAtTheNextChordUntilPlayed() {
        val h = harness(scale)
        assertTrue(h.run.isWaitMode)
        h.tick(5000.0)
        assertEquals(0L, h.run.position.value)
        assertEquals(setOf(0), h.run.nextExpected.value)
        h.on(60, 6000.0)
        h.tick(6300.0)
        assertEquals("moves at tempo after the chord", 240L, h.run.position.value)
        h.tick(9000.0)
        assertEquals("halts at the next chord", 480L, h.run.position.value)
        assertEquals(setOf(1), h.run.nextExpected.value)
    }

    @Test fun nothingIsEverMissed() {
        val h = harness(scale)
        h.tick(60_000.0)
        val s = h.finish(60_000.0)
        assertTrue(h.results.items.isEmpty())
        assertEquals(0, s.missedNotes)
        assertEquals(0, s.notesExpected)
    }

    @Test fun wrongNotesAreFlaggedButDoNotAdvance() {
        val h = harness(scale)
        h.on(61, 100.0); h.off(61, 200.0)
        val wrong = h.results.items.single()
        assertEquals(setOf(Verdict.WRONG_NOTE), wrong.verdicts)
        assertEquals(0, wrong.expectedNoteId)
        assertEquals(61, wrong.playedPitch)
        h.tick(1000.0)
        assertEquals(0L, h.run.position.value)
        h.on(60, 1200.0)
        val ok = h.results.items.last()
        assertEquals(0, ok.expectedNoteId)
        assertTrue(ok.isPitchCorrect)
        assertNull("timing is not judged in wait mode", ok.timingErrorMs)
        assertEquals(setOf(1), h.run.nextExpected.value)
        val s = h.finish(1300.0)
        assertEquals(1, s.notesExpected)
        assertEquals("needed a correction", 0, s.notesCorrect)
        assertEquals(1, s.wrongNotes)
        assertEquals(1.0, s.timingScore, 0.0)
    }

    @Test fun chordNeedsEveryNoteInAnyOrder() {
        val score = ScoringTestScores.chordProgression
        val h = harness(score)
        val chord0 = score.notes.filter { it.startTick == 0L }
        val chord1 = score.notes.filter { it.startTick == 960L }
        h.on(chord0[2].pitch, 100.0)
        h.on(chord0[0].pitch, 400.0)
        assertEquals(setOf(chord0[1].id, chord0[3].id), h.run.nextExpected.value)
        h.tick(2000.0)
        assertEquals(0L, h.run.position.value)
        h.on(chord0[3].pitch, 2100.0)
        h.on(chord0[1].pitch, 2500.0)
        h.tick(2501.0)
        assertEquals(chord1.map { it.id }.toSet(), h.run.nextExpected.value)
        assertEquals(4, h.results.items.size)
        assertTrue(h.results.items.all { it.isPitchCorrect })
    }

    @Test fun restrikingAChordNoteIsIgnored() {
        val score = ScoringTestScores.chordProgression
        val h = harness(score)
        val chord0 = score.notes.filter { it.startTick == 0L }
        h.on(chord0[0].pitch, 0.0); h.off(chord0[0].pitch, 50.0)
        h.on(chord0[0].pitch, 100.0)
        assertEquals(1, h.results.items.size)
        assertEquals(0, h.finish(200.0).extraNotes)
    }

    @Test fun playingAheadJumpsThePosition() {
        val h = harness(scale)
        h.on(60, 0.0)
        h.on(62, 50.0) // well before the clock reaches tick 480
        h.tick(60.0)
        assertTrue("position at or past the completed chord", h.run.position.value >= 480L)
    }

    @Test fun handsFilterIgnoresTheOtherHand() {
        val ode = TestScores.odeToJoy
        val h = harness(ode, ScoringOptions(mode = SessionMode.PRACTICE_WAIT, hands = HandsSetting.LEFT))
        h.on(64, 0.0) // right-hand note: ignored
        h.on(48, 10.0)
        assertEquals(1, h.results.items.size)
        assertEquals(48, h.results.items.single().playedPitch)
        assertEquals(0, h.finish(100.0).extraNotes)
    }

    @Test fun loopWrapsAndReportsPasses() {
        val h = harness(scale, ScoringOptions(mode = SessionMode.PRACTICE_WAIT, loopStartTick = 0, loopEndTick = 960))
        h.on(60, 0.0); h.on(62, 600.0)
        assertEquals(1, h.passes.items.size)
        assertEquals(1, h.run.passIndex.value)
        assertEquals(setOf(0), h.run.nextExpected.value)
        h.tick(601.0)
        assertEquals(0L, h.run.position.value)
        h.on(61, 700.0)
        h.on(60, 800.0); h.on(62, 1400.0)
        val second = h.passes.items[1]
        assertEquals(1, second.wrongNotes)
        assertEquals(1, second.notesCorrect)
    }

    @Test fun extraNotesAfterTheEnd() {
        val h = harness(TestScores.fromPitches("two", listOf(60, 62)))
        h.on(60, 0.0); h.on(62, 100.0)
        h.on(70, 200.0)
        val s = h.finish(300.0)
        assertEquals(1, s.extraNotes)
        assertEquals(1, h.passes.items.size)
        assertTrue(h.run.nextExpected.value.isEmpty())
    }
}
