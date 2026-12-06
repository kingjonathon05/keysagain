package app.keysagain.importer.audio

/** A transcribed note in seconds. [amplitude] 0..1. */
data class TranscribedNote(val pitch: Int, val startSec: Double, val endSec: Double, val amplitude: Float) {
    val durationSec get() = endSec - startSec
}

/** Audio → notes. Input is mono float PCM at [SAMPLE_RATE]. */
interface NoteTranscriber {
    /** Human-readable engine name shown in the UI ("Basic Pitch", "Built-in melody tracker"). */
    val name: String
    /** True when the engine can run on this device (e.g. its model file is present). */
    val isAvailable: Boolean
    /** True when the engine hears chords as well as a single melody line. */
    val polyphonic: Boolean
    suspend fun transcribe(audio: FloatArray, progress: (Float) -> Unit = {}): List<TranscribedNote>

    companion object { const val SAMPLE_RATE = 22050 }
}

/**
 * Monophonic melody tracker used when the Basic Pitch model isn't installed: harmonic-sum pitch salience on an
 * FFT, voicing by energy, a median filter, then segmentation into notes (re-attacks split notes).
 */
class MelodyPitchTracker(
    private val sampleRate: Int = NoteTranscriber.SAMPLE_RATE,
    fftSize: Int = 4096,
    private val hop: Int = 512,
    private val lowNote: Int = 45,
    private val highNote: Int = 96,
    private val harmonics: Int = 6,
    private val minNoteFrames: Int = 3,
) : NoteTranscriber {
    override val name = "Built-in melody tracker"
    override val isAvailable = true
    override val polyphonic = false

    private val fft = Fft(fftSize)
    private val mags = FloatArray(fftSize / 2 + 1)
    private val candidates = highNote - lowNote + 1
    // [candidate][harmonic] -> bin range (lo, hi) inclusive, flattened.
    private val binLo = IntArray(candidates * harmonics)
    private val binHi = IntArray(candidates * harmonics)
    private val weights = FloatArray(harmonics) { Math.pow(0.85, it.toDouble()).toFloat() }

    init {
        val binHz = sampleRate.toDouble() / fftSize
        for (c in 0 until candidates) for (h in 0 until harmonics) {
            val f = Midi.hz((lowNote + c).toDouble()) * (h + 1)
            val lo = (f * Math.pow(2.0, -0.5 / 12) / binHz).toInt()
            val hi = Math.ceil(f * Math.pow(2.0, 0.5 / 12) / binHz).toInt()
            binLo[c * harmonics + h] = lo.coerceIn(0, mags.size - 1)
            binHi[c * harmonics + h] = hi.coerceIn(0, mags.size - 1)
        }
    }

    override suspend fun transcribe(audio: FloatArray, progress: (Float) -> Unit): List<TranscribedNote> = track(audio, progress)

    fun track(audio: FloatArray, progress: (Float) -> Unit = {}): List<TranscribedNote> {
        val frames = if (audio.isEmpty()) 0 else 1 + (audio.size - 1) / hop
        if (frames == 0) return emptyList()
        val pitch = IntArray(frames) { -1 }
        val sal = FloatArray(frames)
        val energy = FloatArray(frames)
        for (f in 0 until frames) {
            fft.magnitudes(audio, f * hop - fft.size / 2, mags)
            // Voicing uses short-window energy (one hop) so onsets aren't smeared by the long pitch window.
            var e = 0.0
            val a = (f * hop - hop / 2).coerceAtLeast(0); val b = minOf(audio.size, f * hop + hop / 2)
            for (i in a until b) e += audio[i] * audio[i]
            energy[f] = e.toFloat()
            var best = -1; var bestS = 0f
            for (c in 0 until candidates) {
                var s = 0f
                for (h in 0 until harmonics) {
                    val i = c * harmonics + h
                    var peak = 0f
                    for (b in binLo[i]..binHi[i]) if (mags[b] > peak) peak = mags[b]
                    s += peak * weights[h]
                }
                if (s > bestS) { bestS = s; best = c }
            }
            pitch[f] = if (best >= 0) lowNote + best else -1
            sal[f] = bestS
            if (f % 512 == 0) progress(f.toFloat() / frames)
        }
        // Voicing: frames well below the loud part of the recording are silence.
        val sorted = energy.copyOf().also { it.sort() }
        val loud = sorted[(sorted.size * 0.9).toInt().coerceAtMost(sorted.size - 1)]
        val gate = loud * 0.01f
        for (f in 0 until frames) if (energy[f] <= gate || energy[f] <= 1e-8f) pitch[f] = -1
        val smooth = medianFilter(pitch, 5)
        val maxSal = sal.maxOrNull()?.takeIf { it > 0 } ?: 1f
        val sec = hop.toDouble() / sampleRate
        val out = ArrayList<TranscribedNote>()
        var start = -1
        var salSum = 0f
        var peak = 0f
        fun close(end: Int) {
            if (start >= 0 && end - start >= minNoteFrames) {
                out += TranscribedNote(smooth[start], start * sec, end * sec, (salSum / (end - start) / maxSal).coerceIn(0f, 1f))
            }
            start = -1; salSum = 0f; peak = 0f
        }
        for (f in 0 until frames) {
            val p = smooth[f]
            // A repeated note: energy jumps after having decayed well below the note's peak.
            val reattack = start >= 0 && f > 0 && p == smooth[f - 1] && f - start >= minNoteFrames &&
                energy[f] > energy[f - 1] * 2f && energy[f - 1] < peak * 0.4f
            if (p < 0) { close(f); continue }
            if (start >= 0 && (p != smooth[start] || reattack)) close(f)
            if (start < 0) start = f
            salSum += sal[f]
            if (energy[f] > peak) peak = energy[f]
        }
        close(frames)
        progress(1f)
        return out
    }

    private fun medianFilter(x: IntArray, size: Int): IntArray {
        val half = size / 2
        val out = IntArray(x.size)
        val win = IntArray(size)
        for (i in x.indices) {
            var n = 0
            for (j in i - half..i + half) if (j in x.indices) win[n++] = x[j]
            java.util.Arrays.sort(win, 0, n)
            out[i] = win[n / 2]
        }
        return out
    }
}

