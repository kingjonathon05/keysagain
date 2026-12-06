package app.keysagain.midi.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.keysagain.audio.MetronomeClock
import app.keysagain.midi.calibration.KeyRange
import app.keysagain.midi.calibration.LatencyCalibration
import app.keysagain.midi.calibration.VelocityCurve
import app.keysagain.midi.connection.ConnectionManager
import app.keysagain.midi.connection.ProfileMatcher
import app.keysagain.model.ConnectionState
import app.keysagain.model.ConnectionType
import app.keysagain.model.KeyboardProfile
import app.keysagain.model.MetronomeSettings
import app.keysagain.model.NoteEvent
import app.keysagain.model.ProfileRepository
import app.keysagain.model.Synth
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class CalStep(val title: String) {
    DETECT("Keyboard"), RANGE("Key range"), LATENCY("Timing"), VELOCITY("Touch"), SAVE("Save")
}

enum class RangePhase { LOWEST, HIGHEST, DONE }
enum class LatencyPhase { READY, COUNT_IN, TAPPING, DONE, FAILED, NOT_NEEDED }
enum class VelocityPhase { SOFT, LOUD, DONE }

data class CalibrateUi(
    val step: CalStep = CalStep.DETECT,
    val connection: ConnectionState = ConnectionState.Disconnected,
    val existing: KeyboardProfile? = null,
    // Range
    val rangePhase: RangePhase = RangePhase.LOWEST,
    val pressedLowest: Int? = null,
    val range: KeyRange.Result? = null,
    // Latency
    val latencyPhase: LatencyPhase = LatencyPhase.READY,
    val beat: Int = -1,
    val beatsDone: Int = 0,
    val taps: Int = 0,
    val latency: LatencyCalibration.Result? = null,
    val latencyMessage: String? = null,
    // Velocity
    val velocityPhase: VelocityPhase = VelocityPhase.SOFT,
    val soft: List<Int> = emptyList(),
    val loud: List<Int> = emptyList(),
    val curve: List<Int>? = null,
    // Save
    val name: String = "",
    val saved: Boolean = false,
) {
    val connected get() = connection as? ConnectionState.Connected
    /** While capturing, every key is an answer: KeyNav (Back/Confirm keys) is ignored. */
    val capturing: Boolean
        get() = when (step) {
            CalStep.RANGE -> rangePhase != RangePhase.DONE
            CalStep.LATENCY -> latencyPhase == LatencyPhase.COUNT_IN || latencyPhase == LatencyPhase.TAPPING
            CalStep.VELOCITY -> velocityPhase != VelocityPhase.DONE
            else -> false
        }
}

/**
 * First-run keyboard setup: detect, key range (press lowest/highest), latency (tap along to clicks from the
 * Synth), touch (softest/loudest -> 128-entry curve), save as a KeyboardProfile.
 */
