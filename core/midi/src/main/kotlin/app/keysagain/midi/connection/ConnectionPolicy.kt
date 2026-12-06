package app.keysagain.midi.connection

import app.keysagain.model.ConnectionType

/**
 * Which input to use. Auto-detect prefers USB-MIDI (Android MIDI API) > the built-in USB host driver >
 * Bluetooth LE MIDI > microphone. The fake keyboard is never chosen automatically. A pinned (user-chosen) input
 * wins while it is available; a working connection is kept unless something strictly better appears.
 */
object ConnectionPolicy {
    fun priority(type: ConnectionType): Int = when (type) {
        ConnectionType.USB_MIDI -> 0
        ConnectionType.USB_HOST_DRIVER -> 1
        ConnectionType.BLUETOOTH_MIDI -> 2
        ConnectionType.MICROPHONE -> 3
        ConnectionType.FAKE -> 4
    }

    fun choose(
        candidates: List<InputCandidate>,
        pinnedId: String?,
        currentId: String?,
        micAllowed: Boolean,
        failedIds: Set<String> = emptySet(),
    ): InputCandidate? {
        val usable = candidates.filter { it.available && it.id !in failedIds }
        if (pinnedId != null) usable.firstOrNull { it.id == pinnedId }?.let { return it }
        val auto = usable.filter {
            when (it.type) {
                ConnectionType.FAKE -> false
                ConnectionType.MICROPHONE -> micAllowed
                else -> true
            }
        }
        val best = auto.minByOrNull { priority(it.type) } ?: return null
        val current = auto.firstOrNull { it.id == currentId }
        // Stability: don't hop between two equally good devices.
        return if (current != null && priority(current.type) <= priority(best.type)) current else best
    }
}
