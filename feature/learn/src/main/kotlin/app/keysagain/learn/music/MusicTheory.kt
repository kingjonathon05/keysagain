package app.keysagain.learn.music

import app.keysagain.model.Mode

/** Pitch-class names and key handling shared by every learning module. */
object Notes {
    private val SHARP = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    private val FLAT = arrayOf("C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B")
    fun pcName(pc: Int, preferFlats: Boolean = false): String = (if (preferFlats) FLAT else SHARP)[pc.mod(12)]
    fun name(note: Int, preferFlats: Boolean = false): String = pcName(note, preferFlats) + (note / 12 - 1)

    /** Parses a pitch-class name such as "C", "F#", "Bb", "Cb". Returns -1 when invalid. */
    fun parsePc(name: String): Int {
        if (name.isEmpty()) return -1
        val base = "CDEFGAB".indexOf(name[0].uppercaseChar()).takeIf { it >= 0 } ?: return -1
        var pc = intArrayOf(0, 2, 4, 5, 7, 9, 11)[base]
        for (i in 1 until name.length) when (name[i]) {
            '#', '♯' -> pc++
            'b', '♭' -> pc--
            else -> return -1
        }
        return pc.mod(12)
    }
}

/** A key: [tonic] pitch class 0..11 and [mode]. */
data class Key(val tonic: Int, val mode: Mode) {
    /** Number of sharps (positive) or flats (negative), as in [app.keysagain.model.KeySignature.fifths]. */
    val fifths: Int get() {
        val majorTonic = if (mode == Mode.MAJOR) tonic else (tonic + 3).mod(12)
        val f = (majorTonic * 7).mod(12) // pitch class -> position on the circle of fifths
        return when {
            f == 6 -> if (mode == Mode.MAJOR) 6 else -6 // F# major, Eb minor
            f > 6 -> f - 12
            else -> f
        }
    }
    val preferFlats: Boolean get() = fifths < 0
    val name: String get() = Notes.pcName(tonic, preferFlats) + if (mode == Mode.MAJOR) " major" else " minor"
    val shortName: String get() = Notes.pcName(tonic, preferFlats) + if (mode == Mode.MAJOR) "" else "m"
    /** Scale degrees as semitones above the tonic (harmonic minor for minor keys, as in the exam syllabus). */
    val scale: IntArray get() = if (mode == Mode.MAJOR) Scales.MAJOR else Scales.HARMONIC_MINOR
    fun id(): String = "${tonic}${if (mode == Mode.MAJOR) "M" else "m"}"

    companion object {
        /** All 24 keys in circle-of-fifths order (majors, then relative minors). */
        val ALL: List<Key> = run {
            val majors = listOf(0, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10, 5).map { Key(it, Mode.MAJOR) }
            majors + majors.map { Key((it.tonic + 9).mod(12), Mode.MINOR) }
        }
        fun fromId(id: String): Key? {
            val mode = when (id.lastOrNull()) { 'M' -> Mode.MAJOR; 'm' -> Mode.MINOR; else -> return null }
            val pc = id.dropLast(1).toIntOrNull()?.takeIf { it in 0..11 } ?: return null
            return Key(pc, mode)
        }
        /** Key for a signature with [fifths] sharps/flats. */
        fun forFifths(fifths: Int, mode: Mode): Key {
            val major = (fifths * 7).mod(12)
            return if (mode == Mode.MAJOR) Key(major, mode) else Key((major + 9).mod(12), mode)
        }
    }
}

object Scales {
    val MAJOR = intArrayOf(0, 2, 4, 5, 7, 9, 11)
    val NATURAL_MINOR = intArrayOf(0, 2, 3, 5, 7, 8, 10)
    val HARMONIC_MINOR = intArrayOf(0, 2, 3, 5, 7, 8, 11)
    val MAJOR_PENTATONIC = intArrayOf(0, 2, 4, 7, 9)
    val MINOR_PENTATONIC = intArrayOf(0, 3, 5, 7, 10)
    val BLUES = intArrayOf(0, 3, 5, 6, 7, 10)

