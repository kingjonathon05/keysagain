package app.keysagain.scoring

import app.keysagain.model.Hand
import app.keysagain.model.ScoredNote
import app.keysagain.model.ScoringOptions
import app.keysagain.model.Verdict
import app.keysagain.scoring.analysis.AutoSpeedUp
import app.keysagain.scoring.analysis.AutoSpeedUpConfig
import app.keysagain.scoring.analysis.EvennessAnalyzer
import app.keysagain.scoring.analysis.EvennessSample
import app.keysagain.scoring.analysis.SpeedDecision
import app.keysagain.scoring.fingering.DpFingeringGenerator
import app.keysagain.testing.PerformanceFactory
import app.keysagain.testing.TestScores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EvennessAnalyzerTest {
    private fun run(times: List<Double>, velocities: List<Int>, fingers: List<Int?>) =
        times.indices.map { EvennessSample((times[it] * 1e6).toLong(), 60 + it, velocities[it], fingers[it], Hand.RIGHT) }

    private val scaleFingers = listOf(1, 2, 3, 1, 2, 3, 4, 5)

    @Test fun perfectRunScores100() {
        val r = EvennessAnalyzer.analyze(run(List(8) { it * 250.0 }, List(8) { 80 }, scaleFingers))
        assertEquals(100, r.score)
        assertEquals(250.0, r.meanIntervalMs, 1e-6)
        assertEquals(0.0, r.timingRmsMs, 1e-6)
        assertNull(r.unevenFinger)
        assertEquals(Hand.RIGHT, r.hand)
    }

    @Test fun steadyButOffMetronomeIsStillEven() {
        val r = EvennessAnalyzer.analyze(run(List(8) { 100 + it * 231.0 }, List(8) { 70 }, scaleFingers))
        assertEquals(100, r.score)
        assertEquals(231.0, r.meanIntervalMs, 1e-6)
    }

    @Test fun lateThumbAndWeakFourthAreFound() {
        // Thumb (crossing) arrives 30 ms late; finger 4 is soft.
        val times = List(8) { it * 250.0 + if (scaleFingers[it] == 1 && it > 0) 30.0 else 0.0 }
        val vel = List(8) { if (scaleFingers[it] == 4) 55 else 80 }
        val r = EvennessAnalyzer.analyze(run(times, vel, scaleFingers))
        assertTrue(r.score < 100)
        val thumb = r.fingers.first { it.finger == 1 }
        assertTrue("thumb drags: ${thumb.meanTimingDeviationMs}", thumb.meanTimingDeviationMs > 5)
        val fourth = r.fingers.first { it.finger == 4 }
        assertTrue(fourth.meanVelocityDeviation < -15)
        assertEquals(5, r.fingers.size)
    }

    @Test fun unevenFingerNeedsRepeatedEvidence() {
        val fingers = listOf(1, 2, 3, 1, 2, 3, 1, 2, 3)
        val times = List(9) { it * 200.0 + if (fingers[it] == 3) 25.0 else 0.0 }
        val r = EvennessAnalyzer.analyze(run(times, List(9) { 80 }, fingers))
        assertEquals(3, r.unevenFinger)
    }

    @Test fun chordsCountAsOneStep() {
        val samples = (0 until 6).flatMap { i ->
            listOf(EvennessSample((i * 300.0 * 1e6).toLong(), 60 + i, 80, 1), EvennessSample(((i * 300.0 + 10) * 1e6).toLong(), 64 + i, 80, 3))
        }
        val r = EvennessAnalyzer.analyze(samples)
        assertEquals(300.0, r.meanIntervalMs, 1.0)
        assertTrue(r.timingEvenness > 0.9)
    }

    @Test fun velocityVariationLowersTheScore() {
        val vel = listOf(60, 100, 60, 100, 60, 100, 60, 100)
        val r = EvennessAnalyzer.analyze(run(List(8) { it * 250.0 }, vel, scaleFingers))
        assertEquals(20.0, r.velocityStdDev, 1e-9)
        assertEquals(0.2, r.velocityEvenness, 1e-9)
        assertEquals(68, r.score)
    }

    @Test fun emptyAndTinyRuns() {
        assertEquals(100, EvennessAnalyzer.analyze(emptyList()).score)
        val one = EvennessAnalyzer.analyze(run(listOf(0.0), listOf(80), listOf(1)))
        assertEquals(1.0, one.timingEvenness, 0.0)
    }

    @Test fun analyzesScoredNotesFromARunWithFingering() {
        val score = DpFingeringGenerator().assign(TestScores.cMajorScale)
        val run = DefaultScoringEngine().start(score, ScoringOptions(judgeDuration = false), "s", T0)
        val results = Collector(run.results)
        val events = PerformanceFactory.perform(score, startNanos = T0, mistakes = PerformanceFactory.Mistakes(timingJitterMs = 15.0))
        events.forEach { run.onEvent(it) }
        run.finish(events.last().timeNanos)
        results.stop()
        val extra = ScoredNote("s", null, null, 99, null, 80, null, null, null, null, null, 0, setOf(Verdict.EXTRA), T0)
        val reports = EvennessAnalyzer.analyzeScored(results.items + extra, score)
        val r = reports.getValue(Hand.RIGHT)
        assertEquals(8, r.notes.size)
        assertEquals(listOf(1, 2, 3, 4, 5), r.fingers.map { it.finger })
        assertTrue(r.score in 50..100)
    }
}

