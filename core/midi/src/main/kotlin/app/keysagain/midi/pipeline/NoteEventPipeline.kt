package app.keysagain.midi.pipeline

import app.keysagain.midi.parse.MidiMessageSink
import app.keysagain.model.KeyboardProfile
import app.keysagain.model.NoteEvent
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The one merged [NoteEvent] stream. Every input path (USB-MIDI, USB host driver, BLE, mic, fake) feeds raw
 * messages here; this applies the active [KeyboardProfile] (latency offset subtracted from the raw
 * System.nanoTime() timestamp, velocity mapped through the curve), tracks held notes and emits without
 * blocking. Thread safe: input threads may call concurrently (emission is serialised by a lock that is never
 * held while suspending).
 */
class NoteEventPipeline : MidiMessageSink {
    private val _events = MutableSharedFlow<NoteEvent>(extraBufferCapacity = 2048, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<NoteEvent> = _events.asSharedFlow()

    private val _held = MutableStateFlow<Set<Int>>(HeldNoteSet.EMPTY)
    val heldNotes: StateFlow<Set<Int>> = _held.asStateFlow()

    private val lock = Any()
    private var held = HeldNoteSet.EMPTY

    @Volatile private var latencyNanos = 0L
    @Volatile private var curve: IntArray? = null
    @Volatile var profile: KeyboardProfile? = null
        private set

    /** While true, events pass through uncorrected (raw timestamps and velocities) for calibration. */
    @Volatile var calibrationBypass: Boolean = false

    /** Only events on this MIDI channel (0..15) are used; -1 accepts every channel (the default). */
    @Volatile var channelFilter: Int = -1

    /** Counters for the connection screen. */
    @Volatile var eventCount = 0L
        private set

    fun setProfile(p: KeyboardProfile?) {
        profile = p
        latencyNanos = ((p?.latencyOffsetMs ?: 0.0) * 1_000_000.0).toLong()
        curve = p?.velocityCurve?.takeIf { it.size == 128 }?.toIntArray()
    }

    fun correctTime(rawNanos: Long): Long = if (calibrationBypass) rawNanos else rawNanos - latencyNanos

    fun mapVelocity(raw: Int): Int {
        val r = raw.coerceIn(1, 127)
        val c = curve
        return if (calibrationBypass || c == null) r else c[r].coerceIn(1, 127)
    }

    override fun onMessage(status: Int, data1: Int, data2: Int, timeNanos: Long) {
        val filter = channelFilter
        if (filter >= 0 && (status and 0x0F) != filter) return
        val t = correctTime(timeNanos)
        when (status and 0xF0) {
            0x90 -> if (data2 == 0) noteOff(data1, t) else noteOn(data1, mapVelocity(data2), t)
            0x80 -> noteOff(data1, t)
            0xB0 -> emit(NoteEvent.Control(data1, data2, t))
            0xE0 -> emit(NoteEvent.PitchBend(((data2 shl 7) or data1) - 8192, t))
            else -> Unit  // program change, aftertouch: not part of the note stream
        }
    }

    /** For sources that already produce [NoteEvent]s with raw timestamps (microphone, fake keyboard). */
    fun onRawNoteEvent(event: NoteEvent) {
        when (event) {
            is NoteEvent.NoteOn -> if (event.velocity == 0) noteOff(event.note, correctTime(event.timeNanos)) else noteOn(event.note, mapVelocity(event.velocity), correctTime(event.timeNanos))
            is NoteEvent.NoteOff -> noteOff(event.note, correctTime(event.timeNanos))
            is NoteEvent.Control -> emit(NoteEvent.Control(event.controller, event.value, correctTime(event.timeNanos)))
            is NoteEvent.PitchBend -> emit(NoteEvent.PitchBend(event.value, correctTime(event.timeNanos)))
        }
    }

    private fun noteOn(note: Int, velocity: Int, t: Long) {
        synchronized(lock) {
            held = held.plus(note)
            _held.value = held
            emitLocked(NoteEvent.NoteOn(note, velocity, t))
        }
    }

    private fun noteOff(note: Int, t: Long) {
        synchronized(lock) {
            if (!held.contains(note)) return  // ignore stray offs (e.g. keys held before connecting)
            held = held.minus(note)
            _held.value = held
            emitLocked(NoteEvent.NoteOff(note, t))
        }
    }

    private fun emit(e: NoteEvent) = synchronized(lock) { emitLocked(e) }

    private fun emitLocked(e: NoteEvent) {
        eventCount++
        _events.tryEmit(e)
    }

    /** Releases every held note (e.g. the device was unplugged mid-chord) so nothing stays stuck. */
    fun releaseAll(timeNanos: Long) {
        synchronized(lock) {
            val notes = held.toList()
            if (notes.isEmpty()) return
            held = HeldNoteSet.EMPTY
            _held.value = held
            for (n in notes) emitLocked(NoteEvent.NoteOff(n, timeNanos))
        }
    }
}
