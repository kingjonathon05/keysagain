package app.keysagain.notation.notate

/** Pitch spelling: chooses letter + alteration for a MIDI pitch in a key. */
internal object Spelling {
    /** Natural pitch class of each letter C D E F G A B. */
    val NATURAL_PC = intArrayOf(0, 2, 4, 5, 7, 9, 11)
    const val LETTERS = "CDEFGAB"
    private val SHARP_ORDER = intArrayOf(3, 0, 4, 1, 5, 2, 6) // F C G D A E B
    private val FLAT_ORDER = intArrayOf(6, 2, 5, 1, 4, 0, 3)  // B E A D G C F

    class Spelled(val step: Int, val alter: Int, val octave: Int) {
        val diatonic get() = octave * 7 + step
        override fun toString() = "${LETTERS[step]}${if (alter > 0) "#".repeat(alter) else "b".repeat(-alter)}$octave"
    }

    /** Alteration (-1, 0, +1) the key signature gives each letter. */
    fun keyAlters(fifths: Int): IntArray {
        val a = IntArray(7)
        if (fifths > 0) for (i in 0 until fifths.coerceAtMost(7)) a[SHARP_ORDER[i]] = 1
        if (fifths < 0) for (i in 0 until (-fifths).coerceAtMost(7)) a[FLAT_ORDER[i]] = -1
        return a
    }

    /** Parses a written spelling like "F#4" / "Bb3" / "Cb5"; null when absent or inconsistent with [pitch]. */
    fun parse(spelling: String?, pitch: Int): Spelled? {
        if (spelling.isNullOrBlank()) return null
        val m = Regex("^([A-Ga-g])(#{1,2}|b{1,2}|x)?(-?\\d+)$").matchEntire(spelling.trim()) ?: return null
        val step = LETTERS.indexOf(m.groupValues[1].uppercase()[0])
        val acc = m.groupValues[2]
        val alter = when {
            acc == "x" -> 2
            acc.startsWith("#") -> acc.length
            acc.startsWith("b") -> -acc.length
            else -> 0
        }
        val octave = m.groupValues[3].toInt()
        if ((octave + 1) * 12 + NATURAL_PC[step] + alter != pitch) return null
        return Spelled(step, alter, octave)
    }

    fun spell(pitch: Int, fifths: Int, written: String? = null): Spelled {
        parse(written, pitch)?.let { return it }
        val pc = pitch.mod(12)
        val keyAlter = keyAlters(fifths)
        // Diatonic in the key?
        for (l in 0 until 7) if ((NATURAL_PC[l] + keyAlter[l]).mod(12) == pc) return make(pitch, l, keyAlter[l])
        val sharpward = fifths > 0 || (fifths == 0 && pc != 3 && pc != 10)
        if (sharpward) {
            for (l in 0 until 7) if ((NATURAL_PC[l] + keyAlter[l] + 1).mod(12) == pc && keyAlter[l] + 1 <= 2) return make(pitch, l, keyAlter[l] + 1)
            for (l in 0 until 7) if (NATURAL_PC[l] == pc) return make(pitch, l, 0)
            for (l in 0 until 7) if ((NATURAL_PC[l] + 1).mod(12) == pc) return make(pitch, l, 1)
        } else {
            for (l in 0 until 7) if ((NATURAL_PC[l] + keyAlter[l] - 1).mod(12) == pc && keyAlter[l] - 1 >= -2) return make(pitch, l, keyAlter[l] - 1)
            for (l in 0 until 7) if (NATURAL_PC[l] == pc) return make(pitch, l, 0)
            for (l in 0 until 7) if ((NATURAL_PC[l] - 1).mod(12) == pc) return make(pitch, l, -1)
        }
        return make(pitch, 0, pc) // unreachable for valid input
    }

    private fun make(pitch: Int, step: Int, alter: Int): Spelled {
        val octave = Math.floorDiv(pitch - alter - NATURAL_PC[step], 12) - 1
        return Spelled(step, alter, octave)
    }
}
