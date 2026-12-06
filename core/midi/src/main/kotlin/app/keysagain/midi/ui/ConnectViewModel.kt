package app.keysagain.midi.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.keysagain.audio.AudioKeepAlive
import app.keysagain.midi.connection.ConnectionManager
import app.keysagain.midi.mic.MicMode
import app.keysagain.midi.service.BatteryOptimization
import app.keysagain.model.KeyboardProfile
import app.keysagain.model.ProfileRepository
import app.keysagain.model.Synth
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ConnectViewModel @Inject constructor(
    val connections: ConnectionManager,
    private val profiles: ProfileRepository,
    private val synth: Synth,
    private val audio: AudioKeepAlive,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val candidates = connections.candidates
    val active = connections.active
    val connection = connections.connection
    val pinned = connections.pinned
    val micAuto = connections.micAutoFallback
    val micMode = connections.micMode
    val lastError = connections.lastError
    val fake = connections.fakeKeyboard
    val held = connections.heldNotes
    val activeProfile = connections.activeProfile
    val scanning = connections.ble.scanning
    val audioInfo = audio.outputInfo
    val keyboardProfiles: StateFlow<List<KeyboardProfile>> = profiles.keyboardProfiles.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _recent = MutableStateFlow<List<String>>(emptyList())
    /** The last few events, newest first, for the "is it working?" view. */
    val recent: StateFlow<List<String>> = _recent.asStateFlow()

    private val _batteryExempt = MutableStateFlow(BatteryOptimization.isExempt(context))
    val batteryExempt: StateFlow<Boolean> = _batteryExempt.asStateFlow()

    init {
        viewModelScope.launch {
            val buffer = ArrayDeque<String>(RECENT)
            connections.events.collect { e ->
                buffer.addFirst(describe(e))
                while (buffer.size > RECENT) buffer.removeLast()
                _recent.value = buffer.toList()
            }
        }
        // Opening the screen counts as "looking for a keyboard": scan for Bluetooth keyboards if allowed.
        if (connections.ble.hasScanPermission()) connections.startBluetoothScan()
        audio.warmUp()
    }

    fun refreshSystemState() {
        _batteryExempt.value = BatteryOptimization.isExempt(context)
        connections.requestRefresh()
    }

    fun select(id: String?) = connections.select(id)
    fun setMicAuto(on: Boolean) = connections.setMicAutoFallback(on)
    fun setMicMode(mode: MicMode) = connections.setMicMode(mode)
    fun scan() = connections.startBluetoothScan()
    fun reconnect() = connections.reconnect()
    fun requestBatteryExemption() = BatteryOptimization.request(context)

    fun setActiveProfile(id: String) = viewModelScope.launch { profiles.update { it.copy(activeKeyboardProfileId = id) } }
    fun deleteProfile(id: String) = viewModelScope.launch { profiles.deleteKeyboardProfile(id) }

    fun replayDemo(title: String, loop: Boolean) { connections.fakeKeyboard.value?.replay(title, loop) }
    fun stopDemo() { connections.fakeKeyboard.value?.stopReplay() }
    fun pressKey(note: Int) { connections.fakeKeyboard.value?.press(note) }
    fun releaseKey(note: Int) { connections.fakeKeyboard.value?.release(note) }

    /** Plays a C major chord on the phone's synth and, if available, on the keyboard. */
    fun testSound() {
        viewModelScope.launch {
            val chord = intArrayOf(60, 64, 67)
            chord.forEach { synth.noteOn(it, 90) }
            chord.forEach { connections.noteOn(it, 90) }
            delay(700)
            chord.forEach { synth.noteOff(it) }
            chord.forEach { connections.noteOff(it) }
        }
    }

    private companion object { const val RECENT = 8 }
}