class AutoSpeedUpTest {
    private fun pass(clean: Boolean, tempo: Int, index: Int = 0) = LoopPassResult(
        passIndex = index, tempoPercent = tempo, notesExpected = 8, notesCorrect = if (clean) 8 else 7,
        wrongNotes = 0, missedNotes = if (clean) 0 else 1, extraNotes = 0, meanTimingErrorMs = 0.0,
        timingStdDevMs = 5.0, maxAbsTimingErrorMs = 20.0, onTimeFraction = 1.0, startNanos = 0, endNanos = 1,
    )

    @Test fun raisesAfterACleanPassUpToTheTarget() {
        val a = AutoSpeedUp(AutoSpeedUpConfig(stepPercent = 5, targetPercent = 100))
        var tempo = 85
        val seen = ArrayList<Int>()
        repeat(6) {
            val d = a.onPass(pass(true, tempo))
            tempo = d.tempoPercent
            seen += tempo
        }
        assertEquals(listOf(90, 95, 100, 100, 100, 100), seen)
        assertEquals(SpeedDecision.Reason.AT_TARGET, a.onPass(pass(true, 100)).reason)
    }

    @Test fun needsConsecutiveCleanPasses() {
        val a = AutoSpeedUp(AutoSpeedUpConfig(cleanPassesNeeded = 2, slowDownAfterFailures = 0))
        assertEquals(SpeedDecision.Reason.NEED_MORE_CLEAN_PASSES, a.onPass(pass(true, 70)).reason)
        assertEquals(SpeedDecision.Reason.NOT_CLEAN, a.onPass(pass(false, 70)).reason)
        assertEquals(SpeedDecision.Reason.NEED_MORE_CLEAN_PASSES, a.onPass(pass(true, 70)).reason)
        val d = a.onPass(pass(true, 70))
        assertEquals(SpeedDecision.Reason.RAISED, d.reason)
        assertEquals(75, d.tempoPercent)
    }

    @Test fun capsAtTargetAndSlowsDownAfterRepeatedFailures() {
        val a = AutoSpeedUp(AutoSpeedUpConfig(stepPercent = 10, targetPercent = 80, slowDownAfterFailures = 2, minPercent = 50))
        assertEquals(80, a.onPass(pass(true, 75)).tempoPercent)
        assertEquals(SpeedDecision.Reason.NOT_CLEAN, a.onPass(pass(false, 80)).reason)
        val d = a.onPass(pass(false, 80))
        assertEquals(SpeedDecision.Reason.LOWERED, d.reason)
        assertEquals(75, d.tempoPercent)
        assertEquals(50, AutoSpeedUp(AutoSpeedUpConfig(slowDownAfterFailures = 1, minPercent = 50, slowDownStepPercent = 10)).onPass(pass(false, 55)).tempoPercent)
    }

    @Test fun offTimePassesAreNotClean() {
        val p = pass(true, 80).copy(onTimeFraction = 0.7)
        assertEquals(SpeedDecision.Reason.NOT_CLEAN, AutoSpeedUp().onPass(p).reason)
    }

    @Test fun drivesALoopingRun() {
        val score = TestScores.cMajorScale
        val h = Harness(score, ScoringOptions(tempoPercent = 90, loopStartTick = 0, loopEndTick = 1920))
        val auto = AutoSpeedUp()
        var passStart = 0.0
        repeat(3) {
            val speed = h.run.tempoPercent.value / 100.0
            for (i in 0 until 4) {
                val t = passStart + i * 600.0 / speed
                h.on(score.notes[i].pitch, t); h.off(score.notes[i].pitch, t + 500 / speed)
            }
            passStart += 2400.0 / speed
            h.tick(passStart + 0.5)
            val d = auto.onPass(h.passes.items.last())
            h.run.setTempoPercent(d.tempoPercent, ms(passStart + 1))
        }
        assertEquals(listOf(90, 95, 100), h.passes.items.map { it.tempoPercent })
        assertEquals(100, h.run.tempoPercent.value)
        h.results.stop(); h.feedback.stop(); h.passes.stop()
    }
}
