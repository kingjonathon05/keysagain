package app.keysagain.content.theory

import app.keysagain.model.Mode
import kotlin.math.abs

enum class Interval(val semitones: Int, val label: String, val short: String) {
    UNISON(0, "unison", "P1"),
    MINOR_2ND(1, "minor 2nd", "m2"),
    MAJOR_2ND(2, "major 2nd", "M2"),
    MINOR_3RD(3, "minor 3rd", "m3"),
    MAJOR_3RD(4, "major 3rd", "M3"),
    PERFECT_4TH(5, "perfect 4th", "P4"),
    TRITONE(6, "tritone", "TT"),
    PERFECT_5TH(7, "perfect 5th", "P5"),
    MINOR_6TH(8, "minor 6th", "m6"),
    MAJOR_6TH(9, "major 6th", "M6"),
    MINOR_7TH(10, "minor 7th", "m7"),
    MAJOR_7TH(11, "major 7th", "M7"),
    OCTAVE(12, "octave", "P8");

    companion object {
        /** Simple interval for a semitone distance (compound intervals reduce to within an octave; 12, 24.. -> OCTAVE). */
        fun of(semitones: Int): Interval {
            val s = abs(semitones)
            val r = if (s == 0) 0 else if (s % 12 == 0) 12 else s % 12
            return entries.first { it.semitones == r }
        }
    }
}

enum class ChordQuality(internal val intervals: IntArray, val suffix: String, val label: String) {
    MAJOR(intArrayOf(0, 4, 7), "", "major"),
    MINOR(intArrayOf(0, 3, 7), "m", "minor"),
    DIMINISHED(intArrayOf(0, 3, 6), "dim", "diminished"),
    AUGMENTED(intArrayOf(0, 4, 8), "aug", "augmented"),
    SUS2(intArrayOf(0, 2, 7), "sus2", "suspended 2nd"),
    SUS4(intArrayOf(0, 5, 7), "sus4", "suspended 4th"),
    DOMINANT_7(intArrayOf(0, 4, 7, 10), "7", "dominant 7th"),
    MAJOR_7(intArrayOf(0, 4, 7, 11), "maj7", "major 7th"),
    MINOR_7(intArrayOf(0, 3, 7, 10), "m7", "minor 7th"),
    HALF_DIMINISHED_7(intArrayOf(0, 3, 6, 10), "m7b5", "half-diminished 7th"),
    DIMINISHED_7(intArrayOf(0, 3, 6, 9), "dim7", "diminished 7th"),
    MAJOR_6(intArrayOf(0, 4, 7, 9), "6", "major 6th"),
    MINOR_6(intArrayOf(0, 3, 7, 9), "m6", "minor 6th");

    val size: Int get() = intervals.size
    val isSeventh: Boolean get() = size == 4

    companion object {
        /** Parses a chord-symbol suffix ("", "m", "7", "maj7", "m7b5", "ø7", "°7", "dim", "+", "min7"...). */
        fun fromSuffix(s: String): ChordQuality? = when (s) {
            "", "M", "maj" -> MAJOR
            "m", "min", "-" -> MINOR
            "dim", "°", "o" -> DIMINISHED
            "aug", "+" -> AUGMENTED
            "sus2" -> SUS2
            "sus4", "sus" -> SUS4
            "7", "dom7" -> DOMINANT_7
            "maj7", "M7", "Δ7", "Δ" -> MAJOR_7
            "m7", "min7", "-7" -> MINOR_7
            "m7b5", "ø7", "ø", "min7b5" -> HALF_DIMINISHED_7
            "dim7", "°7", "o7" -> DIMINISHED_7
            "6" -> MAJOR_6
            "m6", "min6" -> MINOR_6
            else -> null
        }
    }
}

/** A chord as pitch classes: [root] and [bass] are 0..11. */
data class Chord(val root: Int, val quality: ChordQuality, val bass: Int = root) {
    val pitchClasses: Set<Int> get() = quality.intervals.mapTo(LinkedHashSet()) { (root + it) % 12 }

    /** Chord tones in order root, 3rd, 5th(, 7th). */
    val tones: IntArray get() = IntArray(quality.size) { (root + quality.intervals[it]) % 12 }

    /** 0 = root position, 1 = first inversion... (-1 when the bass is not a chord tone). */
    val inversion: Int get() = tones.indexOf(bass)

    fun inverted(inversion: Int): Chord = copy(bass = tones[inversion])

    /** Chord symbol such as "F#m/A", spelled in [key] when given. */
    fun symbol(key: MusicKey? = null): String {
        val r = pcName(root, key)
        return if (bass == root) "$r${quality.suffix}" else "$r${quality.suffix}/${pcName(bass, key)}"
    }

