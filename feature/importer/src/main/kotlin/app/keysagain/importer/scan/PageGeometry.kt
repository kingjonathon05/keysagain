package app.keysagain.importer.scan

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 8-bit grayscale image, row-major, 0 = black. */
class GrayImage(val width: Int, val height: Int, val pixels: ByteArray = ByteArray(width * height)) {
    init { require(pixels.size == width * height) }
    operator fun get(x: Int, y: Int): Int = pixels[y * width + x].toInt() and 0xFF
    operator fun set(x: Int, y: Int, v: Int) { pixels[y * width + x] = v.coerceIn(0, 255).toByte() }
}

/** Normalised crop rectangle (0..1). */
data class CropRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val isFull get() = left <= 0f && top <= 0f && right >= 1f && bottom >= 1f
    companion object { val FULL = CropRect(0f, 0f, 1f, 1f) }
}

/**
 * Page clean-up for printed music: Otsu binarisation, skew estimation by horizontal projection profiles
 * (staff lines make the profile sharpest at the true angle), and content bounds for auto-crop.
 */
object PageGeometry {

    fun otsuThreshold(img: GrayImage): Int {
        val hist = IntArray(256)
        for (b in img.pixels) hist[b.toInt() and 0xFF]++
        val total = img.pixels.size.toDouble()
        var sum = 0.0
        for (i in 0 until 256) sum += i * hist[i].toDouble()
        var sumB = 0.0; var wB = 0.0; var best = 0.0; var threshold = 128
        for (t in 0 until 256) {
            wB += hist[t]
            if (wB == 0.0) continue
            val wF = total - wB
            if (wF == 0.0) break
            sumB += t * hist[t].toDouble()
            val mB = sumB / wB; val mF = (sum - sumB) / wF
            val between = wB * wF * (mB - mF) * (mB - mF)
            if (between > best) { best = between; threshold = t }
        }
        return threshold
    }

    /** Coordinates of ink pixels (at or below the Otsu threshold), subsampled to at most [maxPoints]. */
    private fun inkPoints(img: GrayImage, maxPoints: Int): Pair<IntArray, IntArray> {
        val t = otsuThreshold(img)
        var count = 0
        for (b in img.pixels) if ((b.toInt() and 0xFF) <= t) count++
        val stride = (count / maxPoints).coerceAtLeast(1)
        val n = count / stride + 1
        val xs = IntArray(n); val ys = IntArray(n)
        var k = 0; var seen = 0
        for (y in 0 until img.height) for (x in 0 until img.width) {
            if (img[x, y] <= t) {
                if (seen % stride == 0 && k < n) { xs[k] = x; ys[k] = y; k++ }
                seen++
            }
        }
        return xs.copyOf(k) to ys.copyOf(k)
    }

    /**
     * Skew angle in degrees (positive = content rotated clockwise in the image; rotate by the negative to fix).
     * Searches ±[maxDeg] coarsely then refines; returns 0 when the page has too little ink to tell.
     */
    fun estimateSkewDegrees(img: GrayImage, maxDeg: Double = 10.0): Double {
        val (xs, ys) = inkPoints(img, 60_000)
        if (xs.size < 200) return 0.0
        val diag = kotlin.math.hypot(img.width.toDouble(), img.height.toDouble()).toInt() + 2
        val hist = IntArray(diag * 2)
        fun score(deg: Double): Double {
            val r = deg * PI / 180
            val s = sin(r); val c = cos(r)
            hist.fill(0)
            for (i in xs.indices) {
                // Row of the point after rotating the page by -deg.
                val row = (ys[i] * c - xs[i] * s).toInt() + diag
                if (row in hist.indices) hist[row]++
            }
            var e = 0.0
            for (h in hist) e += h.toDouble() * h
            return e
        }
        var best = 0.0; var bestScore = score(0.0)
        var step = 1.0
        var lo = -maxDeg; var hi = maxDeg
        repeat(3) {
            var a = lo
            while (a <= hi + 1e-9) {
                val sc = score(a)
                if (sc > bestScore) { bestScore = sc; best = a }
                a += step
            }
            lo = best - step; hi = best + step; step /= 5
        }
        return best
    }

    /** Bounding box of rows/columns whose ink density clears [minDensity], padded by [pad] (fractions of size). */
    fun contentBounds(img: GrayImage, minDensity: Double = 0.004, pad: Float = 0.03f): CropRect {
        val t = otsuThreshold(img)
        val rows = IntArray(img.height); val cols = IntArray(img.width)
        for (y in 0 until img.height) for (x in 0 until img.width) if (img[x, y] <= t) { rows[y]++; cols[x]++ }
        fun first(a: IntArray, len: Int): Int { for (i in a.indices) if (a[i] > len * minDensity) return i; return 0 }
        fun last(a: IntArray, len: Int): Int { for (i in a.indices.reversed()) if (a[i] > len * minDensity) return i; return a.size - 1 }
        // Ignore a dark border (table edge / page shadow) that touches the image edge: trim runs of near-solid rows/cols.
        val top = first(rows, img.width); val bottom = last(rows, img.width)
        val left = first(cols, img.height); val right = last(cols, img.height)
        if (bottom <= top || right <= left) return CropRect.FULL
        return CropRect(
            (left.toFloat() / img.width - pad).coerceAtLeast(0f),
            (top.toFloat() / img.height - pad).coerceAtLeast(0f),
            ((right + 1).toFloat() / img.width + pad).coerceAtMost(1f),
            ((bottom + 1).toFloat() / img.height + pad).coerceAtMost(1f),
        )
    }

    /** Contrast stretch to the 2nd–98th percentile, which makes faded photocopies easier for OMR. */
    fun normaliseContrast(img: GrayImage) {
        val hist = IntArray(256)
        for (b in img.pixels) hist[b.toInt() and 0xFF]++
        val n = img.pixels.size
        var acc = 0; var lo = 0; var hi = 255
        for (i in 0 until 256) { acc += hist[i]; if (acc >= n * 0.02) { lo = i; break } }
        acc = 0
        for (i in 255 downTo 0) { acc += hist[i]; if (acc >= n * 0.02) { hi = i; break } }
        if (hi - lo < 16) return
        val scale = 255.0 / (hi - lo)
        for (i in img.pixels.indices) {
            val v = img.pixels[i].toInt() and 0xFF
            img.pixels[i] = ((v - lo) * scale).toInt().coerceIn(0, 255).toByte()
        }
    }
}
