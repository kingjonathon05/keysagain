package app.keysagain.midi.connection

import app.keysagain.model.ConnectionType

/** Something the app could connect to, shown on the connection screen. */
data class InputCandidate(
    /** Stable id: "midi:<name>", "usbhost:<vendor>:<product>:<name>", "ble:<address>", "mic", "fake". */
    val id: String,
    val type: ConnectionType,
    val name: String,
    val detail: String = "",
    /** Ready to connect now (permission granted, device present). */
    val available: Boolean = true,
    /** Present but blocked on a runtime permission the user must grant. */
    val needsPermission: Boolean = false,
)

/** What the connection screen shows about the live connection, beyond the contract's ConnectionState. */
data class ActivePath(
    val candidateId: String,
    val type: ConnectionType,
    val name: String,
    val canSendMidi: Boolean,
    /** True when the user picked this input rather than auto-detect. */
    val pinned: Boolean,
)
