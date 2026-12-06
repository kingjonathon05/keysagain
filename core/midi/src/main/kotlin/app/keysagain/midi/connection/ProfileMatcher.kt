package app.keysagain.midi.connection

import app.keysagain.model.ConnectionState
import app.keysagain.model.ConnectionType
import app.keysagain.model.KeyboardProfile

/** Finds the keyboard profile that applies to a connection. */
object ProfileMatcher {
    fun idFor(type: ConnectionType, deviceName: String): String =
        "kb-" + type.name.lowercase() + "-" + deviceName.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "device" }

    /**
     * Connected: the profile saved for this exact keyboard, else the user's active profile if it was made for
     * the same kind of connection. A mic offset must never be applied to a USB keyboard and vice versa.
     * Disconnected: the user's active profile.
     */
    fun match(conn: ConnectionState, activeId: String?, list: List<KeyboardProfile>): KeyboardProfile? {
        if (conn !is ConnectionState.Connected) return list.find { it.id == activeId }
        return list.find { it.id == idFor(conn.type, conn.deviceName) }
            ?: list.find { it.name == conn.deviceName && it.connectionType == conn.type }
            ?: list.find { it.id == activeId && it.connectionType == conn.type }
    }
}
