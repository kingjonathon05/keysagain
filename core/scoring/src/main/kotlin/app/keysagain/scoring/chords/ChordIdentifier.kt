package app.keysagain.scoring.chords

import app.keysagain.model.KeySignature
import app.keysagain.model.Mode

/** Chord qualities the identifier recognises, with their symbol suffix and intervals above the root. */
enum class ChordQuality(val suffix: String, val intervals: IntArray, val family: Family) {
    MAJOR("", intArrayOf(0, 4, 7), Family.MAJOR),
    MINOR("m", intArrayOf(0, 3, 7), Family.MINOR),
    DIMINISHED("dim", intArrayOf(0, 3, 6), Family.DIMINISHED),
    AUGMENTED("aug", intArrayOf(0, 4, 8), Family.AUGMENTED),
    SUS2("sus2", intArrayOf(0, 2, 7), Family.SUSPENDED),
    SUS4("sus4", intArrayOf(0, 5, 7), Family.SUSPENDED),
    POWER("5", intArrayOf(0, 7), Family.POWER),
    DOMINANT7("7", intArrayOf(0, 4, 7, 10), Family.MAJOR),
    MAJOR7("maj7", intArrayOf(0, 4, 7, 11), Family.MAJOR),
    MINOR7("m7", intArrayOf(0, 3, 7, 10), Family.MINOR),
    MINOR_MAJOR7("m(maj7)", intArrayOf(0, 3, 7, 11), Family.MINOR),
    HALF_DIMINISHED7("m7b5", intArrayOf(0, 3, 6, 10), Family.DIMINISHED),
    DIMINISHED7("dim7", intArrayOf(0, 3, 6, 9), Family.DIMINISHED),
    AUGMENTED7("aug7", intArrayOf(0, 4, 8, 10), Family.AUGMENTED),
    AUGMENTED_MAJOR7("maj7#5", intArrayOf(0, 4, 8, 11), Family.AUGMENTED),
    DOMINANT7_SUS4("7sus4", intArrayOf(0, 5, 7, 10), Family.SUSPENDED),
    SIXTH("6", intArrayOf(0, 4, 7, 9), Family.MAJOR),
    MINOR6("m6", intArrayOf(0, 3, 7, 9), Family.MINOR),
    SIX_NINE("6/9", intArrayOf(0, 2, 4, 7, 9), Family.MAJOR),
    ADD9("add9", intArrayOf(0, 2, 4, 7), Family.MAJOR),
    MINOR_ADD9("madd9", intArrayOf(0, 2, 3, 7), Family.MINOR),
    DOMINANT9("9", intArrayOf(0, 2, 4, 7, 10), Family.MAJOR),
    MAJOR9("maj9", intArrayOf(0, 2, 4, 7, 11), Family.MAJOR),
    MINOR9("m9", intArrayOf(0, 2, 3, 7, 10), Family.MINOR),
    DOMINANT7_FLAT9("7b9", intArrayOf(0, 1, 4, 7, 10), Family.MAJOR),
    DOMINANT11("11", intArrayOf(0, 2, 4, 5, 7, 10), Family.MAJOR),
    MINOR11("m11", intArrayOf(0, 2, 3, 5, 7, 10), Family.MINOR),
    DOMINANT13("13", intArrayOf(0, 2, 4, 7, 9, 10), Family.MAJOR),
    ;

    enum class Family { MAJOR, MINOR, DIMINISHED, AUGMENTED, SUSPENDED, POWER }

    val mask: Int = intervals.fold(0) { m, i -> m or (1 shl i) }
    val hasSeventh: Boolean get() = intervals.any { it == 10 || it == 11 } || this == DIMINISHED7
    /** Root, third, fifth, seventh (and the defining note of sus, 6 and dim7 chords) as opposed to extensions. */
    fun isChordTone(interval: Int): Boolean = when (interval) {
        0, 3, 4, 6, 7, 8, 10, 11 -> interval in intervals
        9 -> this == DIMINISHED7 || this == SIXTH || this == MINOR6 || this == SIX_NINE
        2 -> this == SUS2
        5 -> this == SUS4 || this == DOMINANT7_SUS4
        else -> false
    }

    /** Notes that may be left out (the fifth, when not altered and there are enough other notes). */
    internal val optionalFifth: Boolean get() = intervals.size >= 4 && 7 in intervals
}

/** A recognised chord. Pitch classes are 0..11 (0 = C). */
data class ChordMatch(
    val rootPc: Int,
    val bassPc: Int,
    val quality: ChordQuality,
    /** Root as spelled, e.g. "Bb". */
    val rootName: String,
    val bassName: String,
    /** e.g. "Cmaj7", "Am/C", "G7/B", "C/D". */
    val symbol: String,
    /** 0 root position, 1 first, 2 second, 3 third inversion; -1 when the bass is not a chord tone (slash chord). */
    val inversion: Int,
    /** True when the bass is outside the chord ("C/D"). */
    val isSlashOverNonChordTone: Boolean,
    /** True when the fifth was left out. */
    val omitsFifth: Boolean,
    /** Roman numeral in the given key ("V7", "ii6", "V7/V", "bVI"), or null without a key. */
    val roman: String? = null,
)

