package app.keysagain.scoring

import app.keysagain.model.Hand
import app.keysagain.model.Verdict
import app.keysagain.testing.FakeKeyboard
import app.keysagain.testing.PerformanceGenerator
import app.keysagain.testing.PerformanceReplay
import app.keysagain.testing.ScoringFixtures
import app.keysagain.testing.ScoringGoldens
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Replays the recorded performances in :core:testing's resources/performances through the real engine.
 *
 * Regenerate recordings and goldens after an intentional scoring change with
 *   KEYSAGAIN_UPDATE_FIXTURES=1 ./gradlew :core:scoring:testDebugUnitTest --tests '*RecordedPerformancesTest*' --rerun
 * then review the JSON diff.
 */
class RecordedPerformancesTest {
    private val engine = DefaultScoringEngine()
    private fun replay(name: String) = PerformanceReplay.replay(engine, ScoringFixtures.byName(name))

    @Test fun regenerateWhenAsked() {
        assumeTrue(System.getenv("KEYSAGAIN_UPDATE_FIXTURES") == "1")
        val dir = File(System.getProperty("user.dir")).resolve("../testing/src/main/resources/performances").canonicalFile
        ScoringGoldens.writeAll(engine, dir, regenerateRecordings = true)
    }

    @Test fun everyRecordingMatchesItsGolden() {
        assumeTrue(System.getenv("KEYSAGAIN_UPDATE_FIXTURES") != "1")
        val mismatches = ScoringGoldens.verifyAll(engine)
        assertTrue(mismatches.joinToString("\n\n"), mismatches.isEmpty())
    }

    @Test fun recordingsAreTheGeneratorsOutput() {
        assumeTrue(System.getenv("KEYSAGAIN_UPDATE_FIXTURES") != "1")
        for (f in ScoringFixtures.all) {
            val stored = FakeKeyboard::class.java.getResourceAsStream("/performances/${f.file}")!!.readBytes()
            assertArrayEquals(f.name, PerformanceGenerator.generate(f).toBytes(), stored)
        }
    }

    // ---- What each recording must show, independent of the exact golden numbers.

    @Test fun perfectRecordingsAreFlawless() {
        for (piece in listOf("c-major-scale", "ode-to-joy", "chord-progression")) {
            val s = replay("$piece-perfect").summary
            assertEquals(piece, s.notesExpected, s.notesCorrect)
            assertEquals(piece, 0, s.wrongNotes + s.missedNotes + s.extraNotes)
            assertEquals(piece, 1.0, s.timingScore, 1e-9)
            assertTrue(piece, s.weakMeasures.isEmpty())
        }
    }

    @Test fun rushedRecordingsAreEarly() {
        for (piece in listOf("c-major-scale", "ode-to-joy", "chord-progression")) {
            val r = replay("$piece-rushed")
            assertTrue("$piece ${r.summary}", r.summary.meanTimingErrorMs < -40)
            assertTrue(piece, r.results.any { Verdict.EARLY in it.verdicts })
            assertTrue(piece, r.results.none { Verdict.LATE in it.verdicts })
        }
    }

    @Test fun draggingRecordingsAreLate() {
        for (piece in listOf("c-major-scale", "ode-to-joy", "chord-progression")) {
            val r = replay("$piece-dragging")
            assertTrue("$piece ${r.summary}", r.summary.meanTimingErrorMs > 40)
            assertTrue(piece, r.results.any { Verdict.LATE in it.verdicts })
        }
    }

    @Test fun wrongNoteRecordingsFlagEveryFourthNote() {
        for (piece in listOf("c-major-scale", "ode-to-joy", "chord-progression")) {
            val f = ScoringFixtures.byName("$piece-wrong-notes")
            val s = replay(f.name).summary
            assertEquals(piece, f.score.notes.size / 4, s.wrongNotes)
            assertEquals(piece, 0, s.missedNotes)
            assertEquals(piece, 0, s.extraNotes)
        }
    }

    @Test fun missedNoteRecordingsFlagEveryFifthNote() {
        for (piece in listOf("c-major-scale", "ode-to-joy", "chord-progression")) {
            val f = ScoringFixtures.byName("$piece-missed-notes")
            val s = replay(f.name).summary
            assertEquals(piece, f.score.notes.size / 5, s.missedNotes)
            assertEquals(piece, 0, s.wrongNotes + s.extraNotes)
        }
    }

    @Test fun rolledChordsStillMatch() {
        val s = replay("chord-progression-rolled-chords").summary
        assertEquals(s.notesExpected, s.notesCorrect)
        assertEquals(0, s.extraNotes)
    }

    @Test fun ornamentsAreExtraButBarelyCost() {
        val r = replay("ode-to-joy-ornaments")
        assertEquals(r.summary.notesExpected, r.summary.notesCorrect)
        assertTrue(r.summary.extraNotes > 0)
        assertTrue(r.summary.accuracy > 0.85)
    }

    @Test fun rightHandOnlyIgnoresTheLeftHand() {
        val r = replay("ode-to-joy-right-hand")
        assertEquals(15, r.summary.notesExpected)
        assertEquals(0, r.summary.extraNotes)
        assertTrue(r.results.all { it.hand == Hand.RIGHT })
    }

    @Test fun waitModeCountsCorrections() {
        val r = replay("ode-to-joy-wait-mode")
        assertEquals(30, r.summary.notesExpected)
        assertTrue(r.summary.wrongNotes > 0)
        assertEquals(r.summary.notesExpected - r.summary.wrongNotes, r.summary.notesCorrect)
        assertEquals(0, r.summary.missedNotes)
    }

    @Test fun loopRecordingHasThreeCleanPasses() {
        val f = ScoringFixtures.byName("c-major-scale-loop")
        val run = engine.start(f.score, f.options, "loop", PerformanceReplay.START_NANOS)
        val passes = Collector(run.passResults)
        for (e in ScoringFixtures.load(f).toNoteEvents(PerformanceReplay.START_NANOS)) run.onEvent(e)
        run.tick(PerformanceReplay.START_NANOS + 7_200_000_000L)
        passes.stop()
        assertEquals(3, passes.items.size)
        assertTrue(passes.items.all { it.isClean() && it.notesCorrect == 4 })
        assertEquals(12, replay(f.name).summary.notesCorrect)
    }

    @Test fun pedalledStaccatoIsNotTooShort() {
        val r = replay("c-major-scale-pedalled")
        assertTrue(r.results.none { Verdict.TOO_SHORT in it.verdicts })
        assertEquals(8, r.summary.notesCorrect)
    }

    @Test fun slowTempoRecordingIsOnTime() {
        val s = replay("chord-progression-slow-tempo").summary
        assertEquals(s.notesExpected, s.notesCorrect)
        assertEquals(70, s.tempoPercent)
        assertEquals(1.0, s.timingScore, 1e-9)
    }
}
