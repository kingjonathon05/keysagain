package app.keysagain.midi.connection

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import app.keysagain.midi.android.AndroidMidiPath
import app.keysagain.midi.android.BleMidiScanner
import app.keysagain.midi.android.UsbHostMidiPath
import app.keysagain.midi.android.UsbMidiInterfaces
import app.keysagain.midi.fake.FakeKeyboardPath
import app.keysagain.midi.mic.BasicPitchModel
import app.keysagain.midi.mic.MicInputPath
import app.keysagain.midi.mic.MicMode
import app.keysagain.midi.pipeline.NoteEventPipeline
import app.keysagain.model.ConnectionState
import app.keysagain.model.ConnectionType
import app.keysagain.model.KeyboardProfile
import app.keysagain.model.NoteEvent
import app.keysagain.model.NoteInput
import app.keysagain.model.NoteOutput
import app.keysagain.model.ProfileRepository
import app.keysagain.model.Synth
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The app's [NoteInput] and [NoteOutput]. Watches every way a keyboard can reach the phone, auto-connects to
 * the best one (USB-MIDI > USB host driver > Bluetooth LE MIDI > microphone), lets the user pin a choice, and
 * funnels everything through one [NoteEventPipeline] corrected by the matching [KeyboardProfile].
 */
@Singleton
class ConnectionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profiles: ProfileRepository,
    private val synth: Synth,
) : NoteInput, NoteOutput {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val serial = Dispatchers.IO.limitedParallelism(1)
    /** Connect/disconnect/refresh never interleave, even across suspension points (opening a device). */
    private val lock = Mutex()
    private val handlerThread = HandlerThread("keys-midi").apply { start() }
    private val handler = Handler(handlerThread.looper)

    val pipeline = NoteEventPipeline()
    override val events: Flow<NoteEvent> = pipeline.events
    override val heldNotes: StateFlow<Set<Int>> = pipeline.heldNotes

    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    override val connection: StateFlow<ConnectionState> = _connection.asStateFlow()
    private val _canSend = MutableStateFlow(false)
    override val isAvailable: StateFlow<Boolean> = _canSend.asStateFlow()

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val midiManager: MidiManager? =
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_MIDI)) context.getSystemService(MidiManager::class.java) else null
    private val usbManager: UsbManager? = context.getSystemService(UsbManager::class.java)
    val ble = BleMidiScanner(context)

    private val _candidates = MutableStateFlow<List<InputCandidate>>(emptyList())
    val candidates: StateFlow<List<InputCandidate>> = _candidates.asStateFlow()
    private val _active = MutableStateFlow<ActivePath?>(null)
    val active: StateFlow<ActivePath?> = _active.asStateFlow()
    private val _pinned = MutableStateFlow(prefs.getString(KEY_PINNED, null))
    val pinned: StateFlow<String?> = _pinned.asStateFlow()
    private val _micAuto = MutableStateFlow(prefs.getBoolean(KEY_MIC_AUTO, true))
    val micAutoFallback: StateFlow<Boolean> = _micAuto.asStateFlow()
    private val _micMode = MutableStateFlow(runCatching { MicMode.valueOf(prefs.getString(KEY_MIC_MODE, null) ?: "") }.getOrDefault(MicMode.AUTO))
    val micMode: StateFlow<MicMode> = _micMode.asStateFlow()
    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()
    private val _fake = MutableStateFlow<FakeKeyboardPath?>(null)
    /** The demo keyboard while it is the active input (for replay controls and on-screen keys). */
    val fakeKeyboard: StateFlow<FakeKeyboardPath?> = _fake.asStateFlow()

    /** The keyboard profile applied to the live stream: the one saved for the connected keyboard, if any. */
    val activeProfile: StateFlow<KeyboardProfile?> = combine(_connection, profiles.profile, profiles.keyboardProfiles) { conn, user, list ->
        ProfileMatcher.match(conn, user.activeKeyboardProfileId, list)
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

    @Volatile private var path: InputPath? = null
    private val failedAt = HashMap<String, Long>()
    private val usbFirstSeen = HashMap<String, Long>()
    private val midiInfos = HashMap<String, MidiDeviceInfo>()
    private val usbDevices = HashMap<String, UsbDevice>()
    private var pendingUsbPermission: CompletableDeferred<Boolean>? = null
    private val sentNotes = Array(16) { BooleanArray(128) }

    init {
        scope.launch { activeProfile.collect { pipeline.setProfile(it) } }
        scope.launch {
            // When a keyboard with a saved profile connects, make that profile active (KeyNav uses its key range).
            activeProfile.collect { p ->
                if (p != null && _connection.value is ConnectionState.Connected) profiles.update { u -> if (u.activeKeyboardProfileId == p.id) u else u.copy(activeKeyboardProfileId = p.id) }
            }
        }
        registerMidiCallback()
        registerUsbReceiver()
        scope.launch { ble.found.collect { requestRefresh() } }
        requestRefresh()
        // Auto-detect Bluetooth keyboards at start when allowed and nothing is plugged in.
        scope.launch {
            delay(1_500)
            if (path == null && ble.hasScanPermission() && ble.isEnabled) ble.start()
        }
    }

    // ---------------- Public controls ----------------

    /** Pin an input (null = automatic). */
    fun select(candidateId: String?) {
        _pinned.value = candidateId
        prefs.edit().putString(KEY_PINNED, candidateId).apply()
        candidateId?.let { synchronized(failedAt) { failedAt.remove(it) } }
        requestRefresh()
    }

    fun setMicAutoFallback(enabled: Boolean) {
        _micAuto.value = enabled
        prefs.edit().putBoolean(KEY_MIC_AUTO, enabled).apply()
        requestRefresh()
    }

    fun setMicMode(mode: MicMode) {
        _micMode.value = mode
        prefs.edit().putString(KEY_MIC_MODE, mode.name).apply()
        if (path?.type == ConnectionType.MICROPHONE) reconnect()
    }

    /** Drops and re-establishes the current connection (and forgets recent failures). */
    fun reconnect() {
        scope.launch(serial) {
            lock.withLock {
                synchronized(failedAt) { failedAt.clear() }
                disconnectLocked()
                refreshLocked()
            }
        }
    }

    fun startBluetoothScan() = ble.start()

    /** Calibration reads raw timestamps and velocities. */
    fun setCalibrationMode(enabled: Boolean) { pipeline.calibrationBypass = enabled }

    /** Called when the app is launched by plugging in a USB device (permission is already granted then). */
    fun onUsbDeviceAttached(device: UsbDevice) {
        synchronized(usbFirstSeen) { usbFirstSeen.putIfAbsent(device.deviceName, System.nanoTime()) }
        requestRefresh()
        handler.postDelayed({ requestRefresh() }, UsbFallbackPolicy.GRACE_NANOS / 1_000_000 + 200)
    }

    fun requestRefresh() {
        scope.launch(serial) { lock.withLock { refreshLocked() } }
    }

    // ---------------- NoteOutput ----------------

    override fun noteOn(note: Int, velocity: Int, channel: Int) {
        val p = path ?: return
        if (!p.canSendMidi || note !in 0..127) return
        val ch = channel and 15
        synchronized(sentNotes) { sentNotes[ch][note] = true }
        p.send(0x90 or ch, note, velocity.coerceIn(1, 127))
    }

    override fun noteOff(note: Int, channel: Int) {
        val p = path ?: return
        if (!p.canSendMidi || note !in 0..127) return
        val ch = channel and 15
        synchronized(sentNotes) { sentNotes[ch][note] = false }
        p.send(0x80 or ch, note, 0)
    }

    override fun programChange(program: Int, channel: Int) {
        val p = path ?: return
        if (p.canSendMidi) p.send(0xC0 or (channel and 15), program and 0x7F, 0)
    }

    override fun control(controller: Int, value: Int, channel: Int) {
        val p = path ?: return
        if (p.canSendMidi) p.send(0xB0 or (channel and 15), controller and 0x7F, value.coerceIn(0, 127))
    }

    override fun allNotesOff() {
        val p = path ?: return
        if (!p.canSendMidi) return
        synchronized(sentNotes) {
            for (ch in 0 until 16) {
                val notes = sentNotes[ch]
                for (n in 0 until 128) if (notes[n]) { p.send(0x80 or ch, n, 0); notes[n] = false }
            }
        }
        // Some keyboards ignore CC123; explicit note-offs above cover them. Release the pedal too.
        for (ch in 0 until 16) {
            p.send(0xB0 or ch, NoteEvent.CC_SUSTAIN, 0)
            p.send(0xB0 or ch, 123, 0)
        }
    }

    // ---------------- Discovery ----------------

    private fun registerMidiCallback() {
        val mm = midiManager ?: return
        val cb = object : MidiManager.DeviceCallback() {
            override fun onDeviceAdded(device: MidiDeviceInfo) = requestRefresh()
            override fun onDeviceRemoved(device: MidiDeviceInfo) = requestRefresh()
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            mm.registerDeviceCallback(MidiManager.TRANSPORT_MIDI_BYTE_STREAM, Executor { handler.post(it) }, cb)
        } else {
            @Suppress("DEPRECATION")
            mm.registerDeviceCallback(cb, handler)
        }
    }

    private fun midiDevices(): List<MidiDeviceInfo> {
        val mm = midiManager ?: return emptyList()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            mm.getDevicesForTransport(MidiManager.TRANSPORT_MIDI_BYTE_STREAM).toList()
        } else {
            @Suppress("DEPRECATION")
            mm.devices.toList()
        }
    }

    private fun registerUsbReceiver() {
        if (usbManager == null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.action) {
                    UsbManager.ACTION_USB_DEVICE_ATTACHED -> usbDevice(intent)?.let { onUsbDeviceAttached(it) }
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        usbDevice(intent)?.let { d -> synchronized(usbFirstSeen) { usbFirstSeen.remove(d.deviceName) } }
                        requestRefresh()
                    }
                    ACTION_USB_PERMISSION -> pendingUsbPermission?.complete(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                }
            }
        }
        val system = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        val own = IntentFilter(ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, system, Context.RECEIVER_EXPORTED)
            context.registerReceiver(receiver, own, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, system)
            context.registerReceiver(receiver, own)
        }
    }

    @Suppress("DEPRECATION")
    private fun usbDevice(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)

    private fun micGranted() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun hasMic() = context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)

    private fun buildCandidates(): List<InputCandidate> {
        val now = System.nanoTime()
        val list = ArrayList<InputCandidate>()
        midiInfos.clear()
        usbDevices.clear()
        val listedUsb = HashSet<String>()
        val listedBle = HashSet<String>()
        for (info in midiDevices()) {
            val type = AndroidMidiPath.typeOf(info) ?: continue
            if (info.outputPortCount == 0) continue  // can't hear a device with no keyboard->phone port
            val id = AndroidMidiPath.candidateId(info)
            midiInfos[id] = info
            if (type == ConnectionType.USB_MIDI) {
                @Suppress("DEPRECATION")
                (info.properties.getParcelable(MidiDeviceInfo.PROPERTY_USB_DEVICE) as? UsbDevice)?.let { listedUsb += it.deviceName }
            } else {
                listedBle += id
            }
            list += InputCandidate(id, type, AndroidMidiPath.displayName(info), detail = if (type == ConnectionType.USB_MIDI) "USB-MIDI (Android MIDI)" else "Bluetooth MIDI (paired)")
        }

        usbManager?.deviceList?.values?.forEach { dev ->
            val summary = UsbMidiInterfaces.summary(dev)
            if (!UsbFallbackPolicy.looksLikeMidi(summary)) return@forEach
            val first = synchronized(usbFirstSeen) { usbFirstSeen.getOrPut(dev.deviceName) { now } }
            if (dev.deviceName in listedUsb) return@forEach
            val ready = UsbFallbackPolicy.shouldUseHostDriver(summary, listedUsb, first, now)
            if (!ready) {
                // Give Android's MIDI service its grace period, then look again.
                handler.postDelayed({ requestRefresh() }, (UsbFallbackPolicy.GRACE_NANOS - (now - first)) / 1_000_000 + 100)
            }
            val id = UsbMidiInterfaces.candidateId(dev)
            usbDevices[id] = dev
            list += InputCandidate(
                id, ConnectionType.USB_HOST_DRIVER, UsbMidiInterfaces.displayName(dev),
                detail = if (ready) "Built-in USB driver" else "Waiting for Android MIDI…",
                available = ready,
                needsPermission = usbManager.hasPermission(dev).not(),
            )
        }

        val bleOk = ble.hasConnectPermission() && ble.isEnabled
        for (f in ble.found.value.values) {
            val id = "ble:${f.address}"
            if (id in listedBle) continue
            list += InputCandidate(id, ConnectionType.BLUETOOTH_MIDI, f.name, detail = "Bluetooth LE MIDI", available = bleOk, needsPermission = !ble.hasConnectPermission())
        }
        val lastBle = prefs.getString(KEY_LAST_BLE, null)
        if (lastBle != null && list.none { it.id == "ble:$lastBle" }) {
            list += InputCandidate("ble:$lastBle", ConnectionType.BLUETOOTH_MIDI, prefs.getString(KEY_LAST_BLE_NAME, null) ?: "Bluetooth keyboard", detail = "Last used", available = bleOk, needsPermission = !ble.hasConnectPermission())
        }

        if (hasMic()) {
            val granted = micGranted()
            list += InputCandidate(MicInputPath.ID, ConnectionType.MICROPHONE, "Microphone", detail = "Listens to any piano", available = granted, needsPermission = !granted)
        }
        list += InputCandidate(FakeKeyboardPath.ID, ConnectionType.FAKE, "Fake keyboard (demo)", detail = "Replays a performance; no hardware needed")
        return list.sortedBy { ConnectionPolicy.priority(it.type) }
    }

    private suspend fun refreshLocked() {
        val cands = buildCandidates()
        _candidates.value = cands
        val current = path
        // The device behind the current path vanished (unplugged): drop it.
        if (current != null && cands.none { it.id == current.candidateId }) disconnectLocked()

        val now = System.nanoTime()
        val failed = synchronized(failedAt) {
            failedAt.entries.removeAll { now - it.value > cooldownFor(it.key) }
            failedAt.keys.toSet()
        }
        val choice = ConnectionPolicy.choose(cands, _pinned.value, path?.candidateId, _micAuto.value && micGranted(), failed)
        if (choice == null) {
            if (path != null) disconnectLocked()
            return
        }
        if (choice.id == path?.candidateId) return
        connectLocked(choice)
    }

    private fun cooldownFor(id: String) = if (id.startsWith("ble:")) 60_000_000_000L else 10_000_000_000L

    private suspend fun connectLocked(c: InputCandidate) {
        disconnectLocked()
        _connection.value = ConnectionState.Connecting(c.type, c.name)
        val opened = try {
            open(c)
        } catch (e: Throwable) {
            Log.w(TAG, "Connecting to ${c.name} failed", e)
            null.also { _lastError.value = e.message ?: "Could not connect to ${c.name}" }
        }
        if (opened == null) {
            synchronized(failedAt) { failedAt[c.id] = System.nanoTime() }
            _connection.value = ConnectionState.Failed(c.type, _lastError.value ?: "Could not connect to ${c.name}")
            // Try the next best input.
            scope.launch(serial) { delay(300); lock.withLock { refreshLocked() } }
            return
        }
        _lastError.value = null
        path = opened
        opened.onLost = {
            scope.launch(serial) {
                lock.withLock {
                    if (path === opened) {
                        synchronized(failedAt) { failedAt[opened.candidateId] = System.nanoTime() }
                        disconnectLocked()
                        refreshLocked()
                    }
                }
            }
        }
        if (opened is FakeKeyboardPath) _fake.value = opened
        if (opened.type == ConnectionType.BLUETOOTH_MIDI && opened.candidateId.startsWith("ble:")) {
            prefs.edit().putString(KEY_LAST_BLE, opened.candidateId.removePrefix("ble:")).putString(KEY_LAST_BLE_NAME, opened.name).apply()
        }
        _active.value = ActivePath(opened.candidateId, opened.type, opened.name, opened.canSendMidi, pinned = _pinned.value == opened.candidateId)
        _canSend.value = opened.canSendMidi
        _connection.value = ConnectionState.Connected(opened.type, opened.name, opened.canSendMidi)
        Log.i(TAG, "Connected: ${opened.type} ${opened.name} (${if (_pinned.value == opened.candidateId) "pinned" else "auto"})")
    }

    private fun disconnectLocked() {
        val p = path ?: return
        Log.i(TAG, "Disconnecting ${p.type} ${p.name}")
        path = null
        _fake.value = null
        _canSend.value = false
        _active.value = null
        runCatching { p.close() }
        pipeline.releaseAll(System.nanoTime())
        synchronized(sentNotes) { sentNotes.forEach { it.fill(false) } }
        _connection.value = ConnectionState.Disconnected
    }

    private suspend fun open(c: InputCandidate): InputPath? {
        val mm = midiManager
        return when (c.type) {
            ConnectionType.USB_MIDI, ConnectionType.BLUETOOTH_MIDI -> {
                mm ?: error("This device has no MIDI support")
                val info = midiInfos[c.id]
                val device = if (info != null) {
                    withTimeoutOrNull(OPEN_TIMEOUT_MS) { AndroidMidiPath.openDevice(mm, info, handler) }
                } else {
                    check(ble.hasConnectPermission()) { "Bluetooth permission needed" }
                    ble.stop()
                    val remote = ble.remoteDevice(c.id.removePrefix("ble:")) ?: error("Bluetooth device not found")
                    withTimeoutOrNull(BLE_OPEN_TIMEOUT_MS) { AndroidMidiPath.openBluetooth(mm, remote, handler) }
                } ?: error("${c.name} did not respond")
                AndroidMidiPath.attach(device, c.id, c.type, pipeline)
            }
            ConnectionType.USB_HOST_DRIVER -> {
                val um = usbManager ?: error("USB host not supported")
                val dev = usbDevices[c.id] ?: error("${c.name} is no longer attached")
                if (!um.hasPermission(dev) && !requestUsbPermission(um, dev)) error("USB permission denied for ${c.name}")
                UsbHostMidiPath.open(um, dev, pipeline)
            }
            ConnectionType.MICROPHONE -> MicInputPath(context, pipeline, _micMode.value) { BasicPitchModel.load(context) }.also { it.start() }
            ConnectionType.FAKE -> FakeKeyboardPath(scope, pipeline, synth)
        }
    }

    private suspend fun requestUsbPermission(um: UsbManager, dev: UsbDevice): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pendingUsbPermission = deferred
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(context, 0, Intent(ACTION_USB_PERMISSION).setPackage(context.packageName), flags)
        um.requestPermission(dev, pi)
        return withTimeoutOrNull(60_000) { deferred.await() } ?: false
    }

    companion object {
        private const val TAG = "KeysConnection"
        private const val PREFS = "keysagain_input"
        private const val KEY_PINNED = "pinned"
        private const val KEY_MIC_AUTO = "mic_auto"
        private const val KEY_MIC_MODE = "mic_mode"
        private const val KEY_LAST_BLE = "last_ble"
        private const val KEY_LAST_BLE_NAME = "last_ble_name"
        private const val OPEN_TIMEOUT_MS = 5_000L
        private const val BLE_OPEN_TIMEOUT_MS = 20_000L
        const val ACTION_USB_PERMISSION = "app.keysagain.midi.USB_PERMISSION"
    }
}