/**
 * Turns Basic Pitch posteriorgrams into notes — a port of basic-pitch's `output_to_notes_polyphonic`
 * (onset peak picking, forward extension with an energy tolerance, then the "melodia trick" for notes the onset
 * head missed). Arrays are frames x 88, row-major, pitch index 0 = MIDI 21.
 */
object BasicPitchNotes {
    const val MIDI_OFFSET = 21
    const val N_PITCHES = 88
    const val FFT_HOP = 256
    const val SAMPLE_RATE = 22050
    const val AUDIO_N_SAMPLES = 43844
    const val N_OVERLAPPING_FRAMES = 30
    const val OVERLAP_LEN = N_OVERLAPPING_FRAMES * FFT_HOP
    const val HOP_SIZE = AUDIO_N_SAMPLES - OVERLAP_LEN
    const val ANNOTATIONS_FPS = SAMPLE_RATE / FFT_HOP // 86 (integer, as in basic-pitch)
    const val ANNOT_N_FRAMES = ANNOTATIONS_FPS * 2   // 172 frames per window

    /** Number of windows the model must run for [samples] of audio (after the half-overlap front padding). */
    fun windowCount(samples: Int): Int {
        val padded = samples + OVERLAP_LEN / 2
        return (padded + HOP_SIZE - 1) / HOP_SIZE
    }

    /** Fills [dst] (length AUDIO_N_SAMPLES) with window [w] of the padded signal. */
    fun fillWindow(audio: FloatArray, w: Int, dst: FloatArray) {
        val start = w * HOP_SIZE - OVERLAP_LEN / 2
        for (i in 0 until AUDIO_N_SAMPLES) {
            val j = start + i
            dst[i] = if (j >= 0 && j < audio.size) audio[j] else 0f
        }
    }

    /** Frames kept from each window after trimming the overlap. */
    const val KEPT_PER_WINDOW = ANNOT_N_FRAMES - N_OVERLAPPING_FRAMES

    fun outputFrames(samples: Int): Int = Math.floor(samples * (ANNOTATIONS_FPS.toDouble() / SAMPLE_RATE)).toInt()

    /** basic-pitch's model_frames_to_time, compensating the per-window drift. */
    fun frameToSeconds(frame: Int): Double {
        val original = frame.toDouble() * FFT_HOP / SAMPLE_RATE
        val windowNumber = Math.floor(frame.toDouble() / ANNOT_N_FRAMES)
        val windowOffset = (FFT_HOP.toDouble() / SAMPLE_RATE) * (ANNOT_N_FRAMES - AUDIO_N_SAMPLES.toDouble() / FFT_HOP) + 0.0018
        return original - windowOffset * windowNumber
    }