    /** Ascending pitches of [steps] from [root] for [octaves] octaves, ending on the top tonic. */
    fun run(root: Int, steps: IntArray, octaves: Int): List<Int> {
        val out = ArrayList<Int>(steps.size * octaves + 1)
        for (o in 0 until octaves) for (s in steps) out += root + 12 * o + s
        out += root + 12 * octaves
        return out
    }
}

object Intervals {
    val NAMES = arrayOf(
        "Unison", "Minor 2nd", "Major 2nd", "Minor 3rd", "Major 3rd", "Perfect 4th", "Tritone",
        "Perfect 5th", "Minor 6th", "Major 6th", "Minor 7th", "Major 7th", "Octave",
    )
    val SHORT = arrayOf("P1", "m2", "M2", "m3", "M3", "P4", "TT", "P5", "m6", "M6", "m7", "M7", "P8")
    fun name(semitones: Int): String = NAMES[semitones.coerceIn(0, 12)]
}

enum class ChordQuality(val intervals: IntArray, val suffix: String, val displayName: String, val roman: RomanStyle) {
    MAJOR(intArrayOf(0, 4, 7), "", "major", RomanStyle.UPPER),
    MINOR(intArrayOf(0, 3, 7), "m", "minor", RomanStyle.LOWER),
    DIMINISHED(intArrayOf(0, 3, 6), "dim", "diminished", RomanStyle.LOWER_DIM),
    AUGMENTED(intArrayOf(0, 4, 8), "aug", "augmented", RomanStyle.UPPER_AUG),
    SUS2(intArrayOf(0, 2, 7), "sus2", "suspended 2nd", RomanStyle.UPPER),
    SUS4(intArrayOf(0, 5, 7), "sus4", "suspended 4th", RomanStyle.UPPER),
    DOMINANT7(intArrayOf(0, 4, 7, 10), "7", "dominant 7th", RomanStyle.UPPER),
    MAJOR7(intArrayOf(0, 4, 7, 11), "maj7", "major 7th", RomanStyle.UPPER),
    MINOR7(intArrayOf(0, 3, 7, 10), "m7", "minor 7th", RomanStyle.LOWER),
    HALF_DIMINISHED7(intArrayOf(0, 3, 6, 10), "m7b5", "half-diminished 7th", RomanStyle.LOWER_HALF_DIM),
    DIMINISHED7(intArrayOf(0, 3, 6, 9), "dim7", "diminished 7th", RomanStyle.LOWER_DIM),
    MINOR_MAJOR7(intArrayOf(0, 3, 7, 11), "m(maj7)", "minor-major 7th", RomanStyle.LOWER),
    MAJOR6(intArrayOf(0, 4, 7, 9), "6", "major 6th", RomanStyle.UPPER),
    MINOR6(intArrayOf(0, 3, 7, 9), "m6", "minor 6th", RomanStyle.LOWER),
    ADD9(intArrayOf(0, 2, 4, 7), "add9", "added 9th", RomanStyle.UPPER),
    DOMINANT9(intArrayOf(0, 2, 4, 7, 10), "9", "dominant 9th", RomanStyle.UPPER),
    ;

    /** Pitch-class bitmask relative to the root. */
    val mask: Int = intervals.fold(0) { m, i -> m or (1 shl i) }
    val isSeventh: Boolean get() = intervals.size >= 4 && (10 in intervals || 11 in intervals || this == DIMINISHED7)

    companion object {
        /** Suffix aliases accepted by the chord-symbol parser, longest first. */
        internal val ALIASES: List<Pair<String, ChordQuality>> = listOf(
            "m(maj7)" to MINOR_MAJOR7, "mMaj7" to MINOR_MAJOR7, "minmaj7" to MINOR_MAJOR7,
            "m7b5" to HALF_DIMINISHED7, "ø7" to HALF_DIMINISHED7, "ø" to HALF_DIMINISHED7,
            "maj7" to MAJOR7, "Maj7" to MAJOR7, "M7" to MAJOR7, "Δ7" to MAJOR7, "Δ" to MAJOR7,
            "dim7" to DIMINISHED7, "°7" to DIMINISHED7, "o7" to DIMINISHED7,
            "sus2" to SUS2, "sus4" to SUS4, "sus" to SUS4, "add9" to ADD9,
            "min7" to MINOR7, "m7" to MINOR7, "-7" to MINOR7,
            "min6" to MINOR6, "m6" to MINOR6, "min" to MINOR, "m" to MINOR, "-" to MINOR,
            "dim" to DIMINISHED, "°" to DIMINISHED, "o" to DIMINISHED,
            "aug" to AUGMENTED, "+" to AUGMENTED,
            "7" to DOMINANT7, "9" to DOMINANT9, "6" to MAJOR6, "maj" to MAJOR, "M" to MAJOR, "" to MAJOR,
        )
    }
}

