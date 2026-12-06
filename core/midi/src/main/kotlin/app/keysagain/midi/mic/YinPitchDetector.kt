package app.keysagain.midi.mic

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * YIN monophonic pitch detector (de Cheveigné & Kawahara, 2002): difference function, cumulative mean
 * normalised difference, absolute threshold, parabolic interpolation. All buffers are allocated once; [process]
 * is allocation free and is called once per hop on the mic thread.
 */
class YinPitchDetector(
    val sampleRate: Int,
    /** Integration window W in samples. */
    val windowSize: Int = 512,
    minFrequency: Double = 50.0,
    maxFrequency: Double = 4300.0,
    private val threshold: Float = 0.15f,
) {
    val tauMax: Int = minOf(windowSize, ceil(sampleRate / minFrequency).toInt())
    private val tauMin: Int = maxOf(2, floor(sampleRate / maxFrequency).toInt())
    /** Samples [process] reads per call. */
    val bufferSize: Int = windowSize + tauMax + 1

    private val diff = FloatArray(tauMax + 2)
    private val raw = FloatArray(tauMax + 2)

    /** Detected fundamental in Hz, or -1 when unvoiced. */
    var pitchHz: Double = -1.0
        private set
    /** 1 - CMND at the chosen lag: ~1 for a clean periodic signal, low for noise. */
    var clarity: Double = 0.0
        private set
    var rms: Double = 0.0
        private set
    val rmsDb: Double get() = if (rms <= 1e-9) -180.0 else 20 * log10(rms)

    /** Analyses [bufferSize] samples starting at [offset]. Returns true when a pitch was found. */
    fun process(x: FloatArray, offset: Int = 0): Boolean {
        val w = windowSize
        // Level of the newest W samples, so onsets are seen as soon as they arrive.
        var energy = 0.0
        val newest = offset + bufferSize - w
        for (j in 0 until w) { val v = x[newest + j]; energy += v * v }
        rms = sqrt(energy / w)
        if (rms < 1e-5) { pitchHz = -1.0; clarity = 0.0; return false }

        // Difference function d(tau).
        for (tau in 1..tauMax) {
            var sum = 0f
            val o = offset + tau
            for (j in 0 until w) {
                val d = x[offset + j] - x[o + j]
                sum += d * d
            }
            diff[tau] = sum
            raw[tau] = sum
        }
        // Cumulative mean normalised difference d'(tau).
        diff[0] = 1f
        var running = 0f
        for (tau in 1..tauMax) {
            running += diff[tau]
            diff[tau] = if (running <= 0f) 1f else diff[tau] * tau / running
        }
        // Absolute threshold: first dip below it, then walk down to its local minimum.
        var tau = tauMin
        var found = -1
        while (tau < tauMax) {
            if (diff[tau] < threshold) {
                while (tau + 1 < tauMax && diff[tau + 1] < diff[tau]) tau++
                found = tau
                break
            }
            tau++
        }
        if (found < 0) {
            // No dip under the threshold: accept the global minimum only if it is reasonably periodic.
            var best = tauMin
            for (t in tauMin until tauMax) if (diff[t] < diff[best]) best = t
            if (diff[best] > 0.35f) { pitchHz = -1.0; clarity = 1.0 - diff[best]; return false }
            found = best
        }
        val refined = parabolic(found)
        clarity = (1.0 - diff[found]).coerceIn(0.0, 1.0)
        pitchHz = sampleRate / refined
        return true
    }

    /** Parabolic interpolation on the raw difference function (less biased than on d' at short lags). */
    private fun parabolic(t: Int): Double {
        if (t <= 1 || t >= tauMax) return t.toDouble()
        val a = raw[t - 1].toDouble()
        val b = raw[t].toDouble()
        val c = raw[t + 1].toDouble()
        val denom = a - 2 * b + c
        if (denom == 0.0) return t.toDouble()
        val shift = 0.5 * (a - c) / denom
        return t + shift.coerceIn(-1.0, 1.0)
    }

    companion object {
        fun midiFromHz(hz: Double): Double = 69.0 + 12.0 * (Math.log(hz / 440.0) / Math.log(2.0))
    }
}
