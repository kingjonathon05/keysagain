package app.keysagain.importer.audio

import app.keysagain.model.Mode
import kotlin.math.sqrt

data class KeyEstimate(val tonic: Int, val mode: Mode, val correlation: Double) {
    /** Key-signature fifths (-7..7). Minor keys use their relative major's signature. */
    val fifths: Int get() = KeyEstimator.fifthsFor(tonic, mode)
}

/** Krumhansl–Schmuckler key finding on a 12-bin pitch-class profile (chroma sum or chord-tone histogram). */
object KeyEstimator {
    private val MAJOR = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val MINOR = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)
    // Major-key fifths by tonic pitch class (flats preferred for Db, Eb, Gb, Ab, Bb).
    private val MAJOR_FIFTHS = intArrayOf(0, -5, 2, -3, 4, -1, -6, 1, -4, 3, -2, 5)

    fun estimate(profile: DoubleArray): KeyEstimate? {
        require(profile.size == 12)
        if (profile.sum() <= 1e-9) return null
        var best: KeyEstimate? = null
        for (tonic in 0 until 12) {
            for (mode in Mode.entries) {
                val tpl = if (mode == Mode.MAJOR) MAJOR else MINOR
                val r = correlation(profile, tpl, tonic)
                if (best == null || r > best.correlation) best = KeyEstimate(tonic, mode, r)
            }
        }
        return best
    }

    fun fifthsFor(tonic: Int, mode: Mode): Int = MAJOR_FIFTHS[(if (mode == Mode.MAJOR) tonic else tonic + 3).mod(12)]

    /** Parses "G", "Bb", "F#m", "E minor", "Ebmaj". */
    fun parseKey(text: String): KeyEstimate? {
        val t = text.trim()
        val m = Regex("""^([A-Ga-g])([#b♯♭]?)\s*(m|min|minor|maj|major|M)?$""").matchEntire(t) ?: return null
        var pc = intArrayOf(9, 11, 0, 2, 4, 5, 7)[m.groupValues[1].uppercase()[0] - 'A']
        when (m.groupValues[2]) { "#", "♯" -> pc += 1; "b", "♭" -> pc -= 1 }
        val minor = m.groupValues[3].let { it == "m" || it == "min" || it == "minor" }
        return KeyEstimate(pc.mod(12), if (minor) Mode.MINOR else Mode.MAJOR, 1.0)
    }

    private fun correlation(x: DoubleArray, tpl: DoubleArray, shift: Int): Double {
        val mx = x.average(); val mt = tpl.average()
        var num = 0.0; var dx = 0.0; var dt = 0.0
        for (i in 0 until 12) {
            val a = x[(i + shift) % 12] - mx
            val b = tpl[i] - mt
            num += a * b; dx += a * a; dt += b * b
        }
        val den = sqrt(dx * dt)
        return if (den <= 0) 0.0 else num / den
    }
}
