package app.keysagain.importer.audio

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/** Tempo in quarter-note BPM and the time of the first beat (seconds), plus the beat grid it implies. */
data class TempoEstimate(val bpm: Double, val firstBeatSec: Double, val confidence: Double) {
    val secondsPerBeat get() = 60.0 / bpm
    fun beatTimes(durationSec: Double): DoubleArray {
        // Extend backwards so pickup notes before the first strong beat still land on the grid.
        var start = firstBeatSec
        while (start - secondsPerBeat >= 0) start -= secondsPerBeat
        val n = ((durationSec - start) / secondsPerBeat).toInt() + 2
        return DoubleArray(n.coerceAtLeast(2)) { start + it * secondsPerBeat }
    }
}

/**
 * Global tempo from the autocorrelation of a spectral-flux onset envelope, weighted toward ~110 BPM
 * (log-Gaussian prior) to avoid octave errors; beat phase is the offset whose comb collects the most onset energy.
 */
class TempoEstimator(private val sampleRate: Int, fftSize: Int = 1024, private val hop: Int = 512) {
    private val fft = Fft(fftSize)

    val framesPerSecond get() = sampleRate.toDouble() / hop

    fun onsetEnvelope(signal: FloatArray): FloatArray {
        val bins = fft.size / 2 + 1
        var prev = FloatArray(bins)
        var cur = FloatArray(bins)
        val frames = if (signal.isEmpty()) 0 else 1 + (signal.size - 1) / hop
        val env = FloatArray(frames)
        for (f in 0 until frames) {
            fft.magnitudes(signal, f * hop - fft.size / 2, cur)
            var flux = 0.0
            for (b in 1 until bins) {
                val v = ln(1.0 + 100.0 * cur[b])
                cur[b] = v.toFloat()
                val d = v - prev[b]
                if (d > 0) flux += d
            }
            env[f] = flux.toFloat()
            val t = prev; prev = cur; cur = t
        }
        // Remove the slowly varying part (local mean) and half-wave rectify.
        val w = (framesPerSecond * 0.5).roundToInt().coerceAtLeast(1)
        val prefix = DoubleArray(frames + 1)
        for (i in 0 until frames) prefix[i + 1] = prefix[i] + env[i]
        val out = FloatArray(frames)
        for (i in 0 until frames) {
            val a = max(0, i - w); val b = minOf(frames, i + w + 1)
            out[i] = max(0.0, env[i] - (prefix[b] - prefix[a]) / (b - a)).toFloat()
        }
        return out
    }

    fun estimate(signal: FloatArray, minBpm: Double = 60.0, maxBpm: Double = 180.0): TempoEstimate? =
        estimateFromEnvelope(onsetEnvelope(signal), minBpm, maxBpm)

    fun estimateFromEnvelope(env: FloatArray, minBpm: Double = 60.0, maxBpm: Double = 180.0): TempoEstimate? {
        val fps = framesPerSecond
        val minLag = (60.0 / maxBpm * fps).toInt().coerceAtLeast(1)
        val maxLag = (60.0 / minBpm * fps).toInt() + 1
        if (env.size < maxLag * 3) return null
        var energy = 0.0
        for (v in env) energy += v * v
        if (energy <= 1e-9) return null
        var bestLag = -1
        var bestScore = 0.0
        val acf = DoubleArray(maxLag + 2)
        for (lag in minLag..maxLag + 1) {
            var s = 0.0
            for (i in lag until env.size) s += env[i] * env[i - lag]
            acf[lag] = s / (env.size - lag)
        }
        for (lag in minLag..maxLag) {
            // Peak-pick with parabolic neighbourhood and include the double lag (bar-level evidence).
            val bpm = 60.0 * fps / lag
            val prior = exp(-0.5 * Math.pow(ln(bpm / 110.0) / ln(2.0) / 0.9, 2.0))
            val twice = if (2 * lag <= maxLag + 1) acf[2 * lag] * 0.5 else 0.0
            val score = (acf[lag] + twice) * prior
            if (score > bestScore) { bestScore = score; bestLag = lag }
        }
        if (bestLag < 0) return null
        // Parabolic refinement for sub-frame precision.
        val l = bestLag
        val y0 = acf[(l - 1).coerceAtLeast(minLag)]; val y1 = acf[l]; val y2 = acf[(l + 1).coerceAtMost(maxLag + 1)]
        val denom = y0 - 2 * y1 + y2
        val refined = if (denom < 0) l + 0.5 * (y0 - y2) / denom else l.toDouble()
        val period = refined.coerceIn(l - 0.5, l + 0.5)
        // Phase: comb sum at each candidate offset.
        var bestPhase = 0
        var bestPhaseScore = -1.0
        for (phase in 0 until l) {
            var s = 0.0
            var pos = phase.toDouble()
            while (pos < env.size) { s += env[pos.roundToInt().coerceAtMost(env.size - 1)]; pos += period }
            if (s > bestPhaseScore) { bestPhaseScore = s; bestPhase = phase }
        }
        val confidence = (acf[l] / (energy / env.size)).coerceIn(0.0, 1.0)
        return TempoEstimate(60.0 * fps / period, bestPhase / fps, confidence)
    }
}
