package app.keysagain.importer.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Growable float buffer without boxing. */
class FloatArrayBuilder(initial: Int = 1 shl 16) {
    private var data = FloatArray(initial.coerceAtLeast(16))
    var size = 0; private set

    fun add(v: Float) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }

    fun toArray(): FloatArray = data.copyOf(size)
}

/**
 * Radix-2 FFT with preallocated tables and work buffers; [magnitudes] does no allocation, so it is safe to call
 * per frame. Not thread-safe: use one instance per thread.
 */
class Fft(val size: Int) {
    init { require(size >= 2 && size and (size - 1) == 0) { "FFT size must be a power of two" } }

    private val cosT = DoubleArray(size / 2) { cos(-2 * PI * it / size) }
    private val sinT = DoubleArray(size / 2) { sin(-2 * PI * it / size) }
    private val rev = IntArray(size).also { r ->
        val bits = Integer.numberOfTrailingZeros(size)
        for (i in 0 until size) r[i] = Integer.reverse(i) ushr (32 - bits)
    }
    private val re = DoubleArray(size)
    private val im = DoubleArray(size)
    val window = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / size)).toFloat() } // Hann

    /** Windowed magnitude spectrum of [signal] starting at [offset] (zero-padded past the end) into [out] (size/2+1). */
    fun magnitudes(signal: FloatArray, offset: Int, out: FloatArray) {
        for (i in 0 until size) {
            val j = offset + i
            val v = if (j in signal.indices) signal[j] * window[i] else 0f
            val k = rev[i]
            re[k] = v.toDouble(); im[k] = 0.0
        }
        transform()
        val n = min(out.size, size / 2 + 1)
        for (i in 0 until n) out[i] = sqrt(re[i] * re[i] + im[i] * im[i]).toFloat()
    }

    private fun transform() {
        var len = 2
        while (len <= size) {
            val half = len / 2
            val step = size / len
            var i = 0
            while (i < size) {
                var k = 0
                for (j in i until i + half) {
                    val wr = cosT[k]; val wi = sinT[k]
                    val xr = re[j + half] * wr - im[j + half] * wi
                    val xi = re[j + half] * wi + im[j + half] * wr
                    re[j + half] = re[j] - xr; im[j + half] = im[j] - xi
                    re[j] += xr; im[j] += xi
                    k += step
                }
                i += len
            }
            len = len shl 1
        }
    }
}

/**
 * Streaming band-limited resampler (windowed-sinc with a precomputed kernel table). Feed decoded chunks with
 * [push] and finish with [flush]; output goes to [out]. Anti-aliases when downsampling.
 */
class Resampler(private val srcRate: Int, private val dstRate: Int, private val out: FloatArrayBuilder, private val halfTaps: Int = 16) {
    private val passthrough = srcRate == dstRate
    private val step = srcRate.toDouble() / dstRate
    private val cutoff = min(1.0, dstRate.toDouble() / srcRate) * 0.92
    private val phases = 128
    private val table = FloatArray(2 * halfTaps * phases + 2).also { t ->
        for (i in t.indices) {
            val d = i.toDouble() / phases - halfTaps
            val x = PI * cutoff * d
            val sinc = if (d == 0.0) 1.0 else sin(x) / x
            val w = if (kotlin.math.abs(d) >= halfTaps) 0.0 else 0.42 + 0.5 * cos(PI * d / halfTaps) + 0.08 * cos(2 * PI * d / halfTaps)
            t[i] = (cutoff * sinc * w).toFloat()
        }
    }
    private var buf = FloatArray(1 shl 15)
    private var bufLen = halfTaps // leading zeros so the first outputs have full history
    private var bufStart = -halfTaps.toLong()
    private var nextPos = 0.0

    fun push(src: FloatArray, n: Int) {
        if (passthrough) { for (i in 0 until n) out.add(src[i]); return }
        if (bufLen + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, bufLen + n))
        System.arraycopy(src, 0, buf, bufLen, n)
        bufLen += n
        drain()
    }

    fun flush() {
        if (passthrough) return
        val zeros = FloatArray(2 * halfTaps)
        push(zeros, zeros.size)
    }

    private fun drain() {
        val end = bufStart + bufLen
        while (true) {
            val base = floor(nextPos).toLong()
            if (base + halfTaps >= end) break
            val frac = nextPos - base
            var acc = 0.0
            // Taps k = base-halfTaps+1 .. base+halfTaps; distance d = nextPos - k.
            for (k in (base - halfTaps + 1)..(base + halfTaps)) {
                val d = nextPos - k
                val ti = (d + halfTaps) * phases
                val i0 = ti.toInt()
                val f = (ti - i0).toFloat()
                val h = table[i0] + (table[i0 + 1] - table[i0]) * f
                acc += buf[(k - bufStart).toInt()] * h
            }
            if (frac < 0) break
            out.add(acc.toFloat())
            nextPos += step
        }
        // Drop consumed history.
        val keepFrom = floor(nextPos).toLong() - halfTaps
        val drop = (keepFrom - bufStart).toInt().coerceIn(0, bufLen)
        if (drop > 0) {
            System.arraycopy(buf, drop, buf, 0, bufLen - drop)
            bufLen -= drop
            bufStart += drop
        }
    }

    companion object {
        fun resample(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
            val out = FloatArrayBuilder((input.size.toLong() * dstRate / srcRate + 64).toInt())
            val r = Resampler(srcRate, dstRate, out)
            r.push(input, input.size); r.flush()
            return out.toArray()
        }
    }
}

object Midi {
    fun hz(note: Double): Double = 440.0 * Math.pow(2.0, (note - 69) / 12.0)
    fun fromHz(hz: Double): Double = 69 + 12 * (Math.log(hz / 440.0) / Math.log(2.0))
}