/**
 * Live chord identifier: held MIDI notes -> chord name and Roman-numeral function.
 *
 * Works on the pitch-class set: every pitch class (and, for rootless voicings, none) is tried as the root and
 * the interval set is matched against [ChordQuality] templates, allowing an omitted fifth in seventh/extended
 * chords. Candidates are ranked by exactness, root-in-bass, template simplicity and fifth presence, which resolves
 * the classic ambiguities by the bass (C-E-G-A is C6 over C and Am7 over A; dim7 and aug are named from the bass).
 * When no template fits all notes, the bass is set aside and the rest is named as a slash chord ("D/C").
 */
object ChordIdentifier {
    private val SHARP = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    private val FLAT = arrayOf("C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B")
    /** Without a key: the most common spellings. */
    private val DEFAULT = arrayOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")

    /**
     * Names the chord formed by [notes] (MIDI numbers, any order, duplicates and octaves fine).
     * Returns null for fewer than two distinct pitch classes or an unrecognised cluster.
     */
    fun identify(notes: Collection<Int>, key: KeySignature? = null): ChordMatch? {
        if (notes.isEmpty()) return null
        var mask = 0
        var bass = Int.MAX_VALUE
        for (n in notes) {
            mask = mask or (1 shl n.mod(12))
            if (n < bass) bass = n
        }
        return identifyPcs(mask, bass.mod(12), key)
    }

    fun identify(vararg notes: Int, key: KeySignature? = null): ChordMatch? = identify(notes.toList(), key)

    /** [pcMask]: bit i set = pitch class i present; [bassPc] the lowest note's pitch class. */
    fun identifyPcs(pcMask: Int, bassPc: Int, key: KeySignature? = null): ChordMatch? {
        if (Integer.bitCount(pcMask) < 2) return null
        val names = namesFor(key)
        val best = bestCandidate(pcMask, bassPc)
        val upper = pcMask and (1 shl bassPc).inv()
        val slash = if (Integer.bitCount(upper) >= 3) bestCandidate(upper, -1)?.takeIf { it.quality != ChordQuality.POWER } else null
        if (best != null) {
            // An extension (9th/11th/13th) in the bass under a plain chord reads better as a slash chord: C/D, not Cadd9/D.
            val bassInterval = (bassPc - best.root).mod(12)
            if (slash != null && best.root != bassPc && !best.quality.isChordTone(bassInterval)) {
                return build(slash.root, bassPc, slash.quality, slash.omitsFifth, names, key, slashNonChordTone = true)
            }
            return build(best.root, bassPc, best.quality, best.omitsFifth, names, key, slashNonChordTone = false)
        }
        if (slash != null) return build(slash.root, bassPc, slash.quality, slash.omitsFifth, names, key, slashNonChordTone = true)
        return null
    }

    private class Candidate(val root: Int, val quality: ChordQuality, val omitsFifth: Boolean, val score: Int)

    private fun bestCandidate(pcMask: Int, bassPc: Int): Candidate? {
        var best: Candidate? = null
        for (root in 0 until 12) {
            if (pcMask and (1 shl root) == 0) continue
            val rel = rotate(pcMask, root)
            for (q in ChordQuality.entries) {
                val exact = rel == q.mask
                val noFifth = !exact && q.optionalFifth && rel == (q.mask and (1 shl 7).inv())
                if (!exact && !noFifth) continue
                var score = 1000
                if (root == bassPc) score += 300
                if (noFifth) score -= 150
                score -= q.ordinal * 2 // earlier templates are simpler/more common
                if (q == ChordQuality.POWER) score -= 200
                if (best == null || score > best.score) best = Candidate(root, q, noFifth, score)
            }
        }
        return best
    }

    private fun rotate(mask: Int, root: Int): Int = ((mask ushr root) or (mask shl (12 - root))) and 0xFFF

    private fun namesFor(key: KeySignature?): Array<String> = when {
        key == null -> DEFAULT
        key.fifths < 0 -> FLAT
        key.fifths > 0 -> SHARP
        else -> DEFAULT
    }

