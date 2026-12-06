package app.keysagain.content.theory

import app.keysagain.model.Mode

/** Letter names C..B, indexed 0..6. */
internal val LETTERS = charArrayOf('C', 'D', 'E', 'F', 'G', 'A', 'B')

/** Pitch class of each natural letter. */
internal val LETTER_PC = intArrayOf(0, 2, 4, 5, 7, 9, 11)

/** Neutral pitch-class names used when no key context is available (common chord-chart spellings). */
internal val NEUTRAL_NAMES = arrayOf("C", "Db", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")

enum class ScaleType(internal val steps: IntArray, val label: String) {
    MAJOR(intArrayOf(0, 2, 4, 5, 7, 9, 11), "major"),
    HARMONIC_MINOR(intArrayOf(0, 2, 3, 5, 7, 8, 11), "harmonic minor"),
    NATURAL_MINOR(intArrayOf(0, 2, 3, 5, 7, 8, 10), "natural minor"),
    MELODIC_MINOR(intArrayOf(0, 2, 3, 5, 7, 9, 11), "melodic minor (ascending)");

    /** Semitone offset of scale degree [degree] (0-based, may be negative or > 6) from the tonic. */
    fun offset(degree: Int): Int = Math.floorDiv(degree, 7) * 12 + steps[Math.floorMod(degree, 7)]
}

/** Accidental text for a semitone difference -2..2 ("bb", "b", "", "#", "##"). */
internal fun accidentalText(diff: Int): String = when (Math.floorMod(diff + 6, 12) - 6) {
    -2 -> "bb"; -1 -> "b"; 0 -> ""; 1 -> "#"; 2 -> "##"
    else -> error("Accidental out of range: $diff")
}

/** Spells [midi] using letter [letter] (0..6), e.g. (60, B) -> "B#3", (59, C) -> "Cb4". */
fun spellWithLetter(midi: Int, letter: Int): String {
    val natural = LETTER_PC[letter]
    val acc = Math.floorMod(midi - natural + 6, 12) - 6
    require(acc in -2..2) { "Cannot spell $midi with letter ${LETTERS[letter]}" }
    val octave = Math.floorDiv(midi - acc - natural, 12) - 1
    return "${LETTERS[letter]}${accidentalText(acc)}$octave"
}

/** Pitch-class name without octave, e.g. "F#". */
fun pitchClassName(spelled: String): String = spelled.trimEnd { it.isDigit() || it == '-' }

/**
 * A key, identified by its key signature ([fifths], negative = flats) and [mode].
 * The 24 practice keys are [MAJORS] + [MINORS]; parsing also accepts enharmonic spellings (Gb, D#m, Cb...).
 */
data class MusicKey(val fifths: Int, val mode: Mode) {
    init {
        require(fifths in -7..7) { "fifths must be -7..7" }
    }

    /** Pitch class of the tonic. */
    val tonic: Int get() = Math.floorMod(fifths * 7 + if (mode == Mode.MINOR) 9 else 0, 12)

    /** Letter index (0 = C .. 6 = B) of the tonic. */
    val tonicLetter: Int get() = Math.floorMod(fifths * 4 + if (mode == Mode.MINOR) 5 else 0, 7)

    val tonicName: String get() = "${LETTERS[tonicLetter]}${accidentalText(tonic - LETTER_PC[tonicLetter])}"
    val isMajor: Boolean get() = mode == Mode.MAJOR
    val name: String get() = "$tonicName ${if (isMajor) "major" else "minor"}"

    /** Compact id used in exercise params and lesson refs: "C", "F#", "Bb" (major) or "Am", "C#m", "Ebm" (minor). */
    val code: String get() = if (isMajor) tonicName else "${tonicName}m"
    val defaultScale: ScaleType get() = if (isMajor) ScaleType.MAJOR else ScaleType.HARMONIC_MINOR
    val usesFlats: Boolean get() = fifths < 0

    fun relative(): MusicKey = MusicKey(fifths, if (isMajor) Mode.MINOR else Mode.MAJOR)
    fun parallel(): MusicKey = forTonic(tonic, if (isMajor) Mode.MINOR else Mode.MAJOR)

    /** The key one step clockwise (+1) or anticlockwise (-1) round the circle of fifths, wrapped into the 24 practice keys. */
    fun neighbour(steps: Int): MusicKey = forTonic(Math.floorMod(tonic + 7 * steps, 12), mode)

    fun scalePitchClasses(type: ScaleType = defaultScale): IntArray = IntArray(7) { Math.floorMod(tonic + type.steps[it], 12) }

    /** Pitch (MIDI) of scale degree [degree] counted from the tonic at [tonicMidi]. */
    fun degreePitch(tonicMidi: Int, degree: Int, type: ScaleType = defaultScale): Int = tonicMidi + type.offset(degree)

    /** Letter used for a (0-based, possibly negative) scale degree. */
    fun letterOfDegree(degree: Int): Int = Math.floorMod(tonicLetter + degree, 7)

    /** 0..6 scale degree of [pc] in [type], or -1. */
    fun degreeOf(pc: Int, type: ScaleType = defaultScale): Int {
        val off = Math.floorMod(pc - tonic, 12)
        return type.steps.indexOf(off)
    }

    /** Lowest MIDI note >= [atLeast] whose pitch class is the tonic. */
    fun tonicAtOrAbove(atLeast: Int): Int = atLeast + Math.floorMod(tonic - atLeast, 12)

    /**
     * Spells [midi] in this key: diatonic notes use the scale letter (minor keys accept natural,
     * harmonic and melodic forms), chromatic notes use sharps in sharp keys and flats in flat keys.
     */
    fun spell(midi: Int, type: ScaleType = defaultScale): String {
        val pc = Math.floorMod(midi, 12)
        val types = if (isMajor) listOf(type) else listOf(type, ScaleType.NATURAL_MINOR, ScaleType.HARMONIC_MINOR, ScaleType.MELODIC_MINOR)
        for (t in types) {
            val d = degreeOf(pc, t)
            if (d >= 0) return spellWithLetter(midi, letterOfDegree(d))
        }
        val natural = LETTER_PC.indexOf(pc)
        if (natural >= 0) return spellWithLetter(midi, natural)
        return if (fifths >= 0) spellWithLetter(midi, LETTER_PC.indexOf(Math.floorMod(pc - 1, 12)))
        else spellWithLetter(midi, LETTER_PC.indexOf(Math.floorMod(pc + 1, 12)))
    }

    override fun toString(): String = name

    companion object {
        /** Majors from Db (5 flats) to F# (6 sharps). */
        val MAJORS: List<MusicKey> = (-5..6).map { MusicKey(it, Mode.MAJOR) }

        /** Minors from Eb minor (6 flats) to G# minor (5 sharps). */
        val MINORS: List<MusicKey> = (-6..5).map { MusicKey(it, Mode.MINOR) }

        /** The 24 practice keys. */
        val ALL24: List<MusicKey> = MAJORS + MINORS

        /** Majors in circle-of-fifths order starting at C, going clockwise. */
        val CIRCLE_MAJORS: List<MusicKey> = listOf(0, 1, 2, 3, 4, 5, 6, -5, -4, -3, -2, -1).map { MusicKey(it, Mode.MAJOR) }
        val CIRCLE_MINORS: List<MusicKey> = listOf(0, 1, 2, 3, 4, 5, -6, -5, -4, -3, -2, -1).map { MusicKey(it, Mode.MINOR) }

        val C_MAJOR = MusicKey(0, Mode.MAJOR)
        val A_MINOR = MusicKey(0, Mode.MINOR)

        /** The practice key (one of [ALL24]) with tonic pitch class [pc]. */
        fun forTonic(pc: Int, mode: Mode): MusicKey =
            (if (mode == Mode.MAJOR) MAJORS else MINORS).first { it.tonic == Math.floorMod(pc, 12) }

        /** Parses "C", "F#", "Gb", "Bb", "Am", "c#m", "Ebm", "D# minor", "F major". */
        fun parse(text: String): MusicKey {
            val t = text.trim()
            val m = Regex("^([A-Ga-g])(#|b|♯|♭)?\\s*(m|min|minor|maj|major|M)?$").matchEntire(t)
                ?: throw IllegalArgumentException("Bad key: $text")
            val minor = m.groupValues[3].let { it == "m" || it == "min" || it == "minor" } ||
                (m.groupValues[3].isEmpty() && m.groupValues[1][0].isLowerCase())
            return parse(m.groupValues[1] + m.groupValues[2], if (minor) Mode.MINOR else Mode.MAJOR)
        }

        fun parse(tonic: String, mode: Mode): MusicKey {
            val letter = "CDEFGAB".indexOf(tonic[0].uppercaseChar())
            require(letter >= 0) { "Bad tonic: $tonic" }
            val acc = when (tonic.drop(1)) { "" -> 0; "#", "♯" -> 1; "b", "♭" -> -1; else -> throw IllegalArgumentException("Bad tonic: $tonic") }
            val pc = Math.floorMod(LETTER_PC[letter] + acc, 12)
            return (-7..7).map { MusicKey(it, mode) }.firstOrNull { it.tonicLetter == letter && it.tonic == pc }
                ?: forTonic(pc, mode)
        }
    }
}