enum class RomanStyle { UPPER, LOWER, LOWER_DIM, UPPER_AUG, LOWER_HALF_DIM }

/** A named chord: root and bass pitch classes plus quality. */
data class Chord(val root: Int, val quality: ChordQuality, val bass: Int = root) {
    fun symbol(preferFlats: Boolean = false): String =
        Notes.pcName(root, preferFlats) + quality.suffix + if (bass != root) "/" + Notes.pcName(bass, preferFlats) else ""

    /** Pitch classes in the chord. */
    val pitchClasses: Set<Int> get() = quality.intervals.mapTo(LinkedHashSet()) { (root + it).mod(12) } + bass

    /** 0 = root position, 1 = first inversion... -1 when the bass is not a chord tone. */
    val inversion: Int get() {
        val rel = (bass - root).mod(12)
        val idx = quality.intervals.indexOf(rel)
        return idx
    }

    /** Close-position voicing with the bass note at or above [bassFloor]. */
    fun voicing(bassFloor: Int = 48, includeBass: Boolean = false): List<Int> {
        val lowest = bassFloor + (root - bassFloor).mod(12)
        val tones = quality.intervals.map { lowest + it }.toMutableList()
        if (bass != root) {
            // Rotate so the bass tone is lowest (an inversion).
            val rel = (bass - root).mod(12)
            val idx = quality.intervals.indexOf(rel)
            if (idx > 0) {
                for (i in 0 until idx) tones[i] += 12
                tones.sort()
            } else if (includeBass) {
                tones.add(0, tones.first() - (tones.first() - bass).mod(12).let { if (it == 0) 12 else it })
            }
        }
        return tones
    }

    companion object {
        /** Parses a chord symbol such as "Cmaj7", "F#m7b5", "G/B", "Bb7", "Ebm". Returns null when unrecognised. */
        fun parse(symbol: String): Chord? {
            val s = symbol.trim()
            if (s.isEmpty()) return null
            val slash = s.lastIndexOf('/')
            val head = if (slash > 0) s.substring(0, slash) else s
            val bassName = if (slash > 0) s.substring(slash + 1) else null
            var rootLen = 1
            while (rootLen < head.length && head[rootLen] in "#b♯♭") rootLen++
            val root = Notes.parsePc(head.substring(0, rootLen)).takeIf { it >= 0 } ?: return null
            val suffix = head.substring(rootLen)
            val quality = ChordQuality.ALIASES.firstOrNull { it.first == suffix }?.second ?: return null
            val bass = bassName?.let { Notes.parsePc(it).takeIf { b -> b >= 0 } ?: return null } ?: root
            return Chord(root, quality, bass)
        }
    }
}

/** Names whatever is held on the keyboard. */
object ChordIdentifier {
    data class Result(val chord: Chord, val exact: Boolean)

