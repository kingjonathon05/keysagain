package app.keysagain.testing

import app.keysagain.model.ConnectionState
import app.keysagain.model.ConnectionType
import app.keysagain.model.NoteEvent
import app.keysagain.model.NoteInput
import app.keysagain.model.NoteOutput
import app.keysagain.model.Score
import app.keysagain.model.midi.SmfFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * A fake keyboard that replays recorded MIDI performances (or synthetic ones) as a [NoteInput].
 * Use [press]/[release] for scripted tests, [replay] for real-time playback in the app's debug
 * "Fake keyboard" connection, or [eventsFor] to get timestamped events for deterministic tests.
 */
class FakeKeyboard(private val clock: () -> Long = System::nanoTime) : NoteInput {
    private val _events = MutableSharedFlow<NoteEvent>(extraBufferCapacity = 1024)
    override val events = _events.asSharedFlow()
    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Connected(ConnectionType.FAKE, "Fake keyboard", canSendMidi = true))
    override val connection: StateFlow<ConnectionState> = _connection.asStateFlow()
    private val _held = MutableStateFlow<Set<Int>>(emptySet())
    override val heldNotes: StateFlow<Set<Int>> = _held.asStateFlow()

    fun emit(event: NoteEvent) {
        when (event) {
            is NoteEvent.NoteOn -> _held.value = _held.value + event.note
            is NoteEvent.NoteOff -> _held.value = _held.value - event.note
            else -> Unit
        }
        _events.tryEmit(event)
    }

    fun press(note: Int, velocity: Int = 80, at: Long = clock()) = emit(NoteEvent.NoteOn(note, velocity, at))
    fun release(note: Int, at: Long = clock()) = emit(NoteEvent.NoteOff(note, at))
    fun setConnection(state: ConnectionState) { _connection.value = state }

    /** Replays [smf] in real time, re-stamping events against [clock]. */
    fun replay(scope: CoroutineScope, smf: SmfFile, speed: Double = 1.0): Job = scope.launch {
        val start = clock()
        val evs = smf.toNoteEvents(0, speed)
        for (e in evs) {
            val wait = (start + e.timeNanos - clock()) / 1_000_000
            if (wait > 0) delay(wait)
            emit(restamp(e, start + e.timeNanos))
        }
    }

    companion object {
        fun restamp(e: NoteEvent, t: Long): NoteEvent = when (e) {
            is NoteEvent.NoteOn -> e.copy(timeNanos = t)
            is NoteEvent.NoteOff -> e.copy(timeNanos = t)
            is NoteEvent.Control -> e.copy(timeNanos = t)
            is NoteEvent.PitchBend -> e.copy(timeNanos = t)
        }

        fun loadPerformance(name: String): SmfFile =
            SmfFile.parse(FakeKeyboard::class.java.getResourceAsStream("/performances/$name")!!.readBytes())
    }
}

/**
 * Builds synthetic performances of a [Score] for tests: perfect, sloppy (timing jitter), or with
 * specific mistakes. Deterministic for a given [seed].
 */
object PerformanceFactory {
    data class Mistakes(
        val timingJitterMs: Double = 0.0,
        val constantOffsetMs: Double = 0.0,
        val wrongNoteEvery: Int = 0,      // every Nth note is a semitone off (0 = never)
        val skipEvery: Int = 0,           // every Nth note is not played
        val velocity: Int = 80,
        val durationFactor: Double = 0.95,
    )

    fun perform(score: Score, startNanos: Long = 0, tempoPercent: Int = 100, mistakes: Mistakes = Mistakes(), seed: Long = 1): List<NoteEvent> {
        val rnd = Random(seed)
        val map = score.tempoMap
        val speed = tempoPercent / 100.0
        val out = ArrayList<NoteEvent>()
        score.notes.forEachIndexed { i, n ->
            val k = i + 1
            if (mistakes.skipEvery > 0 && k % mistakes.skipEvery == 0) return@forEachIndexed
            val pitch = if (mistakes.wrongNoteEvery > 0 && k % mistakes.wrongNoteEvery == 0) n.pitch + 1 else n.pitch
            val jitter = if (mistakes.timingJitterMs > 0) (rnd.nextDouble() * 2 - 1) * mistakes.timingJitterMs else 0.0
            val onMs = map.tickToMs(n.startTick) / speed + mistakes.constantOffsetMs + jitter
            val offMs = onMs + (map.tickToMs(n.endTick) - map.tickToMs(n.startTick)) / speed * mistakes.durationFactor
            out += NoteEvent.NoteOn(pitch, n.velocity ?: mistakes.velocity, startNanos + (onMs * 1e6).toLong())
            out += NoteEvent.NoteOff(pitch, startNanos + (offMs * 1e6).toLong())
        }
        return out.sortedBy { it.timeNanos }
    }
}

/** No-op MIDI out that records what was sent. */
class FakeNoteOutput : NoteOutput {
    val sent = mutableListOf<String>()
    override val isAvailable = MutableStateFlow(true)
    override fun noteOn(note: Int, velocity: Int, channel: Int) { sent += "on $note $velocity ch$channel" }
    override fun noteOff(note: Int, channel: Int) { sent += "off $note ch$channel" }
    override fun programChange(program: Int, channel: Int) { sent += "pc $program ch$channel" }
    override fun control(controller: Int, value: Int, channel: Int) { sent += "cc $controller $value ch$channel" }
    override fun allNotesOff() { sent += "all off" }
}
