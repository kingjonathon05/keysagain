package app.keysagain.audio

import app.keysagain.model.MetronomeSettings
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** A metronome beat as it reaches the speaker. [bar] is negative during the count-in; the first real bar is 0. */
data class MetronomeBeat(
    val bar: Int,
    val beat: Int,
    val isCountIn: Boolean,
    val isAccent: Boolean,
    /** Presentation time on the System.nanoTime() clock (already includes output latency). */
    val timeNanos: Long,
)

/** Where the running metronome sits on the System.nanoTime() clock. */
data class MetronomeTimeline(
    val settings: MetronomeSettings,
    val countInStartNanos: Long,
    /** Downbeat of bar 0 (after the count-in): hand this to ScoringEngine.start as startNanos. */
    val firstBarNanos: Long,
    val beatNanos: Double,
)

/** Extra metronome information from the Oboe engine, beyond the frozen [app.keysagain.model.Synth] contract. */
interface MetronomeClock {
    val beats: SharedFlow<MetronomeBeat>
    val timeline: StateFlow<MetronomeTimeline?>
}

data class AudioOutputInfo(
    val running: Boolean,
    val sampleRate: Int,
    val framesPerBurst: Int,
    val bufferFrames: Int,
    val exclusive: Boolean,
    val soundFont: Boolean,
    val activeVoices: Int,
    val xRuns: Int,
    val latencyMs: Double,
    val nativeAvailable: Boolean,
)

/** Keeps the audio stream open while held (practice in the background, screen off). */
interface AudioKeepAlive {
    fun acquire(tag: String): AutoCloseable
    val outputInfo: StateFlow<AudioOutputInfo>
    /** Opens the stream now so the first note is not delayed (e.g. when a practice screen opens). */
    fun warmUp()
}
