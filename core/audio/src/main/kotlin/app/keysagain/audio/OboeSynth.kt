package app.keysagain.audio

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.keysagain.model.MetronomeSettings
import app.keysagain.model.Synth
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The on-device [Synth]: Oboe output stream with a SoundFont piano (TinySoundFont + the public-domain
 * Florestan piano subset) and a sample-accurate metronome, all in C++ (libkeysaudio).
 *
 * The stream is open while the app is in the foreground, or while something holds [acquire] (the practice
 * foreground service) or the metronome runs. Note calls are lock-free pushes onto the audio thread's queue.
 */
@Singleton
class OboeSynth @Inject constructor(@ApplicationContext private val context: Context) : Synth, MetronomeClock, AudioKeepAlive {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val engineDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val native = NativeAudio.available

    private val _latency = MutableStateFlow(0.0)
    override val outputLatencyMs: StateFlow<Double> = _latency.asStateFlow()

    private val _beats = MutableSharedFlow<MetronomeBeat>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val beats: SharedFlow<MetronomeBeat> = _beats.asSharedFlow()
    private val _timeline = MutableStateFlow<MetronomeTimeline?>(null)
    override val timeline: StateFlow<MetronomeTimeline?> = _timeline.asStateFlow()
    private val _info = MutableStateFlow(AudioOutputInfo(false, 0, 0, 0, false, false, 0, 0, -1.0, native))
    override val outputInfo: StateFlow<AudioOutputInfo> = _info.asStateFlow()

    @Volatile private var metronomeSettings: MetronomeSettings? = null
    @Volatile private var foreground = false
    private val holds = AtomicInteger(0)
    private var soundFontLoaded = false
    private var pollJob: Job? = null
    private var lastGeneration = -1

    init {
        if (native) {
            Handler(Looper.getMainLooper()).post {
                ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                    override fun onStart(owner: LifecycleOwner) { foreground = true; ensureStarted() }
                    override fun onStop(owner: LifecycleOwner) { foreground = false; maybeStop() }
                })
            }
        }
    }

    // ---------- Synth ----------

    override fun noteOn(note: Int, velocity: Int, channel: Int) {
        if (native) NativeAudio.nativeNoteOn(channel, note, velocity)
    }

    override fun noteOff(note: Int, channel: Int) {
        if (native) NativeAudio.nativeNoteOff(channel, note)
    }

    override fun allNotesOff() {
        if (native) NativeAudio.nativeAllNotesOff()
    }

    override fun setProgram(program: Int, channel: Int) {
        if (native) NativeAudio.nativeProgram(channel, program)
    }

    /** MIDI controller (sustain pedal = 64, all sound off = 120). Not part of the frozen contract. */
    fun control(controller: Int, value: Int, channel: Int = 0) {
        if (native) NativeAudio.nativeControl(channel, controller, value)
    }

    override fun metronome(settings: MetronomeSettings?) {
        metronomeSettings = settings
        if (!native) return
        if (settings == null) {
            NativeAudio.nativeStopMetronome()
            _timeline.value = null
            maybeStop()
            return
        }
        val main = MetronomePattern.mainBar(settings)
        val countIn = MetronomePattern.countInBar(settings)
        NativeAudio.nativeSetMetronome(
            main.positions, main.types, countIn.positions, countIn.types,
            settings.bpm, MetronomePattern.beatsPerBar(settings), settings.countInBars.coerceIn(0, 8), settings.volume,
        )
        ensureStarted()
    }

    // ---------- Keep-alive ----------

    override fun acquire(tag: String): AutoCloseable {
        holds.incrementAndGet()
        ensureStarted()
        var released = false
        return AutoCloseable {
            if (!released) {
                released = true
                holds.decrementAndGet()
                maybeStop()
            }
        }
    }

    override fun warmUp() = ensureStarted()

    private fun shouldRun() = foreground || holds.get() > 0 || metronomeSettings != null

    private fun ensureStarted() {
        if (!native) return
        scope.launch(engineDispatcher) {
            if (!soundFontLoaded) soundFontLoaded = loadSoundFont()
            if (!NativeAudio.nativeStart()) {
                Log.w(TAG, "Audio stream failed to start")
                return@launch
            }
            startPolling()
        }
    }

    private fun maybeStop() {
        if (!native) return
        scope.launch(engineDispatcher) {
            // Short grace period so a quick app switch doesn't reopen the stream.
            delay(STOP_GRACE_MS)
            if (!shouldRun()) {
                NativeAudio.nativeStop()
                pollJob?.cancel()
                pollJob = null
                _info.value = _info.value.copy(running = false)
            }
        }
    }

    private fun loadSoundFont(): Boolean = try {
        val bytes = context.assets.open(SOUND_FONT_ASSET).use { it.readBytes() }
        NativeAudio.nativeLoadSoundFont(bytes)
    } catch (e: Exception) {
        Log.w(TAG, "SoundFont unavailable, using the modal piano", e)
        false
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            val frames = LongArray(64)
            val meta = IntArray(64)
            var sinceInfo = 0L
            while (isActive) {
                val metronomeOn = metronomeSettings != null
                // Beats: drain and convert frames to presentation times on the System.nanoTime() clock.
                val n = NativeAudio.nativeDrainBeats(frames, meta)
                for (i in 0 until n) {
                    val m = meta[i]
                    val t = NativeAudio.nativeFrameToNanos(frames[i])
                    if (t > 0) {
                        _beats.tryEmit(MetronomeBeat(bar = m shr 18, beat = m and 0xFFFF, isCountIn = (m shr 16) and 1 == 1, isAccent = (m shr 17) and 1 == 1, timeNanos = t))
                    }
                }
                updateTimeline()
                sinceInfo += if (metronomeOn) FAST_POLL_MS else SLOW_POLL_MS
                if (sinceInfo >= INFO_EVERY_MS) {
                    sinceInfo = 0
                    refreshInfo()
                }
                delay(if (metronomeOn) FAST_POLL_MS else SLOW_POLL_MS)
            }
        }
    }

    private fun updateTimeline() {
        val settings = metronomeSettings ?: return
        val gen = NativeAudio.nativeMetronomeGeneration()
        if (gen == lastGeneration) return
        val anchor = NativeAudio.nativeMetronomeAnchorFrame()
        if (anchor < 0) return
        val start = NativeAudio.nativeFrameToNanos(anchor)
        if (start <= 0) return
        lastGeneration = gen
        _timeline.value = MetronomeTimeline(
            settings = settings,
            countInStartNanos = start,
            firstBarNanos = MetronomePattern.firstBarNanos(settings, start),
            beatNanos = MetronomePattern.beatNanos(settings.bpm),
        )
    }

    private fun refreshInfo() {
        val latency = NativeAudio.nativeLatencyMillis()
        if (latency >= 0) _latency.value = latency
        val s = NativeAudio.nativeStreamInfo()
        _info.value = AudioOutputInfo(
            running = NativeAudio.nativeIsRunning(), sampleRate = s[0], framesPerBurst = s[1], bufferFrames = s[2],
            exclusive = s[3] == 1, soundFont = s[4] == 1, activeVoices = s[5], xRuns = s[6], latencyMs = latency,
            nativeAvailable = true,
        )
    }

    private companion object {
        const val TAG = "KeysAudio"
        const val SOUND_FONT_ASSET = "soundfonts/florestan-subset.sf2"
        const val STOP_GRACE_MS = 3_000L
        const val FAST_POLL_MS = 10L
        const val SLOW_POLL_MS = 250L
        const val INFO_EVERY_MS = 500L
    }
}
