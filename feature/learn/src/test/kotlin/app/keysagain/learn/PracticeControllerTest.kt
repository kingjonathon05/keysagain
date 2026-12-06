package app.keysagain.learn

import app.keysagain.learn.practice.MetronomeConfig
import app.keysagain.learn.studio.AutoSpeed
import app.keysagain.learn.practice.Phase
import app.keysagain.learn.practice.PracticeConfig
import app.keysagain.learn.practice.PracticeController
import app.keysagain.learn.practice.PracticeMode
import app.keysagain.learn.practice.SummaryMath
import app.keysagain.learn.practice.TakeResult
import app.keysagain.learn.practice.TickClock
import app.keysagain.model.HandsSetting
import app.keysagain.model.NoteEvent
import app.keysagain.model.Score
import app.keysagain.testing.FakeKeyboard
import app.keysagain.testing.PerformanceFactory
import app.keysagain.testing.TestScores
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PracticeControllerTest {
    private fun TestScope.controller(env: TestEnv, scope: CoroutineScope = backgroundScope) =
        PracticeController(env.keyboard, env.services.scoring, env.services.sound, env.clock::nanoTime, env.clock::epochMs, scope, StandardTestDispatcher(testScheduler))

    /** Replays a synthetic performance through the fake keyboard in virtual time. */
    private fun TestScope.perform(env: TestEnv, events: List<NoteEvent>) = backgroundScope.launch {
        for (e in events) {
            val wait = (e.timeNanos - env.clock.nanoTime()) / 1_000_000
            if (wait > 0) delay(wait)
            env.keyboard.emit(FakeKeyboard.restamp(e, env.clock.nanoTime()))
        }
    }

    @Test fun flowTakeScoresAPerfectPerformanceAndRecordsIt() = runTest {
        val env = TestEnv(testScheduler, StandardTestDispatcher(testScheduler))
        val score = TestScores.cMajorScale
        val c = controller(env)
        var take: TakeResult? = null
        c.onTakeComplete = { take = it }
        c.start(PracticeConfig(score, PracticeMode.FLOW, metronome = MetronomeConfig(countInBars = 1)), "t1")
        assertEquals(Phase.COUNT_IN, c.state.value.phase)
        // One bar of 4/4 at 100 bpm = 2400 ms count-in.
        val startNanos = 2_400_000_000L
        perform(env, PerformanceFactory.perform(score, startNanos))
        testScheduler.advanceTimeBy(60_000)
        val t = take!!
        assertEquals(1.0, t.summary.accuracy, 1e-9)
        assertEquals(score.notes.size * 2, t.events.size)
        assertTrue(t.overallScore > 95)
        assertTrue(env.synth!!.log.any { it.startsWith("metronome 100") })
        assertEquals(Phase.DONE, c.state.value.phase)
    }

    @Test fun positionFollowsTheClockInFlowMode() = runTest {
        val env = TestEnv(testScheduler, StandardTestDispatcher(testScheduler))
        val c = controller(env)
        val score = TestScores.cMajorScale
        c.start(PracticeConfig(score, PracticeMode.FLOW, metronome = MetronomeConfig(countInBars = 0)), "t2")
        // Without count-in there is a 2 s lead-in; position is negative until then.
        assertTrue(c.positionTick() < 0)
        testScheduler.advanceTimeBy(2_600)
        val expected = TickClock(score).msToTick(600.0)
        assertTrue("pos ${c.positionTick()} vs $expected", kotlin.math.abs(c.positionTick() - expected) <= 20)
        c.stop()
    }

    @Test fun loopPassesSpeedUpWhenClean() = runTest {
        val env = TestEnv(testScheduler, StandardTestDispatcher(testScheduler))
        val c = controller(env)
        val score = TestScores.cMajorScale
        val tempos = ArrayList<Int>()
        c.onPassComplete = { p -> tempos += p.tempoPercent; if (SummaryMath.isClean(p.summary, PracticeMode.WAIT)) AutoSpeed.next(p.tempoPercent, 5, 100) else null }
        c.start(PracticeConfig(score, PracticeMode.WAIT, tempoPercent = 80, loopStartTick = 0, loopEndTick = 1920, repeat = true), "loop")
        testScheduler.runCurrent() // let the controller subscribe to the keyboard
        // Play the first bar (C D E F) three times in wait mode.
        repeat(3) {
            for (p in listOf(60, 62, 64, 65)) { env.keyboard.press(p); testScheduler.advanceTimeBy(100); env.keyboard.release(p); testScheduler.advanceTimeBy(100) }
            testScheduler.advanceTimeBy(100)
        }
        assertEquals(listOf(80, 85, 90), tempos.take(3))
        c.stop()
        testScheduler.advanceTimeBy(1_000)
    }

    @Test fun duetPlaysTheOtherHand() = runTest {
        val env = TestEnv(testScheduler, StandardTestDispatcher(testScheduler), withSynth = false)
        val c = controller(env)
        val score: Score = TestScores.odeToJoy
        c.start(PracticeConfig(score, PracticeMode.FLOW, hands = HandsSetting.RIGHT, accompany = true, metronome = MetronomeConfig(enabled = false, countInBars = 0)), "duet")
        testScheduler.advanceTimeBy(5_000)
        assertTrue(env.output.sent.any { it.startsWith("on 48") && it.endsWith("ch1") })
        assertTrue(env.output.sent.none { it.startsWith("on 64") }) // the player's hand is not played
        c.stop()
        testScheduler.advanceTimeBy(1_000)
    }
}
