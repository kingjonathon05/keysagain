package app.keysagain

import app.keysagain.model.NoteEvent
import app.keysagain.ui.KeyNav
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KeyNavMapperTest {
    private val lowC = 36 // default profile 36..96
    private val ms = 1_000_000L

    private fun run(script: suspend (MutableSharedFlow<NoteEvent>, (Long) -> Unit) -> Unit): List<KeyNav> {
        val out = mutableListOf<KeyNav>()
        runTest {
            val events = MutableSharedFlow<NoteEvent>()
            val job = launch { KeyNavMapper.navIntents(events) { null }.collect { out += it } }
            runCurrent()
            script(events) { advanceTimeBy(it); runCurrent() }
            job.cancel()
        }
        return out
    }

    @Test fun deliberateHoldOfLowestCIsBack() {
        val out = run { e, wait ->
            e.emit(NoteEvent.NoteOn(lowC, 80, 0)); wait(KeyNavMapper.HOLD_MS + 10)
            e.emit(NoteEvent.NoteOff(lowC, 600 * ms))
        }
        assertEquals(listOf(KeyNav.Back), out)
    }

    @Test fun quickTapIsJustANote() {
        val out = run { e, wait ->
            e.emit(NoteEvent.NoteOn(lowC, 80, 0)); wait(100)
            e.emit(NoteEvent.NoteOff(lowC, 100 * ms)); wait(KeyNavMapper.HOLD_MS)
        }
        assertEquals(listOf(KeyNav.Key(lowC, 80)), out)
    }

    @Test fun lowCInsideAChordOrRightAfterPlayingNeverNavigates() {
        val out = run { e, wait ->
            e.emit(NoteEvent.NoteOn(60, 70, 0))
            e.emit(NoteEvent.NoteOn(lowC, 70, 5 * ms)); wait(KeyNavMapper.HOLD_MS + 10)
            e.emit(NoteEvent.NoteOff(60, 600 * ms)); e.emit(NoteEvent.NoteOff(lowC, 600 * ms))
            // Held long and alone, but only 0.3 s after other playing.
            e.emit(NoteEvent.NoteOn(lowC, 70, 900 * ms)); wait(KeyNavMapper.HOLD_MS + 10)
        }
        assertEquals(listOf(KeyNav.Key(60, 70), KeyNav.Key(lowC, 70), KeyNav.Key(lowC, 70)).take(2), out.take(2))
        assert(KeyNav.Back !in out)
    }

    @Test fun anotherKeyDuringTheHoldCancelsIt() {
        val out = run { e, wait ->
            e.emit(NoteEvent.NoteOn(lowC, 80, 0)); wait(200)
            e.emit(NoteEvent.NoteOn(64, 80, 200 * ms)); wait(KeyNavMapper.HOLD_MS)
        }
        assertEquals(listOf(KeyNav.Key(lowC, 80), KeyNav.Key(64, 80)), out)
    }

    @Test fun highestCHeldIsConfirm() {
        val out = run { e, wait -> e.emit(NoteEvent.NoteOn(96, 80, 0)); wait(KeyNavMapper.HOLD_MS + 10) }
        assertEquals(listOf(KeyNav.Confirm), out)
    }
}
