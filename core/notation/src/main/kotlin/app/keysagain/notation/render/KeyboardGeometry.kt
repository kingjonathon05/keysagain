package app.keysagain.notation.render

import app.keysagain.model.Pitch
import kotlin.math.max

/**
 * Piano key layout over a normalised width 0..1 (x) and height 0..1 (y, top to bottom).
 * White keys are equal width; black keys sit over the boundaries with the usual small offsets.
 * Lookups are array-based and allocation-free so they can run inside draw and touch handlers.
 */
internal class KeyboardGeometry(lowest: Int, highest: Int) {
    val low: Int = lowest.coerceIn(0, 127)
    val high: Int = max(low, highest.coerceIn(0, 127))
    val firstWhite: Int = if (Pitch.isBlack(low)) low - 1 else low
    val lastWhite: Int = if (Pitch.isBlack(high)) (high + 1).coerceAtMost(127) else high
    val whiteCount: Int
    /** Normalised left/right edges per MIDI note; NaN when the key is not drawn. */
    val left = FloatArray(128) { Float.NaN }
    val right = FloatArray(128) { Float.NaN }
    val isBlack = BooleanArray(128) { Pitch.isBlack(it) }
    val whiteWidth: Float
    val blackWidth: Float

    init {
        var count = 0
        for (n in firstWhite..lastWhite) if (!isBlack[n]) count++
        whiteCount = max(1, count)
        whiteWidth = 1f / whiteCount
        blackWidth = whiteWidth * BLACK_WIDTH
        var i = 0
        for (n in firstWhite..lastWhite) {
            if (isBlack[n]) continue
            left[n] = i * whiteWidth
            right[n] = (i + 1) * whiteWidth
            i++
        }
        for (n in low..high) {
            if (!isBlack[n]) continue
            val boundary = right[n - 1]
            if (boundary.isNaN()) continue
            val center = boundary + OFFSET[n % 12] * whiteWidth
            left[n] = center - blackWidth / 2
            right[n] = center + blackWidth / 2
        }
    }

    fun contains(note: Int) = note in 0..127 && !left[note].isNaN()

    /** Note under the normalised point, or -1. Black keys win in their upper part. */
    fun keyAt(x: Float, y: Float): Int {
        if (x < 0f || x >= 1f || y < 0f || y > 1f) return -1
        if (y < BLACK_HEIGHT) {
            for (n in low..high) if (isBlack[n] && !left[n].isNaN() && x >= left[n] && x < right[n]) return n
        }
        // White key index is direct.
        val idx = (x / whiteWidth).toInt().coerceIn(0, whiteCount - 1)
        var i = 0
        for (n in firstWhite..lastWhite) {
            if (isBlack[n]) continue
            if (i == idx) return n
            i++
        }
        return -1
    }

    companion object {
        const val BLACK_WIDTH = 0.6f
        const val BLACK_HEIGHT = 0.62f
        /** Black-key centre offset from the white-key boundary, in white-key widths. */
        private val OFFSET = floatArrayOf(0f, -0.08f, 0f, 0.08f, 0f, 0f, -0.1f, 0f, 0f, 0f, 0.1f, 0f)
    }
}
