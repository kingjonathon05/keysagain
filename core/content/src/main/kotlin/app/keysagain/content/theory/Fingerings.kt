package app.keysagain.content.theory

import app.keysagain.model.Hand
import app.keysagain.model.Pitch

/**
 * Standard piano fingerings (1 = thumb .. 5 = little finger).
 *
 * Scales use the conventional tables (as printed in AMEB/ABRSM scale books) for every major and
 * harmonic-minor key, expressed as the finger on each scale degree while passing through the middle
 * of a run, plus the usual adjustments at the ends of the run (5 at the top of the right hand or the
 * bottom of the left hand when the table puts the thumb there; 2 to start Bb-type right hands).
 * Natural minors reuse the harmonic-minor table (the thumb stays on white keys in all 12 keys).
 *
 * Arpeggios use the standard rule set: the thumb goes on the first white chord tone in the cycle
 * (the starting note when it is white), the finger before the thumb crossing is 3 when the group
 * spans a 5th or less and 4 when it spans more, and the extreme notes take 5.
 */
object Fingerings {
    private val C_TYPE_RH = intArrayOf(1, 2, 3, 1, 2, 3, 4)
    private val C_TYPE_LH = intArrayOf(1, 4, 3, 2, 1, 3, 2)
    private val FLAT_LH = intArrayOf(3, 2, 1, 4, 3, 2, 1)

    /** Major scale fingers by degree, keyed by tonic pitch class. */
    private val MAJOR_RH: Map<Int, IntArray> = mapOf(
        0 to C_TYPE_RH, 7 to C_TYPE_RH, 2 to C_TYPE_RH, 9 to C_TYPE_RH, 4 to C_TYPE_RH, 11 to C_TYPE_RH,
        6 to intArrayOf(2, 3, 4, 1, 2, 3, 1),
        1 to intArrayOf(2, 3, 1, 2, 3, 4, 1),
        8 to intArrayOf(3, 4, 1, 2, 3, 1, 2),
        3 to intArrayOf(3, 1, 2, 3, 4, 1, 2),
        10 to intArrayOf(4, 1, 2, 3, 1, 2, 3),
        5 to intArrayOf(1, 2, 3, 4, 1, 2, 3),
    )
    private val MAJOR_LH: Map<Int, IntArray> = mapOf(
        0 to C_TYPE_LH, 7 to C_TYPE_LH, 2 to C_TYPE_LH, 9 to C_TYPE_LH, 4 to C_TYPE_LH, 5 to C_TYPE_LH,
        11 to intArrayOf(1, 3, 2, 1, 4, 3, 2),
        6 to intArrayOf(4, 3, 2, 1, 3, 2, 1),
        1 to FLAT_LH, 8 to FLAT_LH, 3 to FLAT_LH, 10 to FLAT_LH,
    )
    private val MINOR_RH: Map<Int, IntArray> = mapOf(
        9 to C_TYPE_RH, 4 to C_TYPE_RH, 2 to C_TYPE_RH, 7 to C_TYPE_RH, 0 to C_TYPE_RH, 11 to C_TYPE_RH,
        6 to intArrayOf(3, 4, 1, 2, 3, 1, 2),
        1 to intArrayOf(3, 4, 1, 2, 3, 1, 2),
        8 to intArrayOf(3, 4, 1, 2, 3, 1, 2),
        3 to intArrayOf(3, 1, 2, 3, 4, 1, 2),
        10 to intArrayOf(4, 1, 2, 3, 1, 2, 3),
        5 to intArrayOf(1, 2, 3, 4, 1, 2, 3),
    )
    private val MINOR_LH: Map<Int, IntArray> = mapOf(
        9 to C_TYPE_LH, 4 to C_TYPE_LH, 2 to C_TYPE_LH, 7 to C_TYPE_LH, 0 to C_TYPE_LH, 5 to C_TYPE_LH,
        11 to intArrayOf(1, 3, 2, 1, 4, 3, 2),
        6 to intArrayOf(4, 3, 2, 1, 3, 2, 1),
        1 to FLAT_LH,
        8 to FLAT_LH,
        3 to intArrayOf(2, 1, 4, 3, 2, 1, 3),
        10 to intArrayOf(2, 1, 3, 2, 1, 4, 3),
    )