    /** [notes] are MIDI numbers (any order). Returns null for fewer than two distinct pitch classes or no match. */
    fun identify(notes: Collection<Int>): Result? {
        if (notes.isEmpty()) return null
        var mask = 0
        var lowest = Int.MAX_VALUE
        for (n in notes) { mask = mask or (1 shl n.mod(12)); if (n < lowest) lowest = n }
        if (Integer.bitCount(mask) < 2) return null
        val bass = lowest.mod(12)
        var best: Result? = null
        var bestScore = Int.MIN_VALUE
        for (root in 0 until 12) {
            if (mask and (1 shl root) == 0) continue
            val rel = rotate(mask, root)
            for (q in ChordQuality.entries) {
                val exact = rel == q.mask
                // Allow the 5th to be omitted from 7th/9th chords and 6th chords.
                val no5 = !exact && q.intervals.size >= 4 && 7 in q.intervals && rel == (q.mask and (1 shl 7).inv())
                if (!exact && !no5) continue
                var score = if (exact) 100 else 60
                if (root == bass) score += 20
                score -= q.ordinal // prefer simpler qualities on ties (e.g. C6 vs Am7 -> root in bass decides first)
                if (score > bestScore) { bestScore = score; best = Result(Chord(root, q, bass), exact) }
            }
        }
        if (best == null && Integer.bitCount(mask) == 2) {
            // Power chord / dyad: name the interval as a fifth chord if it is one.
            for (root in 0 until 12) if (mask and (1 shl root) != 0 && rotate(mask, root) == ((1 shl 0) or (1 shl 7))) {
                return Result(Chord(root, ChordQuality.MAJOR, bass), exact = false)
            }
        }
        return best
    }

    private fun rotate(mask: Int, root: Int): Int {
        var out = 0
        for (pc in 0 until 12) if (mask and (1 shl pc) != 0) out = out or (1 shl (pc - root).mod(12))
        return out
    }

    /** Roman-numeral function of [chord] in [key], e.g. "V7", "ii", "bVII", "vii°". */
    fun romanNumeral(chord: Chord, key: Key): String {
        val numerals = arrayOf("I", "II", "III", "IV", "V", "VI", "VII")
        val rel = (chord.root - key.tonic).mod(12)
        val scale = key.scale
        var degree = scale.indexOf(rel)
        var prefix = ""
        if (degree < 0) {
            val flatDegree = scale.indexOf((rel + 1).mod(12))
            if (flatDegree >= 0) { degree = flatDegree; prefix = "b" } else { degree = scale.indexOf((rel - 1).mod(12)); prefix = "#" }
        }
        if (degree < 0) return "?"
        val base = numerals[degree]
        val body = when (chord.quality.roman) {
            RomanStyle.UPPER -> base
            RomanStyle.UPPER_AUG -> "$base+"
            RomanStyle.LOWER -> base.lowercase()
            RomanStyle.LOWER_DIM -> base.lowercase() + "°"
            RomanStyle.LOWER_HALF_DIM -> base.lowercase() + "ø"
        }
        val ext = when (chord.quality) {
            ChordQuality.DOMINANT7, ChordQuality.MINOR7, ChordQuality.DIMINISHED7, ChordQuality.HALF_DIMINISHED7 -> "7"
            ChordQuality.MAJOR7, ChordQuality.MINOR_MAJOR7 -> "maj7"
            ChordQuality.MAJOR6, ChordQuality.MINOR6 -> "6"
            ChordQuality.SUS2 -> "sus2"
            ChordQuality.SUS4 -> "sus4"
            ChordQuality.ADD9 -> "add9"
            ChordQuality.DOMINANT9 -> "9"
            else -> ""
        }
        val inv = when (chord.inversion) {
            1 -> if (chord.quality.isSeventh) "65" else "6"
            2 -> if (chord.quality.isSeventh) "43" else "64"
            3 -> "42"
            else -> ""
        }
        return prefix + body + (if (inv.isNotEmpty() && ext == "7") inv else ext + inv)
    }

    /** Diatonic triad (or seventh chord) on [degree] 0..6 of [key]. */
    fun diatonic(key: Key, degree: Int, seventh: Boolean = false): Chord {
        val s = key.scale
        val root = s[degree.mod(7)]
        fun tone(step: Int): Int { val d = degree + step; return (s[d.mod(7)] + 12 * (d / 7) - root).mod(12) }
        var mask = (1 shl 0) or (1 shl tone(2)) or (1 shl tone(4))
        if (seventh) mask = mask or (1 shl tone(6))
        val q = ChordQuality.entries.firstOrNull { it.mask == mask } ?: if (seventh) ChordQuality.DOMINANT7 else ChordQuality.MAJOR
        return Chord((key.tonic + root).mod(12), q)
    }
}
