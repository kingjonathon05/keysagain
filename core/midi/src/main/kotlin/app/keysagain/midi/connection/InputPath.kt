package app.keysagain.midi.connection

import app.keysagain.model.ConnectionType
import java.io.Closeable

/** An open input (and possibly output) connection. Implementations push incoming data into the pipeline. */
interface InputPath : Closeable {
    val candidateId: String
    val type: ConnectionType
    val name: String
    val canSendMidi: Boolean

    /** Sends one channel-voice message to the keyboard. Must not block for long; ignored when [canSendMidi] is false. */
    fun send(status: Int, data1: Int, data2: Int)

    /** Called if the path dies on its own (unplugged, Bluetooth dropped). Set by the connection manager. */
    var onLost: (() -> Unit)?
}