    fun toNotes(
        frames: FloatArray,
        onsets: FloatArray,
        nFrames: Int,
        onsetThreshold: Float = 0.5f,
        frameThreshold: Float = 0.3f,
        minNoteFrames: Int = 11,
        energyTolerance: Int = 11,
        inferOnsets: Boolean = true,
        melodiaTrick: Boolean = true,
    ): List<TranscribedNote> {
        val p = N_PITCHES
        require(frames.size >= nFrames * p && onsets.size >= nFrames * p)
        if (nFrames < 3) return emptyList()
        val on = if (inferOnsets) inferredOnsets(onsets, frames, nFrames) else onsets
        val remaining = frames.copyOf(nFrames * p)
        val events = ArrayList<IntArray>() // start, end, pitchIdx

        // Onset peaks (strict local maxima in time) above threshold, processed backwards in time.
        val peaks = ArrayList<Long>()
        for (t in 1 until nFrames - 1) for (k in 0 until p) {
            val v = on[t * p + k]
            if (v >= onsetThreshold && v > on[(t - 1) * p + k] && v > on[(t + 1) * p + k]) peaks += t.toLong() * p + k
        }
        for (idx in peaks.indices.reversed()) {
            val start = (peaks[idx] / p).toInt(); val k = (peaks[idx] % p).toInt()
            if (start >= nFrames - 1) continue
            var i = start + 1; var miss = 0
            while (i < nFrames - 1 && miss < energyTolerance) {
                if (remaining[i * p + k] < frameThreshold) miss++ else miss = 0
                i++
            }
            i -= miss
            if (i - start <= minNoteFrames) continue
            for (t in start until i) {
                remaining[t * p + k] = 0f
                if (k < p - 1) remaining[t * p + k + 1] = 0f
                if (k > 0) remaining[t * p + k - 1] = 0f
            }
            events += intArrayOf(start, i, k)
        }

        if (melodiaTrick) {
            // Visit cells from loudest down; values only ever drop to zero, so the sorted order stays valid.
            val cells = ArrayList<Int>()
            for (c in 0 until nFrames * p) if (remaining[c] > frameThreshold) cells += c
            cells.sortByDescending { remaining[it] }
            for (c in cells) {
                if (remaining[c] <= frameThreshold) continue
                val mid = c / p; val k = c % p
                remaining[c] = 0f
                var i = mid + 1; var miss = 0
                while (i < nFrames - 1 && miss < energyTolerance) {
                    if (remaining[i * p + k] < frameThreshold) miss++ else miss = 0
                    clear(remaining, i, k, p)
                    i++
                }
                val end = i - 1 - miss
                i = mid - 1; miss = 0
                while (i > 0 && miss < energyTolerance) {
                    if (remaining[i * p + k] < frameThreshold) miss++ else miss = 0
                    clear(remaining, i, k, p)
                    i--
                }
                val start = i + 1 + miss
                if (end - start <= minNoteFrames) continue
                events += intArrayOf(start, end, k)
            }
        }

        return events.map { (s, e, k) ->
            var amp = 0.0
            for (t in s until e) amp += frames[t * p + k]
            TranscribedNote(k + MIDI_OFFSET, frameToSeconds(s), frameToSeconds(e), (amp / (e - s).coerceAtLeast(1)).toFloat())
        }.sortedWith(compareBy({ it.startSec }, { it.pitch }))
    }

    private fun clear(r: FloatArray, t: Int, k: Int, p: Int) {
        r[t * p + k] = 0f
        if (k < p - 1) r[t * p + k + 1] = 0f
        if (k > 0) r[t * p + k - 1] = 0f
    }

    private fun inferredOnsets(onsets: FloatArray, frames: FloatArray, nFrames: Int, nDiff: Int = 2): FloatArray {
        val p = N_PITCHES
        val diff = FloatArray(nFrames * p)
        var maxDiff = 0f
        var maxOnset = 0f
        for (t in 0 until nFrames) for (k in 0 until p) {
            maxOnset = maxOf(maxOnset, onsets[t * p + k])
            if (t < nDiff) continue
            var d = Float.MAX_VALUE
            for (n in 1..nDiff) {
                val prev = if (t - n >= 0) frames[(t - n) * p + k] else 0f
                d = minOf(d, frames[t * p + k] - prev)
            }
            if (d > 0) { diff[t * p + k] = d; if (d > maxDiff) maxDiff = d }
        }
        val out = FloatArray(nFrames * p)
        val scale = if (maxDiff > 0) maxOnset / maxDiff else 0f
        for (i in out.indices) out[i] = maxOf(onsets[i], diff[i] * scale)
        return out
    }
}