    val name: String get() = "${pcName(root, null)} ${quality.label}"

    /**
     * Close-position voicing (ascending MIDI notes) with the bass note at or above [lowest].
     * The remaining tones are stacked in chord order above the bass.
     */
    fun closeVoicing(lowest: Int): IntArray {
        val t = tones
        val inv = inversion.coerceAtLeast(0)
        val out = IntArray(t.size)
        var prev = lowest + Math.floorMod(t[inv] - lowest, 12)
        out[0] = prev
        for (i in 1 until t.size) {
            val pc = t[(inv + i) % t.size]
            prev = prev + 1 + Math.floorMod(pc - prev - 1, 12)
            out[i] = prev
        }
        return out
    }

    companion object {
        /** Parses symbols like "C", "F#m7", "Bbmaj7", "G7/B", "Ebdim7". */
        fun parse(symbol: String): Chord? {
            val m = Regex("^([A-G])(#|b)?([^/]*)(?:/([A-G])(#|b)?)?$").matchEntire(symbol.trim()) ?: return null
            val root = pcOf(m.groupValues[1], m.groupValues[2])
            val q = ChordQuality.fromSuffix(m.groupValues[3]) ?: return null
            val bass = if (m.groupValues[4].isNotEmpty()) pcOf(m.groupValues[4], m.groupValues[5]) else root
            return Chord(root, q, bass)
        }

        private fun pcOf(letter: String, acc: String): Int =
            Math.floorMod(LETTER_PC["CDEFGAB".indexOf(letter)] + when (acc) { "#" -> 1; "b" -> -1; else -> 0 }, 12)

        internal fun pcName(pc: Int, key: MusicKey?): String =
            if (key == null) NEUTRAL_NAMES[pc] else pitchClassName(key.spell(60 + pc))
    }
}

/** Names the chord formed by a set of held notes. */
object ChordIdentifier {
    /**
     * Returns the best chord for [pitches] (MIDI notes, any octave, doublings allowed), or null for fewer than
     * three pitch classes or no match. Exact pitch-class matches win; 7th chords may omit their 5th.
     * Among equal matches, the reading whose root is the bass wins.
     */
    fun identify(pitches: Collection<Int>): Chord? {
        if (pitches.isEmpty()) return null
        var mask = 0
        var lowest = Int.MAX_VALUE
        for (p in pitches) { mask = mask or (1 shl Math.floorMod(p, 12)); if (p < lowest) lowest = p }
        if (Integer.bitCount(mask) < 3) return null
        val bass = Math.floorMod(lowest, 12)
        var best: Chord? = null
        var bestScore = Int.MIN_VALUE
        for (root in 0 until 12) {
            if (mask and (1 shl root) == 0) continue
            for (q in ChordQuality.entries) {
                var qMask = 0
                for (i in q.intervals) qMask = qMask or (1 shl ((root + i) % 12))
                val noFifth = if (q.isSeventh) qMask and (1 shl ((root + q.intervals[2]) % 12)).inv() else -1
                val score = when {
                    qMask == mask -> 100
                    q.isSeventh && noFifth == mask -> 80
                    else -> continue
                } + (if (root == bass) 10 else 0) - q.ordinal
                if (score > bestScore) { bestScore = score; best = Chord(root, q, bass) }
            }
        }
        return best
    }
}

/** Roman-numeral analysis and construction (major keys and harmonic/natural minor). */
object RomanNumerals {
    private val NUMERALS = listOf("I", "II", "III", "IV", "V", "VI", "VII")
    private val PATTERN = Regex("^(b|#)?(VII|VI|IV|V|III|II|I|vii|vi|iv|v|iii|ii|i)(°|o|ø|\\+)?(maj7|7)?(64|65|43|42|6)?$")

    /** Builds the chord for [numeral] in [key], e.g. "V7", "ii6", "IV64", "vii°7", "bVII", "V65". */
    fun chord(numeral: String, key: MusicKey): Chord {
        val m = PATTERN.matchEntire(numeral.trim()) ?: throw IllegalArgumentException("Bad numeral: $numeral")
        val (acc, rn, sym, seventh, figure) = m.destructured
        val degree = NUMERALS.indexOf(rn.uppercase())
        val upper = rn[0].isUpperCase()
        val offset = when {
            acc == "b" -> ScaleType.MAJOR.steps[degree] - 1
            acc == "#" -> ScaleType.MAJOR.steps[degree] + 1
            key.isMajor -> ScaleType.MAJOR.steps[degree]
            // Minor: raised leading note for vii° and V's root is degree 4 anyway; VII (major) is the subtonic.
            degree == 6 && !upper -> 11
            else -> ScaleType.NATURAL_MINOR.steps[degree]
        }
        val isSeventh = seventh.isNotEmpty() || figure == "65" || figure == "43" || figure == "42"
        val quality = when {
            sym == "ø" -> ChordQuality.HALF_DIMINISHED_7
            (sym == "°" || sym == "o") && isSeventh -> ChordQuality.DIMINISHED_7
            sym == "°" || sym == "o" -> ChordQuality.DIMINISHED
            sym == "+" -> ChordQuality.AUGMENTED
            seventh == "maj7" -> ChordQuality.MAJOR_7
            isSeventh && upper -> ChordQuality.DOMINANT_7
            isSeventh -> ChordQuality.MINOR_7
            upper -> ChordQuality.MAJOR
            else -> ChordQuality.MINOR
        }
        val root = Math.floorMod(key.tonic + offset, 12)
        val c = Chord(root, quality)
        val inv = when (figure) { "6", "65" -> 1; "64", "43" -> 2; "42" -> 3; else -> 0 }
        return if (inv < quality.size) c.inverted(inv) else c
    }

