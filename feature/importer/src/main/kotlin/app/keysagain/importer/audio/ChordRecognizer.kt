package app.keysagain.importer.audio

import app.keysagain.importer.leadsheet.ChordSymbols
import app.keysagain.importer.leadsheet.ParsedChord
import kotlin.math.sqrt

/**
 * Chord estimation by chroma template matching with Viterbi smoothing.
 *
 * Each state is a (root, quality) template; one extra state is "no chord". Emissions are cosine similarities
 * between a segment's chroma and the template (minus a small prior that favours plain triads); transitions
 * charge [switchPenalty] for every chord change, which removes one-beat flickers.
 */
class ChordRecognizer(
    private val sharpness: Double = 20.0,
    private val switchPenalty: Double = 4.0,
    /** Segments quieter than this fraction of the median energy are "no chord". */
    private val silenceRatio: Double = 0.02,
) {
    data class Quality(val suffix: String, val intervals: IntArray, val prior: Double)

    val qualities = listOf(
        Quality("", intArrayOf(0, 4, 7), 0.0),
        Quality("m", intArrayOf(0, 3, 7), 0.0),
        Quality("7", intArrayOf(0, 4, 7, 10), 0.035),
        Quality("m7", intArrayOf(0, 3, 7, 10), 0.035),
        Quality("maj7", intArrayOf(0, 4, 7, 11), 0.045),
        Quality("dim", intArrayOf(0, 3, 6), 0.06),
        Quality("sus4", intArrayOf(0, 5, 7), 0.06),
    )

    private val states = qualities.size * 12
    val noChordState = states
    private val templates = FloatArray(states * 12).also { t ->
        for ((qi, q) in qualities.withIndex()) for (root in 0 until 12) {
            val s = qi * 12 + root
            q.intervals.forEachIndexed { i, iv ->
                // Root and third carry the identity of the chord; extensions weigh less.
                t[s * 12 + (root + iv) % 12] = when (i) { 0 -> 1.0f; 1 -> 0.9f; 2 -> 0.8f; else -> 0.6f }
            }
            ChromaExtractor.normalise(t, s * 12)
        }
    }

    fun stateChord(state: Int, preferFlats: Boolean = false): ParsedChord? {
        if (state >= states) return null
        val q = qualities[state / 12]
        val root = state % 12
        val symbol = ChordSymbols.name(root, preferFlats) + q.suffix
        return ChordSymbols.parse(symbol)
    }

    /** Raw template score for one normalised chroma vector (exposed for tests). */
    fun similarity(chroma: FloatArray, offset: Int, state: Int): Double {
        var dot = 0.0
        for (i in 0 until 12) dot += chroma[offset + i] * templates[state * 12 + i]
        return dot - qualities[state / 12].prior
    }

    /** Best state per segment. [chroma] is segments x 12 (L2-normalised rows), [energy] per segment. */
    fun decode(chroma: FloatArray, energy: FloatArray): IntArray {
        val n = energy.size
        if (n == 0) return IntArray(0)
        val total = states + 1
        val median = energy.copyOf().also { it.sort() }[n / 2].toDouble()
        val silent = BooleanArray(n) { energy[it] <= median * silenceRatio || !hasSignal(chroma, it) }
        val emit = DoubleArray(total)
        var score = DoubleArray(total)
        var next = DoubleArray(total)
        val back = Array(n) { IntArray(total) }
        for (t in 0 until n) {
            for (s in 0 until states) emit[s] = if (silent[t]) 0.0 else sharpness * similarity(chroma, t * 12, s)
            emit[noChordState] = if (silent[t]) sharpness else sharpness * 0.45
            if (t == 0) { for (s in 0 until total) score[s] = emit[s]; continue }
            // Best previous state overall (for switching) — O(S) per step instead of O(S^2).
            var bestPrev = 0
            for (s in 1 until total) if (score[s] > score[bestPrev]) bestPrev = s
            for (s in 0 until total) {
                val stay = score[s]
                val switch = score[bestPrev] - switchPenalty
                if (stay >= switch || bestPrev == s) { next[s] = stay + emit[s]; back[t][s] = s }
                else { next[s] = switch + emit[s]; back[t][s] = bestPrev }
            }
            val tmp = score; score = next; next = tmp
        }
        val path = IntArray(n)
        var s = 0
        for (i in 1 until total) if (score[i] > score[s]) s = i
        for (t in n - 1 downTo 0) { path[t] = s; s = back[t][s] }
        return path
    }

    private fun hasSignal(chroma: FloatArray, seg: Int): Boolean {
        var n = 0.0
        for (i in 0 until 12) n += chroma[seg * 12 + i] * chroma[seg * 12 + i]
        return sqrt(n) > 0.5
    }
}