    /**
     * Finger on each scale degree (index 0..6) while passing through the middle of a run. Natural minors use the
     * harmonic-minor table unless that would put a thumb on a black key (e.g. F# in G# minor), in which case they
     * take the relative major's fingering, which has the same notes.
     */
    fun scaleTable(key: MusicKey, hand: Hand, type: ScaleType = key.defaultScale): IntArray {
        if (key.isMajor) return (if (hand == Hand.RIGHT) MAJOR_RH else MAJOR_LH).getValue(key.tonic)
        val harmonic = (if (hand == Hand.RIGHT) MINOR_RH else MINOR_LH).getValue(key.tonic)
        if (type != ScaleType.NATURAL_MINOR) return harmonic
        val pcs = key.scalePitchClasses(ScaleType.NATURAL_MINOR)
        if ((0..6).none { harmonic[it] == 1 && Pitch.isBlack(pcs[it]) }) return harmonic
        val major = (if (hand == Hand.RIGHT) MAJOR_RH else MAJOR_LH).getValue(key.relative().tonic)
        return IntArray(7) { major[(it + 5) % 7] }
    }

    /**
     * Fingers for a scale run. [pitches] are the notes in playing order (e.g. up then down) and
     * [degrees] their 0-based scale degrees (any octave). Applies the end-of-run adjustments at
     * turning points and at the first and last note.
     */
    fun scale(pitches: IntArray, degrees: IntArray, key: MusicKey, hand: Hand, type: ScaleType = key.defaultScale): IntArray {
        val table = scaleTable(key, hand, type)
        val f = IntArray(pitches.size) { table[Math.floorMod(degrees[it], 7)] }
        adjustExtremes(pitches, f, hand)
        return f
    }

    private fun adjustExtremes(pitches: IntArray, f: IntArray, hand: Hand) {
        val n = pitches.size
        if (n < 2) return
        val orig = f.copyOf()
        for (i in 0 until n) {
            val prev = if (i > 0) pitches[i - 1] else null
            val next = if (i < n - 1) pitches[i + 1] else null
            val neighbourIdx = if (i > 0) i - 1 else i + 1
            val isMax = (prev == null || prev < pitches[i]) && (next == null || next < pitches[i])
            val isMin = (prev == null || prev > pitches[i]) && (next == null || next > pitches[i])
            if (hand == Hand.RIGHT && isMax && orig[i] == 1) f[i] = (orig[neighbourIdx] + 1).coerceAtMost(5)
            if (hand == Hand.LEFT && isMin && orig[i] == 1) f[i] = (orig[neighbourIdx] + 1).coerceAtMost(5)
            if (hand == Hand.RIGHT && isMin && orig[i] == 4 && orig[neighbourIdx] == 1) f[i] = 2
        }
    }

    /** Standard chromatic-scale fingering: 3 on black keys, thumb on white, 2 on F/C (RH) or E/B (LH) next to a white neighbour. */
    fun chromatic(pitches: IntArray, hand: Hand): IntArray = IntArray(pitches.size) { i ->
        val p = pitches[i]
        val pc = Math.floorMod(p, 12)
        val atStartOrEnd = i == 0 || i == pitches.size - 1
        when {
            Pitch.isBlack(p) -> 3
            hand == Hand.RIGHT && (pc == 5 || pc == 0) && !atStartOrEnd -> 2
            hand == Hand.LEFT && (pc == 4 || pc == 11) && !atStartOrEnd -> 2
            else -> 1
        }
    }

