package app.keysagain.learn

import app.keysagain.learn.placement.PlacementScoring
import app.keysagain.learn.placement.PlacementSection
import app.keysagain.learn.placement.ProbeAnalysis
import app.keysagain.learn.placement.Staircase
import app.keysagain.model.NoteEvent
import app.keysagain.model.SkillAxis
import app.keysagain.model.Stage
import app.keysagain.testing.PerformanceFactory
import app.keysagain.testing.TestScores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacementTest {
    @Test fun staircaseClimbsUntilTwoMisses() {
        val s = Staircase(maxLevel = 8, maxQuestions = 10)
        s.record(true); assertEquals(3, s.level) // fast start: +2 while easy
        s.record(true); assertEquals(4, s.level)
        s.record(false); assertEquals(3, s.level)
        s.record(true); assertEquals(4, s.level)
        assertTrue(!s.done)
        s.record(false)
        assertTrue(s.done)
        assertEquals(3, s.highestPassed)
        assertEquals(37.5, s.score, 1e-9)
    }

    @Test fun staircaseStopsAtTop() {
        val s = Staircase(maxLevel = 4, maxQuestions = 10)
        repeat(4) { if (!s.done) s.record(true) }
        assertTrue(s.done)
        assertEquals(100.0, s.score, 1e-9)
    }

    @Test fun probeNamesScaleAndRecognisesPiece() {
        val scale = TestScores.cMajorScale
        val ode = TestScores.odeToJoy
        val scaleEvents = PerformanceFactory.perform(scale, 0)
        val odeEvents = PerformanceFactory.perform(ode, 10_000_000_000L)
            .map { e -> if (e is NoteEvent.NoteOn) e.copy(note = e.note + 2) else (e as NoteEvent.NoteOff).copy(note = e.note + 2) } // transposed to D
        val r = ProbeAnalysis.analyze(scaleEvents + odeEvents, listOf("Ode to Joy" to ode, "Scale" to scale))
        assertTrue(r.scales.toString(), "C major" in r.scales)
        assertEquals("Ode to Joy", r.recognised.first().first)
        assertTrue(r.handsTogetherShare > 0.2) // the Ode has a left hand
        assertTrue(r.repertoireScore > 30)
    }

    @Test fun emptyProbe() {
        val r = ProbeAnalysis.analyze(emptyList(), emptyList())
        assertEquals(0, r.notesPlayed)
        assertEquals(0.0, r.repertoireScore, 1e-9)
    }

    @Test fun skillsAndStage() {
        val all = PlacementSection.entries.associateWith { 70.0 }
        val skills = PlacementScoring.skills(all, null)
        assertEquals(SkillAxis.entries.toSet(), skills.keys)
        assertEquals(Stage.RECLAIM, PlacementScoring.stage(skills))
        assertEquals(Stage.REAWAKEN, PlacementScoring.stage(PlacementScoring.skills(emptyMap(), null)))
        assertEquals(Stage.BEYOND, PlacementScoring.stage(PlacementScoring.skills(PlacementSection.entries.associateWith { 95.0 }, null)))
        assertEquals(Stage.REBUILD, PlacementScoring.stage(PlacementScoring.skills(PlacementSection.entries.associateWith { 40.0 }, null)))
    }

    @Test fun longestCommonRun() {
        assertEquals(3, ProbeAnalysis.longestCommonRun(intArrayOf(1, 2, 3, 9), intArrayOf(0, 1, 2, 3)))
    }
}