    /** The diatonic triad on [degree] (0..6): major I ii iii IV V vi vii°, minor i ii° III iv V VI vii°. */
    fun diatonicTriad(key: MusicKey, degree: Int): Chord = chord(diatonicNumeral(key, degree), key)

    fun diatonicNumeral(key: MusicKey, degree: Int): String =
        if (key.isMajor) listOf("I", "ii", "iii", "IV", "V", "vi", "vii°")[degree]
        else listOf("i", "ii°", "III", "iv", "V", "VI", "vii°")[degree]

    /** Roman numeral for [chord] in [key] with inversion figures, or null when its root is not diatonic. */
    fun numeral(chord: Chord, key: MusicKey): String? {
        val off = Math.floorMod(chord.root - key.tonic, 12)
        var degree = (if (key.isMajor) ScaleType.MAJOR else ScaleType.HARMONIC_MINOR).steps.indexOf(off)
        if (degree < 0 && !key.isMajor) degree = ScaleType.NATURAL_MINOR.steps.indexOf(off)
        if (degree < 0) return null
        val base = NUMERALS[degree]
        val q = chord.quality
        val body = when (q) {
            ChordQuality.MAJOR, ChordQuality.SUS2, ChordQuality.SUS4, ChordQuality.MAJOR_6 -> base
            ChordQuality.MINOR, ChordQuality.MINOR_6 -> base.lowercase()
            ChordQuality.DIMINISHED -> base.lowercase() + "°"
            ChordQuality.AUGMENTED -> "$base+"
            ChordQuality.DOMINANT_7 -> base
            ChordQuality.MAJOR_7 -> base + "maj"
            ChordQuality.MINOR_7 -> base.lowercase()
            ChordQuality.HALF_DIMINISHED_7 -> base.lowercase() + "ø"
            ChordQuality.DIMINISHED_7 -> base.lowercase() + "°"
        }
        val inv = chord.inversion.coerceAtLeast(0)
        val fig = if (q.isSeventh) listOf("7", "65", "43", "42")[inv] else listOf("", "6", "64")[inv]
        return if (q == ChordQuality.MAJOR_7 && inv == 0) "${base}maj7" else body + fig
    }
}

/** Krumhansl–Schmuckler key estimation from a pitch histogram. */
object KeyFinder {
    private val MAJOR_PROFILE = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val MINOR_PROFILE = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

    /** [weights] is a 12-entry pitch-class histogram (counts or total durations). Returns null for an empty histogram. */
    fun estimate(weights: DoubleArray): MusicKey? {
        require(weights.size == 12)
        if (weights.all { it <= 0.0 }) return null
        var best: MusicKey? = null
        var bestR = Double.NEGATIVE_INFINITY
        for (mode in Mode.entries) {
            val prof = if (mode == Mode.MAJOR) MAJOR_PROFILE else MINOR_PROFILE
            for (t in 0 until 12) {
                val r = correlation(weights, prof, t)
                if (r > bestR) { bestR = r; best = MusicKey.forTonic(t, mode) }
            }
        }
        return best
    }

    fun estimate(pitches: Collection<Int>): MusicKey? {
        val h = DoubleArray(12)
        for (p in pitches) h[Math.floorMod(p, 12)] += 1.0
        return estimate(h)
    }

    private fun correlation(x: DoubleArray, profile: DoubleArray, tonic: Int): Double {
        val mx = x.average()
        val my = profile.average()
        var num = 0.0; var dx = 0.0; var dy = 0.0
        for (i in 0 until 12) {
            val a = x[(i + tonic) % 12] - mx
            val b = profile[i] - my
            num += a * b; dx += a * a; dy += b * b
        }
        return if (dx == 0.0) 0.0 else num / Math.sqrt(dx * dy)
    }
}