    /**
     * Arpeggio fingering. [pitches] in playing order (ascending then optionally descending), [cycle] the chord's
     * pitch classes in arpeggio order starting from the lowest note (e.g. C E G, or E G C for a first inversion).
     */
    fun arpeggio(pitches: IntArray, cycle: IntArray, hand: Hand): IntArray {
        val n = cycle.size
        require(n == 3 || n == 4) { "Arpeggio cycle must have 3 or 4 notes" }
        val thumbIdx = (0 until n).firstOrNull { !Pitch.isBlack(cycle[it]) } ?: 0
        val thumbPc = cycle[thumbIdx]
        fun pos(pc: Int): Int = Math.floorMod(cycle.indexOf(pc) - thumbIdx, n)
        fun up(from: Int, to: Int): Int = Math.floorMod(to - from, 12)
        val pattern = IntArray(n) { k ->
            val pc = cycle[(thumbIdx + k) % n]
            if (hand == Hand.RIGHT) when (k) {
                0 -> 1
                1 -> 2
                2 -> if (n == 3) (if (up(thumbPc, pc) <= 7) 3 else 4) else 3
                else -> 4
            } else when {
                k == 0 -> 1
                n == 3 && k == 1 -> if (up(pc, thumbPc) <= 7) 3 else 4
                n == 3 -> 2
                else -> 5 - k // k=1 -> 4, k=2 -> 3, k=3 -> 2
            }
        }
        // Ascending pass: map each pitch to a finger; descending reuses the same finger per pitch.
        val top = pitches.indices.maxByOrNull { pitches[it] } ?: return IntArray(0)
        val bottom = pitches.min()
        val byPitch = HashMap<Int, Int>()
        val asc = (0..top).map { pitches[it] }.distinct().sorted()
        val firstThumb = asc.indexOfFirst { Math.floorMod(it, 12) == thumbPc }
        asc.forEachIndexed { i, p ->
            var f = pattern[pos(Math.floorMod(p, 12))]
            if (hand == Hand.RIGHT && firstThumb == 1 && i == 0) f = 2
            if (hand == Hand.RIGHT && p == asc.last() && f == 1) f = 5
            if (hand == Hand.LEFT && p == bottom && f == 1) f = 5
            byPitch[p] = f
        }
        return IntArray(pitches.size) { i ->
            byPitch[pitches[i]] ?: run {
                // Notes only reached on the way down (not in the ascending pass) use the cycle pattern.
                val f = pattern[pos(Math.floorMod(pitches[i], 12))]
                if (hand == Hand.LEFT && pitches[i] == bottom && f == 1) 5 else f
            }
        }
    }

    /** Fingers for a block chord (ascending pitches): triads RH 1-3-5 / 1-2-5, LH 5-3-1 / 5-2-1; 4-note chords RH 1-2-3-5, LH 5-3-2-1. */
    fun blockChord(pitches: IntArray, hand: Hand): IntArray = when (pitches.size) {
        1 -> intArrayOf(if (hand == Hand.RIGHT) 1 else 5)
        2 -> {
            val span = pitches[1] - pitches[0]
            if (hand == Hand.RIGHT) intArrayOf(1, if (span >= 7) 5 else if (span >= 5) 4 else if (span >= 3) 3 else 2)
            else intArrayOf(if (span >= 7) 5 else if (span >= 5) 4 else if (span >= 3) 3 else 2, 1)
        }
        3 -> {
            val lower = pitches[1] - pitches[0]
            val upper = pitches[2] - pitches[1]
            if (hand == Hand.RIGHT) intArrayOf(1, if (upper >= 5) 2 else 3, 5)
            else intArrayOf(5, if (lower >= 5) 2 else 3, 1)
        }
        4 -> if (hand == Hand.RIGHT) intArrayOf(1, 2, 3, 5) else intArrayOf(5, 3, 2, 1)
        else -> IntArray(pitches.size) { i ->
            val f = 1 + (i * 4) / (pitches.size - 1)
            if (hand == Hand.RIGHT) f else 6 - f
        }
    }

    /** Five-finger position: degree 0..4 -> RH 1..5, LH 5..1. */
    fun fiveFinger(degree: Int, hand: Hand): Int = if (hand == Hand.RIGHT) degree + 1 else 5 - degree
}
