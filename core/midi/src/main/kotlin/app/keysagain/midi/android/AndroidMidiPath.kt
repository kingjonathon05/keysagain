package app.keysagain.midi.android

import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Handler
import android.util.Log
import app.keysagain.midi.connection.InputPath
import app.keysagain.midi.parse.MidiByteParser
import app.keysagain.midi.parse.MidiMessageSink
import app.keysagain.model.ConnectionType
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * A keyboard reached through Android's MIDI service: class-compliant USB-MIDI, or a Bluetooth LE MIDI device
 * opened with MidiManager.openBluetoothDevice. Listens on every output port (keyboard -> app) and sends on the
 * first input port (app -> keyboard).
 */
class AndroidMidiPath private constructor(
    override val candidateId: String,
    override val type: ConnectionType,
    override val name: String,
    private val device: MidiDevice,
    private val outputPorts: List<MidiOutputPort>,
    private val receivers: List<MidiReceiver>,
    private val inputPort: MidiInputPort?,
) : InputPath {
    override val canSendMidi: Boolean = inputPort != null
    override var onLost: (() -> Unit)? = null
    private val sendBuffer = ByteArray(3)

    override fun send(status: Int, data1: Int, data2: Int) {
        val port = inputPort ?: return
        val len = if ((status and 0xF0) == 0xC0 || (status and 0xF0) == 0xD0) 2 else 3
        synchronized(sendBuffer) {
            sendBuffer[0] = status.toByte()
            sendBuffer[1] = data1.toByte()
            sendBuffer[2] = data2.toByte()
            try {
                port.send(sendBuffer, 0, len)
            } catch (e: Exception) {
                Log.w(TAG, "MIDI send failed: ${e.message}")
            }
        }
    }

    override fun close() {
        outputPorts.forEachIndexed { i, p -> runCatching { p.disconnect(receivers[i]) }; runCatching { p.close() } }
        runCatching { inputPort?.close() }
        runCatching { device.close() }
    }

    /** Parses one port's byte stream into the pipeline. */
    private class PortReceiver(sink: MidiMessageSink) : MidiReceiver() {
        private val parser = MidiByteParser(sink)
        override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
            // MidiManager timestamps are System.nanoTime() based; 0 means "now".
            parser.feed(msg, offset, count, if (timestamp > 0) timestamp else System.nanoTime())
        }
    }

    companion object {
        private const val TAG = "KeysMidi"

        fun typeOf(info: MidiDeviceInfo): ConnectionType? = when (info.type) {
            MidiDeviceInfo.TYPE_USB -> ConnectionType.USB_MIDI
            MidiDeviceInfo.TYPE_BLUETOOTH -> ConnectionType.BLUETOOTH_MIDI
            else -> null  // virtual devices (other apps) are not keyboards
        }

        fun displayName(info: MidiDeviceInfo): String {
            val p = info.properties
            val product = p.getString(MidiDeviceInfo.PROPERTY_PRODUCT)
            val name = p.getString(MidiDeviceInfo.PROPERTY_NAME)
            val maker = p.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER)
            return when {
                !name.isNullOrBlank() -> name
                !product.isNullOrBlank() && !maker.isNullOrBlank() -> "$maker $product"
                !product.isNullOrBlank() -> product
                else -> "MIDI device ${info.id}"
            }
        }

        /** Stable across reconnects (MidiDeviceInfo ids are not). */
        fun candidateId(info: MidiDeviceInfo): String {
            val p = info.properties
            val serial = p.getString(MidiDeviceInfo.PROPERTY_SERIAL_NUMBER).orEmpty()
            val bt = if (info.type == MidiDeviceInfo.TYPE_BLUETOOTH) {
                @Suppress("DEPRECATION")
                (p.getParcelable(MidiDeviceInfo.PROPERTY_BLUETOOTH_DEVICE) as? android.bluetooth.BluetoothDevice)?.address
            } else null
            return if (bt != null) "ble:$bt" else "midi:${displayName(info)}:$serial"
        }

        suspend fun openDevice(manager: MidiManager, info: MidiDeviceInfo, handler: Handler): MidiDevice? =
            suspendCancellableCoroutine { cont ->
                manager.openDevice(info, { dev -> if (cont.isActive) cont.resume(dev) else dev?.close() }, handler)
            }

        suspend fun openBluetooth(manager: MidiManager, device: android.bluetooth.BluetoothDevice, handler: Handler): MidiDevice? =
            suspendCancellableCoroutine { cont ->
                manager.openBluetoothDevice(device, { dev -> if (cont.isActive) cont.resume(dev) else dev?.close() }, handler)
            }

        /** Wraps an opened device: connects every output port to the pipeline and opens the first input port. */
        fun attach(device: MidiDevice, candidateId: String, type: ConnectionType, sink: MidiMessageSink): AndroidMidiPath {
            val info = device.info
            val ports = ArrayList<MidiOutputPort>()
            val receivers = ArrayList<MidiReceiver>()
            for (i in 0 until info.outputPortCount) {
                val port = device.openOutputPort(i) ?: continue
                val r = PortReceiver(sink)
                port.connect(r)
                ports += port
                receivers += r
            }
            if (ports.isEmpty()) {
                device.close()
                error("${displayName(info)} has no MIDI output (keyboard to phone) port, or it is in use by another app")
            }
            val input = if (info.inputPortCount > 0) device.openInputPort(0) else null
            return AndroidMidiPath(candidateId, type, displayName(info), device, ports, receivers, input)
        }
    }
}
