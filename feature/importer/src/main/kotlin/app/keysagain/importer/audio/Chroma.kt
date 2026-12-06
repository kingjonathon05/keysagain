package app.keysagain.importer.audio

import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Frame-wise 12-bin chroma. [values] is frames x 12, row-major. [energy] is per-frame spectral energy (for silence). */
class ChromaFrames(val frames: Int, val values: FloatArray, val energy: FloatArray, val hopSeconds: Double) {
    fun get(frame: Int, pc: Int): Float = values[frame * 12 + pc]
}

/**
 * Chroma from a semitone spectrum with harmonic suppression: spectral peaks between [minHz] and [maxHz] are located
 * with parabolic interpolation and credited to their nearest semitone (window leakage is ignored), then — from the bass up — the 2nd..6th harmonics expected from each note
 * are subtracted from the notes above it. Without this, a C major triad's overtones (E's 3rd harmonic is B,
 * G's is D) make it look like Cmaj7. Finally each semitone adds its log-compressed level to its pitch class.
 */
class ChromaExtractor(
    private val sampleRate: Int,
    private val fftSize: Int = 8192,
    private val hop: Int = 2048,
    minHz: Double = 55.0,
    maxHz: Double = 2100.0,
) {
    private val fft = Fft(fftSize)
    private val mags = FloatArray(fftSize / 2 + 1)
    private val lowNote = Midi.fromHz(minHz).roundToInt()
    private val highNote = Midi.fromHz(maxHz).roundToInt()
    private val semis = FloatArray(highNote - lowNote + 1)
    private val minBin = (minHz * fftSize / sampleRate).toInt().coerceAtLeast(2)
    private val maxBin = (maxHz * fftSize / sampleRate).toInt().coerceAtMost(fftSize / 2 - 2)

    fun extract(signal: FloatArray): ChromaFrames {
        val frames = if (signal.isEmpty()) 0 else 1 + (signal.size - 1) / hop
        val values = FloatArray(frames * 12)
        val energy = FloatArray(frames)
        for (f in 0 until frames) {
            fft.magnitudes(signal, f * hop - fft.size / 2, mags)
            semis.fill(0f)
            var e = 0.0
            var maxMag = 0f
            for (b in minBin..maxBin) { val m = mags[b]; e += m * m; if (m > maxMag) maxMag = m }
            val floor = maxMag * 0.01f
            for (b in minBin..maxBin) {
                val m = mags[b]
                if (m <= floor || m < mags[b - 1] || m <= mags[b + 1]) continue
                // Parabolic interpolation of the peak position on log magnitude.
                val a = ln(mags[b - 1] + 1e-9); val c = ln(m + 1e-9); val d = ln(mags[b + 1] + 1e-9)
                val den = a - 2 * c + d
                val offset = if (den < 0) (0.5 * (a - d) / den).coerceIn(-0.5, 0.5) else 0.0
                val midi = Midi.fromHz((b + offset) * sampleRate / fftSize)
                val nearest = midi.roundToInt()
                if (kotlin.math.abs(midi - nearest) > 0.35 || nearest < lowNote || nearest > highNote) continue
                val n = nearest - lowNote
                if (m > semis[n]) semis[n] = m
            }
            for (n in semis.indices) {
                val level = semis[n]
                if (level <= 0f) continue
                for (h in 2..HARMONICS) {
                    val t = n + HARMONIC_SEMITONES[h]
                    if (t >= semis.size) break
                    semis[t] = (semis[t] - level / h).coerceAtLeast(0f)
                }
            }
            for (n in semis.indices) {
                val v = semis[n]
                if (v > 0f) values[f * 12 + (n + lowNote).mod(12)] += ln(1.0 + 10.0 * v).toFloat()
            }
            energy[f] = e.toFloat()
        }
        return ChromaFrames(frames, values, energy, hop.toDouble() / sampleRate)
    }

    companion object {
        private const val HARMONICS = 6
        /** Semitone offset of harmonic h above the fundamental (index = h). */
        private val HARMONIC_SEMITONES = IntArray(HARMONICS + 1) { h -> if (h < 1) 0 else (12 * ln(h.toDouble()) / ln(2.0)).roundToInt() }

        /** Averages chroma between successive [boundaries] (frame indices), e.g. beats, then L2-normalises each segment. */
        fun segment(chroma: ChromaFrames, boundaries: IntArray): Pair<FloatArray, FloatArray> {
            val segs = (boundaries.size - 1).coerceAtLeast(0)
            val out = FloatArray(segs * 12)
            val energy = FloatArray(segs)
            for (s in 0 until segs) {
                val a = boundaries[s].coerceIn(0, chroma.frames)
                val b = boundaries[s + 1].coerceIn(a, chroma.frames)
                if (b <= a) continue
                for (f in a until b) {
                    for (pc in 0 until 12) out[s * 12 + pc] += chroma.values[f * 12 + pc]
                    energy[s] += chroma.energy[f]
                }
                energy[s] /= (b - a)
                normalise(out, s * 12)
            }
            return out to energy
        }

        fun normalise(v: FloatArray, offset: Int) {
            var n = 0.0
            for (i in 0 until 12) n += v[offset + i] * v[offset + i]
            val norm = sqrt(n)
            if (norm > 1e-9) for (i in 0 until 12) v[offset + i] = (v[offset + i] / norm).toFloat()
        }
    }
}
