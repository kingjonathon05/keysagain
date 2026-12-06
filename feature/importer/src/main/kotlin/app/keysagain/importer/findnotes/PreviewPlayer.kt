package app.keysagain.importer.findnotes

import app.keysagain.model.NoteOutput
import app.keysagain.model.Synth
import app.keysagain.model.midi.SmfFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** One scheduled preview event, [atMs] from the start. */
data class PreviewNote(val atMs: Long, val note: Int, val velocity: Int, val on: Boolean)

/**
 * Plays the first [PREVIEW_MS] of a file: through the keyboard's speakers (NoteOutput) when it can make sound,
 * else through the phone's Synth. Notes are scheduled on a coroutine from the SmfFile; [stop] silences at once.
 */
class PreviewPlayer @Inject constructor(private val synth: Synth, private val output: NoteOutput) {
    private var job: Job? = null
    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    /** System.nanoTime() when playback started (for the falling-notes position), or null. */
    @Volatile var startedAtNanos: Long? = null
        private set

    val throughKeyboard: Boolean get() = output.isAvailable.value

    fun elapsedMs(): Long = startedAtNanos?.let { (System.nanoTime() - it) / 1_000_000 } ?: 0L

    fun play(scope: CoroutineScope, smf: SmfFile, limitMs: Long = PREVIEW_MS) {
        stop()
        val events = schedule(smf, limitMs)
        val viaKeyboard = output.isAvailable.value
        _playing.value = true
        job = scope.launch {
            val t0 = System.nanoTime()
            startedAtNanos = t0
            try {
                if (viaKeyboard) output.programChange(0) else synth.setProgram(0)
                for (e in events) {
                    val wait = e.atMs - (System.nanoTime() - t0) / 1_000_000
                    if (wait > 0) delay(wait)
                    if (viaKeyboard) { if (e.on) output.noteOn(e.note, e.velocity) else output.noteOff(e.note) }
                    else { if (e.on) synth.noteOn(e.note, e.velocity) else synth.noteOff(e.note) }
                }
                delay(300)
            } finally {
                silence(viaKeyboard)
                startedAtNanos = null
                _playing.value = false
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        if (_playing.value) { silence(true); silence(false) }
        _playing.value = false
        startedAtNanos = null
    }

    private fun silence(viaKeyboard: Boolean) = runCatching { if (viaKeyboard) output.allNotesOff() else synth.allNotesOff() }

    companion object {
        const val PREVIEW_MS = 30_000L

        /** Note events of [smf] (all on channel 0, drums dropped) up to [limitMs], with every note released by the limit. */
        fun schedule(smf: SmfFile, limitMs: Long): List<PreviewNote> {
            val map = smf.tempoMap
            val out = ArrayList<PreviewNote>()
            val held = HashMap<Int, Int>()
            for (e in smf.events.sortedBy { it.tick }) {
                if (e.channel == 9 || !(e.isNoteOn || e.isNoteOff)) continue
                val ms = map.tickToMs(e.tick).toLong()
                if (e.isNoteOn) {
                    if (ms >= limitMs) continue
                    held[e.data1] = (held[e.data1] ?: 0) + 1
                    out += PreviewNote(ms, e.data1, e.data2.coerceIn(1, 127), true)
                } else {
                    val n = held[e.data1] ?: continue
                    if (n <= 1) held.remove(e.data1) else held[e.data1] = n - 1
                    out += PreviewNote(minOf(ms, limitMs), e.data1, 0, false)
                }
            }
            held.keys.forEach { out += PreviewNote(limitMs, it, 0, false) }
            return out.sortedWith(compareBy<PreviewNote> { it.atMs }.thenBy { it.on })
        }
    }
}
