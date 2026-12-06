package app.keysagain.midi.mic

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import app.keysagain.midi.connection.InputPath
import app.keysagain.midi.pipeline.NoteEventPipeline
import app.keysagain.model.ConnectionType
import app.keysagain.model.NoteEvent

enum class MicMode { AUTO, SINGLE_NOTES, CHORDS }

/**
 * Microphone input: AudioRecord at 22050 Hz (resampled if the device insists on another rate), analysed every
 * 256 samples (~11.6 ms). Single-note mode runs YIN (lowest latency); chord mode runs Spotify Basic Pitch on
 * LiteRT over a sliding 2 s window. Every detected note is timestamped from AudioRecord's hardware timestamp
 * of the frame where it started, so detection delay does not skew timing.
 */
class MicInputPath(
    private val context: Context,
    private val pipeline: NoteEventPipeline,
    requestedMode: MicMode,
    private val modelLoader: () -> BasicPitchModel?,
) : InputPath, DetectedNoteSink {
    override val candidateId = ID
    override val type = ConnectionType.MICROPHONE
    override val canSendMidi = false
    override var onLost: (() -> Unit)? = null
    override val name: String get() = if (model != null) "Microphone (chords)" else "Microphone (single notes)"

    private var model: BasicPitchModel? = null
    private val wantPoly = requestedMode != MicMode.SINGLE_NOTES
    private val requirePoly = requestedMode == MicMode.CHORDS
    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var running = false

    /** Which detector actually runs. */
    val activeMode: MicMode get() = if (model != null) MicMode.CHORDS else MicMode.SINGLE_NOTES

    /** Opens the microphone. Throws with a readable message if it cannot. Call off the main thread. */
    @SuppressLint("MissingPermission")
    fun start() {
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "Microphone permission not granted" }
        if (wantPoly) model = modelLoader()
        if (requirePoly && model == null) Log.w(TAG, "Chord mode requested but Basic Pitch is unavailable; using YIN")
        val rec = openRecord() ?: error("The microphone could not be opened")
        record = rec
        rec.startRecording()
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            rec.release(); record = null
            error("The microphone is in use by another app")
        }
        running = true
        thread = Thread({ loop(rec) }, "keys-mic").also { it.start() }
    }

    override fun send(status: Int, data1: Int, data2: Int) = Unit

    override fun close() {
        running = false
        thread?.join(1000)
        thread = null
        record?.let { r -> runCatching { r.stop() }; r.release() }
        record = null
        model?.close()
        model = null
    }

    // DetectedNoteSink: mic notes enter the merged stream like any other raw input.
    override fun noteOn(note: Int, velocity: Int, timeNanos: Long) = pipeline.onRawNoteEvent(NoteEvent.NoteOn(note, velocity, timeNanos))
    override fun noteOff(note: Int, timeNanos: Long) = pipeline.onRawNoteEvent(NoteEvent.NoteOff(note, timeNanos))

    @SuppressLint("MissingPermission")
    private fun openRecord(): AudioRecord? {
        val am = context.getSystemService(AudioManager::class.java)
        val unprocessed = am?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val source = if (unprocessed) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
        for (rate in intArrayOf(TARGET_RATE, 44100, 48000)) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            if (min <= 0) continue
            val rec = try {
                AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                    // Room for ~0.5 s so a slow model inference never overruns the recorder.
                    .setBufferSizeInBytes(maxOf(min * 2, rate * 4 / 2))
                    .build()
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord at $rate Hz failed: ${e.message}")
                null
            } ?: continue
            if (rec.state == AudioRecord.STATE_INITIALIZED) return rec
            rec.release()
        }
        return null
    }

    private fun loop(rec: AudioRecord) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val inRate = rec.sampleRate
        val resampler = StreamResampler(inRate, TARGET_RATE)
        val chunk = FloatArray(maxOf(64, HOP * inRate / TARGET_RATE))
        val resampled = FloatArray(chunk.size * TARGET_RATE / minOf(inRate, TARGET_RATE) + 16)

        val yin = YinPitchDetector(TARGET_RATE, windowSize = YIN_WINDOW, minFrequency = 50.0)
        val mono = MonophonicNoteTracker(this)
        val m = model
        val poly = if (m != null) PolyphonicNoteTracker(this) else null
        val ringSize = if (m != null) BasicPitchModel.AUDIO_SAMPLES else yin.bufferSize
        val ring = FloatArray(ringSize)
        var ringPos = 0
        var total = 0L
        val linear = FloatArray(ringSize)
        val rowOnset = FloatArray(BasicPitchModel.KEYS)
        val rowNote = FloatArray(BasicPitchModel.KEYS)
        var lastPolyFrameSample = Long.MIN_VALUE
        var hopEnergy = 0.0

        // Frame -> System.nanoTime() mapping from AudioRecord's timestamps.
        val ts = AudioTimestamp()
        var anchorFrame = 0L
        var anchorNanos = System.nanoTime()
        var haveHwTimestamp = false
        var framesRead = 0L
        var reads = 0

        fun sampleNanos(sample: Long): Long {
            val inFrame = resampler.inputFrameFor(sample)
            return anchorNanos + ((inFrame - anchorFrame) * 1_000_000_000L) / inRate
        }

        fun copyNewest(n: Int) {
            // Last n samples of the ring, oldest first, into [linear].
            val start = ((ringPos - n) % ringSize + ringSize) % ringSize
            val first = minOf(n, ringSize - start)
            System.arraycopy(ring, start, linear, 0, first)
            if (first < n) System.arraycopy(ring, 0, linear, first, n - first)
        }

        while (running) {
            val n = rec.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
            if (n < 0) {
                Log.w(TAG, "AudioRecord read error $n")
                if (running) onLost?.invoke()
                break
            }
            framesRead += n
            if (reads++ % 32 == 0 || !haveHwTimestamp) {
                if (rec.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                    anchorFrame = ts.framePosition; anchorNanos = ts.nanoTime; haveHwTimestamp = true
                } else {
                    // No hardware timestamp: the last frame read is "now".
                    anchorFrame = framesRead; anchorNanos = System.nanoTime()
                }
            }
            val produced = resampler.process(chunk, n, resampled)
            for (k in 0 until produced) {
                val s = resampled[k]
                ring[ringPos] = s
                ringPos = if (ringPos + 1 == ringSize) 0 else ringPos + 1
                total++
                hopEnergy += s * s
                if (total % HOP != 0L) continue

                val hopDb = if (hopEnergy <= 1e-12) -180.0 else 10 * Math.log10(hopEnergy / HOP)
                hopEnergy = 0.0
                if (poly != null && m != null) {
                    if ((total / HOP) % POLY_HOP_FRAMES != 0L) continue
                    copyNewest(ringSize)  // zeros before the first 2 s are fine
                    m.run(linear)
                    val windowStart = total - BasicPitchModel.AUDIO_SAMPLES
                    val newestAllowed = total - GUARD_FRAMES * HOP
                    val velocity = velocityFromDb(hopDb)
                    for (f in 0 until m.frames) {
                        val center = windowStart + f.toLong() * HOP
                        if (center <= lastPolyFrameSample || center > newestAllowed || center < 0) continue
                        System.arraycopy(m.onset, f * BasicPitchModel.KEYS, rowOnset, 0, BasicPitchModel.KEYS)
                        System.arraycopy(m.note, f * BasicPitchModel.KEYS, rowNote, 0, BasicPitchModel.KEYS)
                        poly.onFrame(rowOnset, rowNote, sampleNanos(center), velocity)
                        lastPolyFrameSample = center
                    }
                } else {
                    copyNewest(yin.bufferSize)
                    yin.process(linear, 0)
                    mono.onFrame(yin.pitchHz, yin.clarity, yin.rmsDb, sampleNanos(total - YIN_WINDOW / 2))
                }
            }
        }
        val now = System.nanoTime()
        mono.reset(now)
        poly?.reset(now)
    }

    companion object {
        const val ID = "mic"
        const val TARGET_RATE = BasicPitchModel.SAMPLE_RATE
        const val HOP = BasicPitchModel.FFT_HOP
        const val YIN_WINDOW = 512
        /** Run Basic Pitch every 6 frames (~70 ms). */
        const val POLY_HOP_FRAMES = 6
        /** Ignore the newest frames of each window (they lack right context). */
        const val GUARD_FRAMES = 5
        private const val TAG = "KeysMic"
    }
}
