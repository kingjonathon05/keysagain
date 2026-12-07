package app.keysagain.midi.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.Usb
import androidx.compose.ui.graphics.vector.ImageVector
import app.keysagain.model.ConnectionType
import app.keysagain.model.NoteEvent
import app.keysagain.model.Pitch

internal fun ConnectionType.label(): String = when (this) {
    ConnectionType.USB_MIDI -> "USB"
    ConnectionType.USB_HOST_DRIVER -> "USB"
    ConnectionType.BLUETOOTH_MIDI -> "Bluetooth"
    ConnectionType.MICROPHONE -> "Microphone"
    ConnectionType.FAKE -> "Demo"
}

/** Plain sentence for the status line: "Connected by USB", "Listening through the microphone". */
internal fun ConnectionType.howConnected(): String = when (this) {
    ConnectionType.USB_MIDI, ConnectionType.USB_HOST_DRIVER -> "Connected by USB"
    ConnectionType.BLUETOOTH_MIDI -> "Connected over Bluetooth"
    ConnectionType.MICROPHONE -> "Listening through the microphone"
    ConnectionType.FAKE -> "Demo mode"
}

internal fun ConnectionType.icon(): ImageVector = when (this) {
    ConnectionType.USB_MIDI, ConnectionType.USB_HOST_DRIVER -> Icons.Filled.Usb
    ConnectionType.BLUETOOTH_MIDI -> Icons.Filled.Bluetooth
    ConnectionType.MICROPHONE -> Icons.Filled.Mic
    ConnectionType.FAKE -> Icons.Filled.Piano
}

internal val PianoIcon get() = Icons.Filled.Piano

internal fun describe(e: NoteEvent): String = when (e) {
    is NoteEvent.NoteOn -> "${Pitch.name(e.note)} on  vel ${e.velocity}"
    is NoteEvent.NoteOff -> "${Pitch.name(e.note)} off"
    is NoteEvent.Control -> when {
        e.isSustain -> "Sustain ${if (e.isDown) "down" else "up"}"
        e.isSoft -> "Soft pedal ${if (e.isDown) "down" else "up"}"
        else -> "CC ${e.controller} = ${e.value}"
    }
    is NoteEvent.PitchBend -> "Pitch bend ${e.value}"
}
