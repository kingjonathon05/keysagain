package app.keysagain.model

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * FROZEN CONTRACT — the live note stream.
 *
 * USB-MIDI, Bluetooth MIDI, the microphone and the fake replay keyboard all emit [NoteEvent]s.
 * Timestamps are monotonic nanoseconds (System.nanoTime() clock) already corrected by the active
 * keyboard profile's latency offset, so consumers can compare them directly with playback clocks.
 */
@Serializable
sealed interface NoteEvent {
    val timeNanos: Long

    /** [note] is a MIDI note number 0..127 (60 = middle C). [velocity] is 1..127, already mapped through the profile's velocity curve. */
    @Serializable
    data class NoteOn(val note: Int, val velocity: Int, override val timeNanos: Long) : NoteEvent

    @Serializable
    data class NoteOff(val note: Int, override val timeNanos: Long) : NoteEvent

    /** Pedals and other controllers. [value] 0..127. */
    @Serializable
    data class Control(val controller: Int, val value: Int, override val timeNanos: Long) : NoteEvent {
        val isSustain get() = controller == CC_SUSTAIN
        val isSoft get() = controller == CC_SOFT
        val isDown get() = value >= 64
    }

    /** [value] -8192..8191, 0 = centre. */
    @Serializable
    data class PitchBend(val value: Int, override val timeNanos: Long) : NoteEvent

    companion object {
        const val CC_SUSTAIN = 64
        const val CC_SOSTENUTO = 66
        const val CC_SOFT = 67
    }
}

@Serializable
enum class ConnectionType { USB_MIDI, USB_HOST_DRIVER, BLUETOOTH_MIDI, MICROPHONE, FAKE }

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data class Connecting(val type: ConnectionType, val deviceName: String) : ConnectionState
    data class Connected(val type: ConnectionType, val deviceName: String, val canSendMidi: Boolean) : ConnectionState
    data class Failed(val type: ConnectionType, val message: String) : ConnectionState
}

/** A source of live notes. Implemented by :core:midi (USB, host driver, BLE, mic) and :core:testing (FakeKeyboard). */
interface NoteInput {
    /** Hot stream; never completes. Emission must not block (use a buffered SharedFlow). */
    val events: Flow<NoteEvent>
    val connection: StateFlow<ConnectionState>
    /** Notes currently held down (MIDI numbers), for chord identification and UI highlighting. */
    val heldNotes: StateFlow<Set<Int>>
}

/** MIDI out to the keyboard (accompaniment, demo, voice switch, key lights). A no-op implementation is fine when unsupported. */
interface NoteOutput {
    val isAvailable: StateFlow<Boolean>
    fun noteOn(note: Int, velocity: Int, channel: Int = 0)
    fun noteOff(note: Int, channel: Int = 0)
    fun programChange(program: Int, channel: Int = 0)
    fun control(controller: Int, value: Int, channel: Int = 0)
    fun allNotesOff()
}

/** On-device synth + metronome (Oboe, :core:audio). Used when the keyboard can't play the app's sound, and for the metronome click. */
interface Synth {
    fun noteOn(note: Int, velocity: Int, channel: Int = 0)
    fun noteOff(note: Int, channel: Int = 0)
    fun allNotesOff()
    fun setProgram(program: Int, channel: Int = 0)
    /** Schedules the metronome. [bpm] in quarter notes; null stops it. */
    fun metronome(settings: MetronomeSettings?)
    /** Measured output latency in ms, reported by the audio stream. */
    val outputLatencyMs: StateFlow<Double>
}

@Serializable
data class MetronomeSettings(
    val bpm: Double,
    val beatsPerBar: Int = 4,
    val subdivision: Int = 1,
    val swing: Double = 0.0,          // 0 = straight, 0.33 = triplet swing
    val accents: List<Boolean> = listOf(true),
    val countInBars: Int = 0,
    val volume: Float = 0.8f,
)
