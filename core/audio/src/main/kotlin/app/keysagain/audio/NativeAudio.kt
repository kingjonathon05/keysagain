package app.keysagain.audio

import android.util.Log

/** JNI surface of libkeysaudio (see src/main/cpp/jni_bridge.cpp). */
internal object NativeAudio {
    /** False when the native library is missing for this ABI; callers then behave as a silent synth. */
    val available: Boolean = try {
        System.loadLibrary("keysaudio")
        true
    } catch (e: UnsatisfiedLinkError) {
        Log.w("KeysAudio", "Native audio unavailable on this device: ${e.message}")
        false
    }

    @JvmStatic external fun nativeLoadSoundFont(data: ByteArray): Boolean
    @JvmStatic external fun nativeStart(): Boolean
    @JvmStatic external fun nativeStop()
    @JvmStatic external fun nativeIsRunning(): Boolean
    @JvmStatic external fun nativeNoteOn(channel: Int, note: Int, velocity: Int)
    @JvmStatic external fun nativeNoteOff(channel: Int, note: Int)
    @JvmStatic external fun nativeControl(channel: Int, controller: Int, value: Int)
    @JvmStatic external fun nativeProgram(channel: Int, program: Int)
    @JvmStatic external fun nativeAllNotesOff()
    @JvmStatic external fun nativeSetMetronome(
        positions: DoubleArray, types: IntArray, countInPositions: DoubleArray, countInTypes: IntArray,
        bpm: Double, beatsPerBar: Int, countInBars: Int, volume: Float,
    ): Boolean
    @JvmStatic external fun nativeStopMetronome()
    @JvmStatic external fun nativeMetronomeAnchorFrame(): Long
    @JvmStatic external fun nativeMetronomeGeneration(): Int
    @JvmStatic external fun nativeDrainBeats(frames: LongArray, meta: IntArray): Int
    @JvmStatic external fun nativeFrameToNanos(frame: Long): Long
    @JvmStatic external fun nativeLatencyMillis(): Double
    /** [sampleRate, framesPerBurst, bufferFrames, exclusive, soundFont, activeVoices, xruns]. */
    @JvmStatic external fun nativeStreamInfo(): IntArray
}
