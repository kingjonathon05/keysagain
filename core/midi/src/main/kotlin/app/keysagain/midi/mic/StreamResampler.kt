package app.keysagain.midi.mic

/**
 * Streaming resampler to the detector rate (22050 Hz) for devices that won't record at that rate. A two-pole
 * low-pass tames aliasing before linear interpolation, which is plenty for pitch detection. Allocation free.
 */
class StreamResampler(private val inRate: Int, private val outRate: Int) {
    private val step = inRate.toDouble() / outRate
    private var pos = 0.0          // fractional read position relative to [prev]
    private var prev = 0f
    private var lp1 = 0f
    private var lp2 = 0f
    private val alpha: Float = run {
        val cutoff = 0.45 * outRate
        val x = Math.exp(-2.0 * Math.PI * cutoff / inRate)
        (1 - x).toFloat()
    }
    val isIdentity get() = inRate == outRate

    /** Converts [count] input samples; writes into [out] from 0 and returns how many output samples were made. */
    fun process(input: FloatArray, count: Int, out: FloatArray): Int {
        if (isIdentity) { System.arraycopy(input, 0, out, 0, count); return count }
        var produced = 0
        for (i in 0 until count) {
            lp1 += alpha * (input[i] - lp1)
            lp2 += alpha * (lp1 - lp2)
            val cur = lp2
            // Emit every output sample that falls between prev (t = -1) and cur (t = 0).
            while (pos < 1.0) {
                if (produced < out.size) out[produced++] = prev + (cur - prev) * pos.toFloat()
                pos += step
            }
            pos -= 1.0
            prev = cur
        }
        return produced
    }

    /** Maps an output sample index to the input frame index it came from. */
    fun inputFrameFor(outputIndex: Long): Long = if (isIdentity) outputIndex else (outputIndex * step).toLong()
}
