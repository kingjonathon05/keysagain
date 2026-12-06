/*
 * Copyright (C) K.Shoji (USB-MIDI-Driver, https://github.com/kshoji/USB-MIDI-Driver)
 * Copyright (C) 2026 Keys Again contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Reader and writer threads ported to Kotlin from jp.kshoji.driver.midi.device.MidiInputDevice (WaiterThread)
 * and MidiOutputDevice (the queued bulk-transfer writer). Changes: allocation-free packet queue, timestamps
 * on the System.nanoTime() clock, detach detection.
 */
package app.keysagain.midi.android

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Process
import android.util.Log
import app.keysagain.midi.connection.InputPath
import app.keysagain.midi.parse.MidiMessageSink
import app.keysagain.midi.parse.UsbMidiPacketParser
import app.keysagain.model.ConnectionType
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The built-in USB host driver: talks USB-MIDI event packets straight to the keyboard over bulk transfers,
 * for keyboards Android's MIDI service does not list (some older Yamaha models).
 */
class UsbHostMidiPath private constructor(
    private val device: UsbDevice,
    private val connection: UsbDeviceConnection,
    private val endpoints: UsbMidiInterfaces.Endpoints,
    private val sink: MidiMessageSink,
) : InputPath {
    override val candidateId: String = UsbMidiInterfaces.candidateId(device)
    override val type = ConnectionType.USB_HOST_DRIVER
    override val name: String = UsbMidiInterfaces.displayName(device)
    override val canSendMidi: Boolean = endpoints.outEndpoint != null
    override var onLost: (() -> Unit)? = null

    @Volatile private var running = true
    private val reader = Thread(::readLoop, "keys-usb-in")
    private val writer: Thread? = if (canSendMidi) Thread(::writeLoop, "keys-usb-out") else null

    // Outgoing packet ring (packed USB-MIDI packets), guarded by [lock].
    private val lock = ReentrantLock()
    private val hasData = lock.newCondition()
    private val queue = IntArray(QUEUE_SIZE)
    private var head = 0
    private var tail = 0

    private fun startThreads() {
        reader.start()
        writer?.start()
    }

    override fun send(status: Int, data1: Int, data2: Int) {
        if (!canSendMidi) return
        val packet = UsbMidiPacketParser.packet(0, status, data1, data2)
        lock.withLock {
            if (head - tail >= QUEUE_SIZE) tail++  // full: drop the oldest rather than block the caller
            queue[head and (QUEUE_SIZE - 1)] = packet
            head++
            hasData.signal()
        }
    }

    private fun readLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val ep = endpoints.inEndpoint
        val size = maxOf(ep.maxPacketSize, 4)
        val buffer = ByteArray(size)
        val parser = UsbMidiPacketParser(sink)
        var failures = 0
        while (running) {
            val n = try {
                connection.bulkTransfer(ep, buffer, size, READ_TIMEOUT_MS)
            } catch (e: Exception) {
                -1
            }
            if (n > 0) {
                failures = 0
                parser.feed(buffer, n, System.nanoTime())
            } else if (n < 0) {
                // Timeouts also return -1 on many devices; only a long run of errors with no data means "gone".
                failures++
                if (failures > MAX_SILENT_FAILURES && !isStillAttached()) {
                    if (running) {
                        running = false
                        onLost?.invoke()
                    }
                    break
                }
            }
        }
    }

    private fun writeLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val ep = endpoints.outEndpoint ?: return
        val max = maxOf(4, ep.maxPacketSize / 4 * 4)
        val buffer = ByteArray(max)
        while (running) {
            var len = 0
            lock.withLock {
                while (running && head == tail) hasData.await()
                while (tail < head && len + 4 <= max) {
                    UsbMidiPacketParser.writePacket(queue[tail and (QUEUE_SIZE - 1)], buffer, len)
                    tail++
                    len += 4
                }
            }
            if (len > 0) {
                val written = try { connection.bulkTransfer(ep, buffer, len, WRITE_TIMEOUT_MS) } catch (e: Exception) { -1 }
                if (written < 0) Log.w(TAG, "USB MIDI write failed")
            }
        }
    }

    @Volatile var manager: UsbManager? = null
    private fun isStillAttached(): Boolean = manager?.deviceList?.values?.any { it.deviceName == device.deviceName } ?: true

    override fun close() {
        running = false
        lock.withLock { hasData.signalAll() }
        reader.join(READ_TIMEOUT_MS + 200L)
        writer?.join(200)
        runCatching { connection.releaseInterface(endpoints.inInterface) }
        endpoints.outInterface?.takeIf { it != endpoints.inInterface }?.let { runCatching { connection.releaseInterface(it) } }
        connection.close()
    }

    companion object {
        private const val TAG = "KeysUsbHost"
        private const val QUEUE_SIZE = 1024
        private const val READ_TIMEOUT_MS = 250
        private const val WRITE_TIMEOUT_MS = 50
        private const val MAX_SILENT_FAILURES = 40

        /** Opens and claims the device. Requires USB permission for [device]. */
        fun open(manager: UsbManager, device: UsbDevice, sink: MidiMessageSink): UsbHostMidiPath {
            val endpoints = UsbMidiInterfaces.find(device) ?: error("${UsbMidiInterfaces.displayName(device)} has no MIDI endpoints")
            val conn = manager.openDevice(device) ?: error("Could not open ${UsbMidiInterfaces.displayName(device)} (permission?)")
            if (!conn.claimInterface(endpoints.inInterface, true)) {
                conn.close()
                error("Another driver is using ${UsbMidiInterfaces.displayName(device)}")
            }
            endpoints.outInterface?.takeIf { it != endpoints.inInterface }?.let { conn.claimInterface(it, true) }
            return UsbHostMidiPath(device, conn, endpoints, sink).also {
                it.manager = manager
                it.startThreads()
            }
        }
    }
}
