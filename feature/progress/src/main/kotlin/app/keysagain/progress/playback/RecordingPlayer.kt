package app.keysagain.progress.playback

import app.keysagain.data.files.RecordingFiles
import app.keysagain.model.NoteEvent
import app.keysagain.model.NoteOutput
import app.keysagain.model.Recording
import app.keysagain.model.Synth
import app.keysagain.model.midi.SmfFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Optional
import javax.inject.Inject

/** Where playback is heard. */
enum class PlaybackSink { KEYBOARD, PHONE_SYNTH, NONE }

sealed interface PlaybackState {
    data object Idle : PlaybackState
    data class Playing(val sessionId: String, val positionMs: Long, val durationMs: Long, val sink: PlaybackSink) : PlaybackState
    data class Error(val sessionId: String, val message: String) : PlaybackState
}

/**
 * Plays a recorded take (a MIDI file) back through the keyboard's own speakers via [NoteOutput] when MIDI
 * out is available, otherwise through the on-device [Synth] when one is bound. Events are flattened into
 * primitive arrays once, so the playback loop doesn't allocate per note.
 */
class RecordingPlayer @Inject constructor(
    private val output: NoteOutput,
    private val synth: Optional<Synth>,
    private val files: RecordingFiles,
) {
    private val _state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    val state: StateFlow<PlaybackState> = _state.asStateFlow()
    private var job: Job? = null

    fun sink(): PlaybackSink = when {
        output.isAvailable.value -> PlaybackSink.KEYBOARD
        synth.isPresent -> PlaybackSink.PHONE_SYNTH
        else -> PlaybackSink.NONE
    }

    fun play(scope: CoroutineScope, recording: Recording) {
        stop()
        job = scope.launch {
            val smf = files.readMidi(recording)
            if (smf == null) { _state.value = PlaybackState.Error(recording.sessionId, "Recording file is missing"); return@launch }
            val sink = sink()
            if (sink == PlaybackSink.NONE) { _state.value = PlaybackState.Error(recording.sessionId, "No keyboard or synth to play through"); return@launch }
            val track = withContext(Dispatchers.Default) { Track.from(smf) }
            try {
                withContext(Dispatchers.Default) { run(recording.sessionId, track, sink) }
            } finally {
                silence(sink)
                _state.value = PlaybackState.Idle
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private suspend fun run(sessionId: String, t: Track, sink: PlaybackSink) {
        val start = System.nanoTime()
        var lastReport = -1L
        _state.value = PlaybackState.Playing(sessionId, 0, t.durationMs, sink)
        for (i in 0 until t.size) {
            val due = start + t.timeNanos[i]
            val waitMs = (due - System.nanoTime()) / 1_000_000
            if (waitMs > 0) delay(waitMs)
            send(sink, t.kind[i], t.a[i], t.b[i])
            val pos = (System.nanoTime() - start) / 1_000_000
            if (pos - lastReport >= 200) { lastReport = pos; _state.value = PlaybackState.Playing(sessionId, pos, t.durationMs, sink) }
        }
        delay(300) // let the last notes ring
    }

    private fun send(sink: PlaybackSink, kind: Int, a: Int, b: Int) {
        when (sink) {
            PlaybackSink.KEYBOARD -> when (kind) {
                ON -> output.noteOn(a, b)
                OFF -> output.noteOff(a)
                CC -> output.control(a, b)
            }
            PlaybackSink.PHONE_SYNTH -> {
                val s = synth.get()
                when (kind) {
                    ON -> s.noteOn(a, b)
                    OFF -> s.noteOff(a)
                    CC -> Unit // the synth handles sustain internally via its own pedal state; skip controllers
                }
            }
            PlaybackSink.NONE -> Unit
        }
    }

    private fun silence(sink: PlaybackSink) {
        runCatching {
            when (sink) {
                PlaybackSink.KEYBOARD -> { output.control(NoteEvent.CC_SUSTAIN, 0); output.allNotesOff() }
                PlaybackSink.PHONE_SYNTH -> synth.get().allNotesOff()
                PlaybackSink.NONE -> Unit
            }
        }
    }

    /** Flattened, time-ordered events. */
    internal class Track(val size: Int, val timeNanos: LongArray, val kind: IntArray, val a: IntArray, val b: IntArray) {
        val durationMs: Long get() = if (size == 0) 0 else timeNanos[size - 1] / 1_000_000

        companion object {
            fun from(smf: SmfFile): Track {
                val events = smf.toNoteEvents(0)
                val n = events.count { it !is NoteEvent.PitchBend }
                val t = LongArray(n); val k = IntArray(n); val a = IntArray(n); val b = IntArray(n)
                var i = 0
                for (e in events) {
                    when (e) {
                        is NoteEvent.NoteOn -> { k[i] = ON; a[i] = e.note; b[i] = e.velocity }
                        is NoteEvent.NoteOff -> { k[i] = OFF; a[i] = e.note }
                        is NoteEvent.Control -> { k[i] = CC; a[i] = e.controller; b[i] = e.value }
                        is NoteEvent.PitchBend -> continue
                    }
                    t[i] = e.timeNanos; i++
                }
                return Track(n, t, k, a, b)
            }
        }
    }

    private companion object {
        const val ON = 0
        const val OFF = 1
        const val CC = 2
    }
}