    private fun build(root: Int, bassPc: Int, q: ChordQuality, omitsFifth: Boolean, names: Array<String>, key: KeySignature?, slashNonChordTone: Boolean): ChordMatch {
        val interval = (bassPc - root).mod(12)
        val inversion = when {
            slashNonChordTone -> -1
            interval == 0 -> 0
            interval == 3 || interval == 4 || (interval == 2 && q.family == ChordQuality.Family.SUSPENDED) || (interval == 5 && q.family == ChordQuality.Family.SUSPENDED) -> 1
            interval == 6 || interval == 7 || interval == 8 -> 2
            interval == 9 && (q == ChordQuality.DIMINISHED7 || q == ChordQuality.SIXTH || q == ChordQuality.MINOR6) -> 3
            interval == 10 || interval == 11 -> 3
            else -> -1
        }
        val rootName = names[root]
        val bassName = names[bassPc]
        val symbol = rootName + q.suffix + if (bassPc != root) "/$bassName" else ""
        val roman = key?.let { romanNumeral(root, q, inversion, it) }
        return ChordMatch(root, bassPc, q, rootName, bassName, symbol, inversion, slashNonChordTone, omitsFifth, roman)
    }

    // ---------------------------------------------------------------- Roman numerals

    private val NUMERALS = arrayOf("I", "II", "III", "IV", "V", "VI", "VII")
    private val MAJOR_SCALE = intArrayOf(0, 2, 4, 5, 7, 9, 11)
    private val MINOR_SCALE = intArrayOf(0, 2, 3, 5, 7, 8, 10)

    /** Tonic pitch class of a key signature. */
    fun tonicPc(key: KeySignature): Int {
        val major = (key.fifths * 7).mod(12)
        return if (key.mode == Mode.MAJOR) major else (major + 9).mod(12)
    }

    /**
     * Roman numeral for a chord in [key]: case from the chord's family, ° / ø / + marks, figured-bass
     * inversion figures (6, 64, 65, 43, 42), chromatic roots with b/#, and secondary dominants (V/x, V7/x,
     * vii°7/x) when the chord is not diatonic but tonicises a diatonic degree.
     */
    fun romanNumeral(rootPc: Int, quality: ChordQuality, inversion: Int, key: KeySignature): String {
        val tonic = tonicPc(key)
        val minorKey = key.mode == Mode.MINOR
        val degreeSemis = (rootPc - tonic).mod(12)

        if (!isDiatonic(degreeSemis, quality, minorKey)) {
            secondary(degreeSemis, quality, inversion, minorKey)?.let { return it }
        }
        return numeral(degreeSemis, quality, inversion, minorKey)
    }

    private fun numeral(degreeSemis: Int, quality: ChordQuality, inversion: Int, minorKey: Boolean): String {
        val scale = if (minorKey) MINOR_SCALE else MAJOR_SCALE
        var degree = scale.indexOf(degreeSemis)
        var accidental = ""
        if (degree < 0) {
            // Chromatic root: prefer the flat spelling (bII, bIII, bVI, bVII), except the raised 4th and,
            // in minor, the leading tone / raised sixth which are sharps of the natural-minor degrees.
            val flatOf = scale.indexOf((degreeSemis + 1).mod(12))
            val sharpOf = scale.indexOf((degreeSemis - 1).mod(12))
            when {
                minorKey && (degreeSemis == 11 || degreeSemis == 9) && sharpOf >= 0 -> { degree = sharpOf; accidental = "#" }
                degreeSemis == 6 && sharpOf >= 0 -> { degree = sharpOf; accidental = "#" }
                flatOf >= 0 -> { degree = flatOf; accidental = "b" }
                else -> { degree = sharpOf; accidental = "#" }
            }
            // In minor the raised 6th/7th are ordinary chord roots (vi°, vii°), written without "#" by convention.
            if (minorKey && (degreeSemis == 11 || degreeSemis == 9)) accidental = ""
        }
        val upper = when (quality.family) {
            ChordQuality.Family.MAJOR, ChordQuality.Family.AUGMENTED, ChordQuality.Family.SUSPENDED, ChordQuality.Family.POWER -> true
            ChordQuality.Family.MINOR, ChordQuality.Family.DIMINISHED -> false
        }
        val base = NUMERALS[degree].let { if (upper) it else it.lowercase() }
        val mark = when (quality) {
            ChordQuality.DIMINISHED, ChordQuality.DIMINISHED7 -> "°"
            ChordQuality.HALF_DIMINISHED7 -> "ø"
            ChordQuality.AUGMENTED, ChordQuality.AUGMENTED7 -> "+"
            ChordQuality.AUGMENTED_MAJOR7 -> "+M"
            ChordQuality.MAJOR7, ChordQuality.MINOR_MAJOR7, ChordQuality.MAJOR9 -> "M"
            else -> ""
        }
        return accidental + base + mark + figures(quality, inversion)
    }