@HiltViewModel
class CalibrateViewModel @Inject constructor(
    private val connections: ConnectionManager,
    private val profiles: ProfileRepository,
    private val synth: Synth,
    private val clock: MetronomeClock,
) : ViewModel() {
    private val _ui = MutableStateFlow(CalibrateUi())
    val ui: StateFlow<CalibrateUi> = _ui.asStateFlow()
    val held = connections.heldNotes
    /** In demo mode the wizard shows touch keys, since there is no real keyboard to press. */
    val fake = connections.fakeKeyboard

    fun pressKey(note: Int, velocity: Int) { connections.fakeKeyboard.value?.press(note, velocity) }
    fun releaseKey(note: Int) { connections.fakeKeyboard.value?.release(note) }

    private val clicks = ArrayList<Long>()
    private val tapTimes = ArrayList<Long>()
    private var latencyJob: Job? = null

    init {
        viewModelScope.launch {
            connections.connection.collect { c ->
                _ui.update { it.copy(connection = c) }
                if (c is ConnectionState.Connected) loadExisting(c)
            }
        }
        viewModelScope.launch { connections.events.collect(::onEvent) }
    }

    private suspend fun loadExisting(c: ConnectionState.Connected) {
        val list = profiles.keyboardProfiles.first()
        val existing = list.find { it.id == ProfileMatcher.idFor(c.type, c.deviceName) }
        _ui.update { it.copy(existing = existing, name = it.name.ifBlank { existing?.name ?: c.deviceName }) }
    }

    // ---------------- Navigation between steps ----------------

    fun next() {
        val s = _ui.value
        val nextStep = when (s.step) {
            CalStep.DETECT -> if (s.connected == null) return else CalStep.RANGE
            CalStep.RANGE -> CalStep.LATENCY
            CalStep.LATENCY -> CalStep.VELOCITY
            CalStep.VELOCITY -> CalStep.SAVE
            CalStep.SAVE -> return
        }
        enter(nextStep)
    }

    fun previous(): Boolean {
        val s = _ui.value
        val prev = when (s.step) {
            CalStep.DETECT -> return false
            CalStep.RANGE -> CalStep.DETECT
            CalStep.LATENCY -> CalStep.RANGE
            CalStep.VELOCITY -> CalStep.LATENCY
            CalStep.SAVE -> CalStep.VELOCITY
        }
        enter(prev)
        return true
    }

    private fun enter(step: CalStep) {
        stopLatency()
        val conn = _ui.value.connected
        _ui.update {
            when (step) {
                CalStep.RANGE -> it.copy(step = step, rangePhase = if (it.range != null) RangePhase.DONE else RangePhase.LOWEST)
                CalStep.LATENCY -> it.copy(
                    step = step,
                    latencyPhase = when {
                        conn?.type == ConnectionType.MICROPHONE -> LatencyPhase.NOT_NEEDED
                        it.latency != null -> LatencyPhase.DONE
                        else -> LatencyPhase.READY
                    },
                )
                CalStep.VELOCITY -> it.copy(step = step, velocityPhase = if (it.curve != null) VelocityPhase.DONE else VelocityPhase.SOFT)
                else -> it.copy(step = step)
            }
        }
        updateBypass()
    }

    /** Raw (uncorrected) events only while measuring. */
    private fun updateBypass() = connections.setCalibrationMode(_ui.value.step in setOf(CalStep.RANGE, CalStep.LATENCY, CalStep.VELOCITY))

    // ---------------- Key range ----------------

    fun redoRange() = _ui.update { it.copy(rangePhase = RangePhase.LOWEST, pressedLowest = null, range = null) }

    fun choosePreset(keys: Int) {
        val p = KeyRange.preset(keys) ?: return
        _ui.update { it.copy(range = KeyRange.Result(p.lowest, p.highest, p), rangePhase = RangePhase.DONE) }
    }

    // ---------------- Latency ----------------

    fun startLatency() {
        stopLatency()
        clicks.clear(); tapTimes.clear()
        _ui.update { it.copy(latencyPhase = LatencyPhase.COUNT_IN, beat = -1, beatsDone = 0, taps = 0, latency = null, latencyMessage = null) }
        synth.allNotesOff()
        latencyJob = viewModelScope.launch {
            val collector = launch {
                clock.beats.collect { b ->
                    clicks += b.timeNanos
                    _ui.update {
                        it.copy(
                            beat = b.beat,
                            latencyPhase = if (b.isCountIn) LatencyPhase.COUNT_IN else LatencyPhase.TAPPING,
                            beatsDone = if (b.isCountIn) it.beatsDone else it.beatsDone + 1,
                        )
                    }
                }
            }
            synth.metronome(MetronomeSettings(bpm = LATENCY_BPM, beatsPerBar = 4, countInBars = 1, accents = listOf(true), volume = 0.9f))
            // Wait for the clicks; give up if audio never starts.
            val started = System.nanoTime()
            while (_ui.value.beatsDone < LATENCY_BEATS) {
                delay(50)
                if (clicks.isEmpty() && System.nanoTime() - started > 3_000_000_000L) {
                    synth.metronome(null)
                    collector.cancel()
                    _ui.update { it.copy(latencyPhase = LatencyPhase.FAILED, latencyMessage = "The phone's audio didn't start, so there were no clicks to tap along to. You can skip this step.") }
                    return@launch
                }
            }
            delay((60_000 / LATENCY_BPM).toLong())  // room for the last tap
            synth.metronome(null)
            collector.cancel()
            val result = LatencyCalibration.compute(clicks.toLongArray(), tapTimes.toLongArray())
            Log.d(TAG, "Latency: ${clicks.size} clicks, ${tapTimes.size} taps -> $result; tap-click ms: " +
                tapTimes.joinToString { t -> "%.0f".format((t - (clicks.minByOrNull { c -> kotlin.math.abs(c - t) } ?: t)) / 1e6) })
            _ui.update {
                if (result == null) it.copy(
                    latencyPhase = LatencyPhase.FAILED,
                    latencyMessage = if (tapTimes.size < LatencyCalibration.MIN_TAPS) "Only ${tapTimes.size} taps were heard. Tap one key on every click, then try again."
                    else "The ${tapTimes.size} taps weren't steady enough to measure. Tap one key exactly with each click, then try again.",
                )
                else it.copy(latencyPhase = LatencyPhase.DONE, latency = result, latencyMessage = null)
            }
        }
    }

    private fun stopLatency() {
        if (latencyJob?.isActive == true) {
            latencyJob?.cancel()
            synth.metronome(null)
            if (_ui.value.latencyPhase == LatencyPhase.COUNT_IN || _ui.value.latencyPhase == LatencyPhase.TAPPING) _ui.update { it.copy(latencyPhase = LatencyPhase.READY) }
        }
        latencyJob = null
    }

    fun skipLatency() {
        stopLatency()
        next()
    }

    // ---------------- Velocity ----------------

    fun redoVelocity() = _ui.update { it.copy(velocityPhase = VelocityPhase.SOFT, soft = emptyList(), loud = emptyList(), curve = null) }

    // ---------------- Events ----------------

    private fun onEvent(e: NoteEvent) {
        if (e !is NoteEvent.NoteOn) return
        val s = _ui.value
        when (s.step) {
            CalStep.RANGE -> when (s.rangePhase) {
                RangePhase.LOWEST -> _ui.update { it.copy(pressedLowest = e.note, rangePhase = RangePhase.HIGHEST) }
                RangePhase.HIGHEST -> if (e.note != s.pressedLowest) {
                    val r = KeyRange.fromPresses(s.pressedLowest ?: e.note, e.note)
                    _ui.update { it.copy(range = r, rangePhase = RangePhase.DONE) }
                }
                RangePhase.DONE -> Unit
            }
            CalStep.LATENCY -> if (s.latencyPhase == LatencyPhase.COUNT_IN || s.latencyPhase == LatencyPhase.TAPPING) {
                tapTimes += e.timeNanos
                _ui.update { it.copy(taps = it.taps + 1) }
            }
            CalStep.VELOCITY -> when (s.velocityPhase) {
                VelocityPhase.SOFT -> {
                    val soft = s.soft + e.velocity
                    _ui.update { it.copy(soft = soft, velocityPhase = if (soft.size >= VELOCITY_SAMPLES) VelocityPhase.LOUD else VelocityPhase.SOFT) }
                }
                VelocityPhase.LOUD -> {
                    val loud = s.loud + e.velocity
                    if (loud.size >= VELOCITY_SAMPLES) {
                        _ui.update { it.copy(loud = loud, velocityPhase = VelocityPhase.DONE, curve = VelocityCurve.fromSamples(it.soft, loud)) }
                    } else {
                        _ui.update { it.copy(loud = loud) }
                    }
                }
                VelocityPhase.DONE -> Unit
            }
            else -> Unit
        }
    }

    // ---------------- Save ----------------

    fun setName(name: String) = _ui.update { it.copy(name = name) }

    /** The profile as it would be saved now: measured values, else the existing profile's, else defaults. */
    fun draft(): KeyboardProfile? {
        val s = _ui.value
        val c = s.connected ?: return null
        val base = s.existing ?: KeyboardProfile(id = ProfileMatcher.idFor(c.type, c.deviceName), name = c.deviceName, connectionType = c.type)
        return base.copy(
            name = s.name.ifBlank { c.deviceName },
            connectionType = c.type,
            lowestNote = s.range?.lowest ?: base.lowestNote,
            highestNote = s.range?.highest ?: base.highestNote,
            latencyOffsetMs = when {
                c.type == ConnectionType.MICROPHONE -> 0.0  // mic timestamps come from the audio clock
                s.latency != null -> s.latency.offsetMs
                else -> base.latencyOffsetMs
            },
            velocityCurve = s.curve ?: base.velocityCurve,
        )
    }

    fun save(onDone: () -> Unit) {
        val p = draft() ?: return
        viewModelScope.launch {
            profiles.saveKeyboardProfile(p)
            profiles.update { it.copy(activeKeyboardProfileId = p.id) }
            connections.setCalibrationMode(false)
            _ui.update { it.copy(saved = true) }
            onDone()
        }
    }

    override fun onCleared() {
        stopLatency()
        connections.setCalibrationMode(false)
        super.onCleared()
    }

    companion object {
        private const val TAG = "KeysCalibrate"
        const val LATENCY_BPM = 90.0
        const val LATENCY_BEATS = 16
        const val VELOCITY_SAMPLES = 6
    }
}
