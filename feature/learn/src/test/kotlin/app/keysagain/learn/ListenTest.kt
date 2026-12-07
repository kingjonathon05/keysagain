package app.keysagain.learn

import androidx.lifecycle.SavedStateHandle
import app.keysagain.learn.common.LearnRoutes
import app.keysagain.learn.practice.Phase
import app.keysagain.learn.studio.LISTEN_LEAD_IN_MS
import app.keysagain.learn.studio.ListenPlan
import app.keysagain.learn.studio.StudioViewModel
import app.keysagain.model.Hand
import app.keysagain.model.HandsSetting
import app.keysagain.model.Measure
import app.keysagain.model.Piece
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.ScoreSource
import app.keysagain.model.TimeSignature
import app.keysagain.testing.TestScores
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Listen mode: the studio plays the score (hands, loop, tempo applied) without scoring or recording.
 * Ode to Joy test score: 100 bpm, a quarter = 480 ticks = 600 ms, 4 bars; right hand 64 64 65 67 | 67 65 64 62 | ...,
 * left hand 48 ×4 | 43 ×4 | 48 ×4 | 43 ×3.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ListenTest {
    @After fun tearDown() = Dispatchers.resetMain()

    private val lead = LISTEN_LEAD_IN_MS.toLong()

    private fun TestScope.studio(mode: String? = null): Pair<TestEnv, StudioViewModel> {
        val d = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(d)
        val e = TestEnv(testScheduler, d, listOf(Piece("ode", "Ode to Joy", source = ScoreSource.BUILT_IN) to TestScores.odeToJoy))
        val args = buildMap<String, Any?> { put(LearnRoutes.ARG_PIECE, "ode"); if (mode != null) put(LearnRoutes.ARG_MODE, mode) }
        val vm = StudioViewModel(e.services, SavedStateHandle(args))
        testScheduler.runCurrent() // loads the score (no delays); a Listen route has started playing by now
        e.output.sent.clear()
        return e to vm
    }

    private fun TestScope.advance(ms: Long) { testScheduler.advanceTimeBy(ms); testScheduler.runCurrent() }

    private fun TestEnv.ons() = output.sent.filter { it.startsWith("on ") }.map { it.split(' ')[1].toInt() }

    // ---------- Plan ----------

    @Test fun planFiltersHandsAndLoopRange() {
        val ode = TestScores.odeToJoy
        val (start, end) = ListenPlan.range(ode, null, null)
        assertEquals(0L, start); assertEquals(4 * 4 * 480L, end)
        assertEquals(ode.notes.size, ListenPlan.notes(ode, HandsSetting.BOTH, start, end).size)
        val right = ListenPlan.notes(ode, HandsSetting.RIGHT, start, end)
        assertEquals(15, right.size); assertTrue(right.all { it.hand == Hand.RIGHT })
        assertTrue(ListenPlan.notes(ode, HandsSetting.LEFT, start, end).all { it.pitch == 48 || it.pitch == 43 })
        // Loop bars 2–3 (indexes 1..2).
        val (a, b) = ListenPlan.range(ode, 1, 2)
        assertEquals(1920L, a); assertEquals(5760L, b)
        val looped = ListenPlan.notes(ode, HandsSetting.RIGHT, a, b)
        assertEquals(listOf(67, 65, 64, 62, 60, 60, 62, 64), looped.map { it.pitch })
        assertEquals(80, looped.first().velocity)
    }

    @Test fun planMergesTiesAndClipsToRange() {
        val m = (0 until 2).map { Measure(it, it + 1, it * 1920L, 1920L, TimeSignature(4, 4)) }
        val score = Score("t", "t", notes = listOf(
            ScoreNote(0, 60, 960, 960, Hand.RIGHT, measureIndex = 0),
            ScoreNote(1, 60, 1920, 960, Hand.RIGHT, measureIndex = 1, tiedFromPrevious = true),
            ScoreNote(2, 62, 2880, 1920, Hand.RIGHT, measureIndex = 1),
        ), measures = m)
        val all = ListenPlan.notes(score, HandsSetting.BOTH, 0, 3840)
        assertEquals(2, all.size)
        assertEquals(960L to 2880L, all[0].startTick to all[0].endTick)
        assertEquals(3840L, all[1].endTick) // clipped to the end of the range
        // A range starting on the tied continuation strikes it (otherwise a loop from there would open on silence)...
        assertEquals(listOf(60, 62), ListenPlan.notes(score, HandsSetting.BOTH, 1920, 3840).map { it.pitch })
        // ...but one starting after it doesn't.
        assertEquals(listOf(62), ListenPlan.notes(score, HandsSetting.BOTH, 2000, 3840).map { it.pitch })
    }

    // ---------- View model ----------

    @Test fun listenPlaysTheScoreWithoutScoringOrRecording() = runTest {
        val (e, vm) = studio()
        vm.startListening()
        val l = assertNotNull(vm.state.value.listen).let { vm.state.value.listen!! }
        assertTrue(l.playing); assertEquals(30, l.noteCount)
        advance(lead - 100)
        assertTrue("nothing during the lead-in", e.ons().isEmpty())
        assertTrue(vm.listenPositionTick() < 0)
        advance(100)
        assertEquals(setOf(64, 48), e.ons().toSet())
        assertEquals(setOf(64, 48), vm.listenSounding.value)
        advance(300)
        assertEquals(240L, vm.listenPositionTick())
        // Run to the end: 16 beats × 600 ms.
        advance(16 * 600L)
        assertEquals(30, e.ons().size)
        val done = vm.state.value.listen!!
        assertFalse(done.playing); assertTrue(done.finished)
        assertTrue(vm.listenSounding.value.isEmpty())
        // Never a take: nothing judged, saved or recorded.
        assertEquals(Phase.IDLE, vm.live.value.phase)
        assertNull(vm.state.value.lastTake)
        assertTrue(e.sessions.sessions.value.isEmpty())
        assertTrue(e.recordings.files.isEmpty())
    }

    @Test fun pauseHoldsThePositionAndResumeContinues() = runTest {
        val (e, vm) = studio()
        vm.update { it.copy(hands = HandsSetting.RIGHT) }
        vm.startListening()
        advance(lead + 700) // second note (tick 480) has started
        assertEquals(listOf(64, 64), e.ons())
        vm.toggleListen()
        assertFalse(vm.state.value.listen!!.playing)
        assertTrue("pausing silences", vm.listenSounding.value.isEmpty())
        val at = vm.listenPositionTick()
        assertEquals(560L, at)
        advance(5_000)
        assertEquals(at, vm.listenPositionTick())
        assertEquals(2, e.ons().size)
        vm.toggleListen()
        assertTrue(vm.state.value.listen!!.playing)
        testScheduler.runCurrent()
        assertEquals("the held note is re-struck on resume", listOf(64, 64, 64), e.ons())
        advance(500) // tick 960 is 400 ticks = 500 ms on
        assertEquals(65, e.ons().last())
    }

    @Test fun tempoScalesPlaybackAndCanChangeWhilePlaying() = runTest {
        val (e, vm) = studio()
        vm.update { it.copy(tempoPercent = 50, hands = HandsSetting.RIGHT) }
        vm.startListening()
        advance(lead) // the lead-in is in real time
        assertEquals(listOf(64), e.ons())
        advance(1100)
        assertEquals("half speed: the second quarter is 1200 ms later", 1, e.ons().size)
        advance(100)
        assertEquals(2, e.ons().size)
        vm.update { it.copy(tempoPercent = 100) }
        val pos = vm.listenPositionTick()
        assertEquals(480L, pos)
        advance(600)
        assertEquals(65, e.ons().last())
    }

    @Test fun handsSettingFiltersWhatIsPlayed() = runTest {
        val (e, vm) = studio()
        vm.update { it.copy(hands = HandsSetting.LEFT) }
        vm.startListening()
        assertEquals(15, vm.state.value.listen!!.noteCount)
        advance(lead + 16 * 600L)
        assertTrue(e.ons().isNotEmpty())
        assertTrue(e.ons().all { it == 48 || it == 43 })
        // Switching hands while listening re-plans in place.
        vm.restartListening()
        vm.update { it.copy(hands = HandsSetting.RIGHT) }
        assertEquals(15, vm.state.value.listen!!.noteCount)
        e.output.sent.clear()
        advance(lead + 600)
        assertTrue(e.ons().isNotEmpty() && e.ons().none { it == 48 || it == 43 })
    }

    @Test fun loopRepeatsTheSection() = runTest {
        val (e, vm) = studio()
        vm.setLoop(1, 1) // bar 2 only: 67 65 64 62 over 43
        vm.update { it.copy(hands = HandsSetting.RIGHT) }
        vm.startListening()
        val l = vm.state.value.listen!!
        assertTrue(l.looping); assertEquals(1920L, l.startTick); assertEquals(3840L, l.endTick)
        advance(lead + 2 * 2400L + 100)
        assertEquals(listOf(67, 65, 64, 62, 67, 65, 64, 62, 67), e.ons())
        assertTrue(vm.state.value.listen!!.playing)
        assertTrue(vm.listenPositionTick() in 1920L..2000L)
        vm.stopListening() // a loop never ends on its own
    }

    @Test fun stopReturnsToReadyAndSeekMoves() = runTest {
        val (e, vm) = studio()
        vm.startListening()
        vm.seekListenBars(2)
        assertEquals(3840L, vm.listenPositionTick())
        advance(50)
        assertTrue(e.ons().containsAll(listOf(60, 48)))
        vm.seekListen(480)
        advance(10)
        assertTrue(vm.listenPositionTick() in 480L..500L)
        vm.stopListening()
        assertNull(vm.state.value.listen)
        assertTrue(vm.listenSounding.value.isEmpty())
        val count = e.ons().size
        advance(10_000)
        assertEquals("nothing plays after stop", count, e.ons().size)
        // Starting a take from listen mode leaves it.
        vm.startListening()
        vm.start()
        assertNull(vm.state.value.listen)
        vm.stop()
    }

    @Test fun listenRouteOpensStraightIntoListenMode() = runTest {
        val (e, vm) = studio(LearnRoutes.MODE_LISTEN)
        assertTrue(vm.state.value.listen?.playing == true)
        advance(lead)
        assertTrue(e.ons().isNotEmpty())
        assertEquals("studio?pieceId=ode&mode=listen", LearnRoutes.listen("ode"))
        vm.stopListening()
    }
}