    /** Inversion figures and extensions: "", "6", "64", "7", "65", "43", "42", "9", "add9", "sus4", "7sus4", "add6", … */
    internal fun figures(q: ChordQuality, inversion: Int): String {
        val triad = when (inversion) { 1 -> "6"; 2 -> "64"; else -> "" }
        val seventh = when (inversion) { 1 -> "65"; 2 -> "43"; 3 -> "42"; else -> "7" }
        return when (q) {
            ChordQuality.MAJOR, ChordQuality.MINOR, ChordQuality.DIMINISHED, ChordQuality.AUGMENTED -> triad
            ChordQuality.DOMINANT7, ChordQuality.MAJOR7, ChordQuality.MINOR7, ChordQuality.MINOR_MAJOR7,
            ChordQuality.HALF_DIMINISHED7, ChordQuality.DIMINISHED7, ChordQuality.AUGMENTED7, ChordQuality.AUGMENTED_MAJOR7 -> seventh
            ChordQuality.SUS2 -> triad + "sus2"
            ChordQuality.SUS4 -> triad + "sus4"
            ChordQuality.DOMINANT7_SUS4 -> seventh + "sus4"
            ChordQuality.POWER -> "5"
            // A plain "6" would read as first inversion, so the added sixth is spelled out.
            ChordQuality.SIXTH, ChordQuality.MINOR6 -> "add6"
            ChordQuality.SIX_NINE -> "add6/9"
            ChordQuality.ADD9, ChordQuality.MINOR_ADD9 -> triad + "add9"
            ChordQuality.DOMINANT9, ChordQuality.MAJOR9, ChordQuality.MINOR9 -> if (inversion <= 0) "9" else "$seventh(9)"
            ChordQuality.DOMINANT7_FLAT9 -> if (inversion <= 0) "7(b9)" else "$seventh(b9)"
            ChordQuality.DOMINANT11, ChordQuality.MINOR11 -> "11"
            ChordQuality.DOMINANT13 -> "13"
        }
    }

    /** Diatonic triads/sevenths of the key (minor uses natural minor plus harmonic-minor V, V7 and vii°). */
    private fun isDiatonic(degreeSemis: Int, q: ChordQuality, minorKey: Boolean): Boolean {
        val scale = if (minorKey) MINOR_SCALE else MAJOR_SCALE
        val degree = scale.indexOf(degreeSemis)
        if (minorKey && degreeSemis == 7 && (q == ChordQuality.MAJOR || q == ChordQuality.DOMINANT7)) return true
        if (minorKey && degreeSemis == 11 && (q == ChordQuality.DIMINISHED || q == ChordQuality.DIMINISHED7)) return true
        if (degree < 0) return false
        val third = (scale[(degree + 2) % 7] - degreeSemis).mod(12)
        val fifth = (scale[(degree + 4) % 7] - degreeSemis).mod(12)
        val seventh = (scale[(degree + 6) % 7] - degreeSemis).mod(12)
        val rel = q.intervals
        // Check the chord's third/fifth/seventh agree with the scale (ignoring extensions and suspensions).
        for (i in rel) {
            when (i) {
                3, 4 -> if (i != third) return false
                6, 7, 8 -> if (i != fifth) return false
                10, 11 -> if (i != seventh) return false
                9 -> if (q == ChordQuality.DIMINISHED7 && seventh != 9) return false
            }
        }
        return true
    }

    /** V/x, V7/x, vii°/x, vii°7/x, viiø7/x for a non-diatonic chord resolving to a diatonic degree (not the tonic). */
    private fun secondary(degreeSemis: Int, q: ChordQuality, inversion: Int, minorKey: Boolean): String? {
        val scale = if (minorKey) MINOR_SCALE else MAJOR_SCALE
        val (target, function) = when (q) {
            ChordQuality.MAJOR, ChordQuality.DOMINANT7, ChordQuality.DOMINANT9, ChordQuality.DOMINANT7_FLAT9 ->
                (degreeSemis + 5).mod(12) to ("V" + figures(q, inversion))
            ChordQuality.DIMINISHED, ChordQuality.DIMINISHED7 -> (degreeSemis + 1).mod(12) to ("vii°" + figures(q, inversion))
            ChordQuality.HALF_DIMINISHED7 -> (degreeSemis + 1).mod(12) to ("viiø" + figures(q, inversion))
            else -> return null
        }
        val targetDegree = scale.indexOf(target)
        if (targetDegree <= 0) return null // only tonicise non-tonic diatonic degrees
        // The target must be a consonant (major or minor) diatonic triad: not vii° in major / ii° in minor.
        val third = (scale[(targetDegree + 2) % 7] - target).mod(12)
        val fifth = (scale[(targetDegree + 4) % 7] - target).mod(12)
        if (fifth != 7) return null
        val targetNumeral = NUMERALS[targetDegree].let { if (third == 4) it else it.lowercase() }
        return "$function/$targetNumeral"
    }
}
