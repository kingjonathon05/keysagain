package app.keysagain.learn

import app.keysagain.learn.practice.BasicScoringEngine
import app.keysagain.model.HandsSetting
import app.keysagain.model.NoteEvent
import app.keysagain.model.ScoredNote
import app.keysagain.model.ScoringOptions
import app.keysagain.model.SessionMode
import app.keysagain.model.Verdict
import app.keysagain.testing.PerformanceFactory
import app.keysagain.testing.TestScores
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BasicScoringEngineTest {
    private val start = 1_000_000_000L

    private fun runFlow(events: List<NoteEvent>, options: ScoringOptions = ScoringOptions()): Pair<List<ScoredNote>, app.keysagain.model.SessionSummary> {
        val score = TestScores.odeToJoy
        val run = BasicScoringEngine().start(score, options, "s1", start)
        val out = ArrayList<ScoredNote>()
        runTest(UnconfinedTestDispatcher()) {
            val job = launch { run.results.toList(out) }
            for (e in events) { run.tick(e.timeNanos); run.onEvent(e) }
            val summary = run.finish((events.maxOfOrNull { it.timeNanos } ?: start) + 10_000_000_000L)
            job.cancel()
            summaryHolder = summary
        }
        return out to summaryHolder!!
    }
    private var summaryHolder: app.keysagain.model.SessionSummary? = null

    @Test fun perfectPerformanceIsAllCorrect() {
        val score = TestScores.odeToJoy
        val (notes, summary) = runFlow(PerformanceFactory.perform(score, start))
        assertEquals(score.notes.size, summary.notesExpected)
        assertEquals(score.notes.size, summary.notesCorrect)
        assertEquals(1.0, summary.accuracy, 1e-9)
        assertEquals(1.0, summary.timingScore, 1e-9)
        assertTrue(notes.all { it.verdicts.isEmpty() })
        assertTrue(summary.weakMeasures.isEmpty())
    }

    @Test fun lateByConstantOffsetIsFlagged() {
        val score = TestScores.odeToJoy
        val (notes, summary) = runFlow(PerformanceFactory.perform(score, start, mistakes = PerformanceFactory.Mistakes(constantOffsetMs = 120.0)))
        assertEquals(score.notes.size, summary.notesCorrect)
        assertTrue(notes.all { Verdict.LATE in it.verdicts })
        assertEquals(120.0, summary.meanTimingErrorMs, 1.0)
        assertEquals(0.0, summary.timingScore, 1e-9)
    }

    @Test fun wrongAndSkippedNotes() {
        val score = TestScores.odeToJoy
        val (notes, summary) = runFlow(PerformanceFactory.perform(score, start, mistakes = PerformanceFactory.Mistakes(wrongNoteEvery = 5, skipEvery = 7)))
        val wrong = notes.count { Verdict.WRONG_NOTE in it.verdicts }
        val missed = notes.count { Verdict.MISSED in it.verdicts }
        assertTrue("wrong=$wrong", wrong > 0)
        assertTrue("missed=$missed", missed > 0)
        assertEquals(wrong, summary.wrongNotes)
        assertEquals(score.notes.size, summary.notesCorrect + summary.missedNotes + summary.wrongNotes)
        assertTrue(summary.accuracy < 1.0)
    }

    @Test fun shortNotesAndDynamics() {
        val plain = TestScores.cMajorScale
        val score = plain.copy(notes = plain.notes.map { it.copy(velocity = 60) })
        val run = BasicScoringEngine().start(score, ScoringOptions(), "s", start)
        val out = ArrayList<ScoredNote>()
        runTest(UnconfinedTestDispatcher()) {
            val job = launch { run.results.toList(out) }
            for (e in PerformanceFactory.perform(plain, start, mistakes = PerformanceFactory.Mistakes(velocity = 120, durationFactor = 0.2))) run.onEvent(e)
            run.finish(start + 60_000_000_000L)
            job.cancel()
        }
        assertTrue(out.all { Verdict.TOO_LOUD in it.verdicts && Verdict.TOO_SHORT in it.verdicts })
    }

    @Test fun waitModeHaltsUntilChordIsPlayed() {
        val score = TestScores.odeToJoy
        val run = BasicScoringEngine().start(score, ScoringOptions(mode = SessionMode.PRACTICE_WAIT), "w", start)
        val firstTick = run.position.value
        val expectedIds = score.notes.filter { it.startTick == 0L }.map { it.id }.toSet()
        assertEquals(expectedIds, run.nextExpected.value)
        run.tick(start + 10_000_000_000L) // time passing does nothing in wait mode
        assertEquals(firstTick, run.position.value)
        run.onEvent(NoteEvent.NoteOn(64, 80, start + 1))
        assertEquals(firstTick, run.position.value) // left-hand note still pending
        run.onEvent(NoteEvent.NoteOn(48, 80, start + 2))
        assertEquals(480L, run.position.value)
        run.onEvent(NoteEvent.NoteOn(50, 80, start + 3)) // wrong
        val s = run.finish(start + 4)
        assertEquals(1, s.wrongNotes)
        assertEquals(2, s.notesCorrect)
    }

    @Test fun handsFilterAndLoopRange() {
        val score = TestScores.odeToJoy
        val run = BasicScoringEngine().start(score, ScoringOptions(hands = HandsSetting.RIGHT, loopStartTick = 1920, loopEndTick = 3840), "l", start)
        val s = run.finish(start)
        assertEquals(4, s.notesExpected)
        assertEquals(4, s.missedNotes)
    }
}
