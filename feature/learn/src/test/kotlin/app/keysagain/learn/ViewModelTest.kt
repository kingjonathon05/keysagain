package app.keysagain.learn

import androidx.lifecycle.SavedStateHandle
import app.keysagain.learn.common.LearnRoutes
import app.keysagain.learn.home.HomeViewModel
import app.keysagain.learn.music.ExerciseParams
import app.keysagain.learn.practice.Phase
import app.keysagain.learn.practice.PracticeMode
import app.keysagain.learn.studio.StudioViewModel
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Piece
import app.keysagain.model.PlanBlock
import app.keysagain.model.PlanBlockKind
import app.keysagain.model.ReviewItem
import app.keysagain.model.ReviewKind
import app.keysagain.model.ScoreSource
import app.keysagain.model.SessionMode
import app.keysagain.testing.FakeKeyboard
import app.keysagain.testing.PerformanceFactory
import app.keysagain.testing.TestScores
import app.keysagain.ui.Routes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelTest {
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.env(pieces: List<Pair<Piece, app.keysagain.model.Score>> = emptyList()): TestEnv {
        val d = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(d)
        return TestEnv(testScheduler, d, pieces)
    }

    @Test fun homeBuildsPlanAndResolvesBlocks() = runTest {
        val piece = Piece("ode", "Ode to Joy", source = ScoreSource.BUILT_IN)
        val e = env(listOf(piece to TestScores.odeToJoy))
        e.reviews.upsert(ReviewItem("r1", ReviewKind.PIECE, "ode", "Ode", dueEpochDay = 0))
        val vm = HomeViewModel(e.services)
        backgroundScope.launch { vm.state.collect {} }
        testScheduler.advanceUntilIdle()
        val st = vm.state.value
        assertNotNull(st.plan)
        assertEquals(5, st.items.size)
        assertEquals(1, st.reviewsDue)
        assertTrue(vm.routeFor(PlanBlock(PlanBlockKind.PIECE, 5, "x", ref = "ode")).startsWith("${Routes.STUDIO}?pieceId=ode"))
        assertEquals(Routes.SIGHT_READING, vm.routeFor(PlanBlock(PlanBlockKind.READING, 3, "x")))
        assertTrue(vm.routeFor(PlanBlock(PlanBlockKind.REVIEW, 2, "x", ref = "r1")).contains("mode=REVIEW"))
        assertEquals(Routes.REPERTOIRE, vm.routeFor(PlanBlock(PlanBlockKind.REVIEW, 2, "x")))
        assertEquals("${Routes.GYM}?category=fivefinger", vm.routeFor(PlanBlock(PlanBlockKind.WARM_UP, 2, "x")))
        vm.toggleDone(st.items.first())
        testScheduler.advanceUntilIdle()
        assertTrue(vm.state.value.items.first().done)
    }

    @Test fun firstRunGoesToConnectThenPlacement() = runTest {
        val e = env()
        val vm = HomeViewModel(e.services)
        vm.checkOnboarding(); testScheduler.advanceUntilIdle()
        assertEquals(Routes.CONNECT, vm.navigate.value)
        vm.onNavigated()
        vm.checkOnboarding(); testScheduler.advanceUntilIdle()
        assertEquals(Routes.PLACEMENT, vm.navigate.value)
        vm.onNavigated()
        vm.checkOnboarding(); testScheduler.advanceUntilIdle()
        assertEquals(null, vm.navigate.value) // no nagging loop
    }

    @Test fun studioRecordsScoresAndSavesATake() = runTest {
        val e = env()
        val spec = ExerciseSpec("scale-c", ExerciseParams.SCALE, mapOf(ExerciseParams.KEY to "0M", ExerciseParams.HANDS to "RIGHT", ExerciseParams.BPM to "100", ExerciseParams.SUBDIVISION to "1"))
        val handle = SavedStateHandle(mapOf(
            LearnRoutes.ARG_EXERCISE to LearnRoutes.json.encodeToString(ExerciseSpec.serializer(), spec),
            LearnRoutes.ARG_MODE to LearnRoutes.MODE_FLOW,
        ))
        val vm = StudioViewModel(e.services, handle)
        testScheduler.advanceUntilIdle()
        val score = assertNotNull(vm.state.value.score).let { vm.state.value.score!! }
        assertEquals(PracticeMode.FLOW, vm.state.value.settings.mode)
        vm.start()
        // Count-in: one bar of 4/4 at 100 bpm.
        val start = e.clock.nanoTime() + 2_400_000_000L
        backgroundScope.launch {
            for (ev in PerformanceFactory.perform(score, start)) {
                val wait = (ev.timeNanos - e.clock.nanoTime()) / 1_000_000
                if (wait > 0) delay(wait)
                e.keyboard.emit(FakeKeyboard.restamp(ev, e.clock.nanoTime()))
            }
        }
        testScheduler.advanceTimeBy(30_000)
        assertEquals(Phase.DONE, vm.live.value.phase)
        val take = assertNotNull(vm.state.value.lastTake).let { vm.state.value.lastTake!! }
        assertTrue(take.saved)
        assertEquals(1.0, take.summary.accuracy, 1e-9)
        val session = e.sessions.sessions.value.single()
        assertEquals(SessionMode.PRACTICE_FLOW, session.mode)
        assertEquals(score.notes.size, e.sessions.notes(session.id).size)
        val rec = assertNotNull(e.sessions.recording(session.id)).let { e.sessions.recording(session.id)!! }
        assertEquals(score.notes.size, e.recordings.files[rec.midiPath]!!.events.count { it.isNoteOn })
        // Playback reloads the stored take with its heatmap.
        vm.openPlayback(session.id); testScheduler.advanceUntilIdle()
        assertEquals(score.notes.size, vm.state.value.playback!!.notes.size)
        vm.closePlayback()
    }

    @Test fun studioWithoutArgumentsAsksForAPiece() = runTest {
        val e = env()
        val vm = StudioViewModel(e.services, SavedStateHandle())
        testScheduler.advanceUntilIdle()
        assertEquals(null, vm.state.value.score)
        assertEquals(null, vm.state.value.error)
        assertTrue(!vm.state.value.loading)
    }

    @Test fun studioLoopPickingAndSettings() = runTest {
        val piece = Piece("ode", "Ode to Joy", source = ScoreSource.BUILT_IN)
        val e = env(listOf(piece to TestScores.odeToJoy))
        val vm = StudioViewModel(e.services, SavedStateHandle(mapOf(LearnRoutes.ARG_PIECE to "ode", LearnRoutes.ARG_MODE to LearnRoutes.MODE_DUET)))
        testScheduler.advanceUntilIdle()
        assertTrue(vm.state.value.settings.duet)
        assertEquals(app.keysagain.model.HandsSetting.RIGHT, vm.state.value.settings.hands)
        vm.onMeasureTap(2); vm.onMeasureTap(1)
        assertEquals(1, vm.state.value.settings.loopA); assertEquals(2, vm.state.value.settings.loopB)
        vm.onMeasureTap(3)
        assertEquals(null, vm.state.value.settings.loopA)
        vm.update { it.copy(tempoPercent = 500) }
        assertEquals(150, vm.state.value.settings.tempoPercent)
    }
}
