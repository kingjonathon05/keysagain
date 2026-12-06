package app.keysagain.midi.fake

import app.keysagain.midi.connection.InputPath
import app.keysagain.midi.pipeline.NoteEventPipeline
import app.keysagain.model.ConnectionType
import app.keysagain.model.NoteEvent
import app.keysagain.model.Synth
import app.keysagain.model.midi.SmfFile
import app.keysagain.testing.FakeKeyboard
import app.keysagain.testing.PerformanceFactory
import app.keysagain.testing.TestScores
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * "Fake keyboard (demo)": replays a recorded performance through :core:testing's [FakeKeyboard] so the app is
 * usable without hardware. On-screen keys can also play through it. Events go through the same pipeline as a
 * real keyboard (so held notes, KeyNav and scoring behave identically).
 */
class FakeKeyboardPath(
    private val scope: CoroutineScope,
    private val pipeline: NoteEventPipeline,
    /** A fake keyboard has no speaker: what it plays, and what the app sends to it, sounds on the phone's synth. */
    private val echo: Synth? = null,
) : InputPath {
    override val candidateId = ID
    override val type = ConnectionType.FAKE
    override val name = "Fake keyboard (demo)"
    override val canSendMidi = true
    override var onLost: (() -> Unit)? = null

    private val keyboard = FakeKeyboard()
    private val collector: Job = scope.launch {
        keyboard.events.collect { e ->
            pipeline.onRawNoteEvent(e)
            when (e) {
                is NoteEvent.NoteOn -> echo?.noteOn(e.note, e.velocity, ECHO_CHANNEL)
                is NoteEvent.NoteOff -> echo?.noteOff(e.note, ECHO_CHANNEL)
                else -> Unit
            }
        }
    }
    private var replayJob: Job? = null
    private val _playing = MutableStateFlow<String?>(null)
    /** Title of the performance being replayed, or null. */
    val playing: StateFlow<String?> = _playing.asStateFlow()

    /** MIDI the app "sent" to the fake keyboard (last 50 messages), for the connection screen. */
    val sentLog = ArrayDeque<String>()

    fun demos(): List<String> = DEMOS.keys.toList()

    fun replay(title: String = DEMOS.keys.first(), loop: Boolean = false) {
        stopReplay()
        val smf = DEMOS[title]?.invoke() ?: return
        _playing.value = title
        replayJob = scope.launch {
            do {
                keyboard.replay(this, smf).join()
            } while (loop && isActive)
            _playing.value = null
        }
    }

    fun stopReplay() {
        replayJob?.cancel()
        replayJob = null
        _playing.value = null
        // Release anything the replay left held.
        val now = System.nanoTime()
        for (n in keyboard.heldNotes.value) keyboard.release(n, now)
    }

    /** On-screen key press/release. */
    fun press(note: Int, velocity: Int = 90) = keyboard.press(note, velocity)
    fun release(note: Int) = keyboard.release(note)

    override fun send(status: Int, data1: Int, data2: Int) {
        val ch = status and 0x0F
        when (status and 0xF0) {
            0x90 -> if (data2 > 0) echo?.noteOn(data1, data2, ch) else echo?.noteOff(data1, ch)
            0x80 -> echo?.noteOff(data1, ch)
            0xC0 -> echo?.setProgram(data1, ch)
            0xB0 -> if (data1 == 123 || data1 == 120) echo?.allNotesOff()
        }
        synchronized(sentLog) {
            sentLog.addLast("%02X %d %d".format(status, data1, data2))
            while (sentLog.size > 50) sentLog.removeFirst()
        }
    }

    override fun close() {
        stopReplay()
        collector.cancel()
        echo?.allNotesOff()
    }

    companion object {
        const val ID = "fake"
        /** The demo player's own notes sound on a channel the app's accompaniment doesn't use. */
        const val ECHO_CHANNEL = 15

        private fun performance(score: app.keysagain.model.Score, mistakes: PerformanceFactory.Mistakes): SmfFile {
            val events: List<NoteEvent> = PerformanceFactory.perform(score, startNanos = 0, mistakes = mistakes, seed = 7)
            return SmfFile.fromNoteEvents(events)
        }

        /** Built-in demo performances, synthesised from :core:testing's test scores with a human touch. */
        val DEMOS: Map<String, () -> SmfFile> = linkedMapOf(
            "Ode to Joy (hands together)" to { performance(TestScores.odeToJoy, PerformanceFactory.Mistakes(timingJitterMs = 18.0, velocity = 78)) },
            "C major scale" to { performance(TestScores.cMajorScale, PerformanceFactory.Mistakes(timingJitterMs = 10.0, velocity = 70)) },
            "Ode to Joy (with mistakes)" to { performance(TestScores.odeToJoy, PerformanceFactory.Mistakes(timingJitterMs = 45.0, wrongNoteEvery = 7, skipEvery = 11, velocity = 85)) },
        )
    }
}
