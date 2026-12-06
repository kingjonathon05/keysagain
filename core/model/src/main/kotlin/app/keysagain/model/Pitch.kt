package app.keysagain.model

/** Shared pitch helpers. */
object Pitch {
    private val SHARP = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    private val FLAT = arrayOf("C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B")
    const val MIDDLE_C = 60

    fun name(note: Int, preferFlats: Boolean = false): String = (if (preferFlats) FLAT else SHARP)[note.mod(12)] + (note / 12 - 1)
    fun pitchClass(note: Int): Int = note.mod(12)
    fun isBlack(note: Int): Boolean = pitchClass(note) in intArrayOf(1, 3, 6, 8, 10)
    fun frequency(note: Int): Double = 440.0 * Math.pow(2.0, (note - 69) / 12.0)

    /** Parses "C4", "F#3", "Bb5". */
    fun parse(name: String): Int {
        val m = Regex("^([A-Ga-g])([#b]*)(-?\\d+)$").matchEntire(name.trim()) ?: error("Bad pitch: $name")
        val base = intArrayOf(0, 2, 4, 5, 7, 9, 11)["CDEFGAB".indexOf(m.groupValues[1].uppercase())]
        val acc = m.groupValues[2].count { it == '#' } - m.groupValues[2].count { it == 'b' }
        return (m.groupValues[3].toInt() + 1) * 12 + base + acc
    }
}
