package app.keysagain.importer.leadsheet

/**
 * A parsed chord symbol such as "F#m7b5", "Bbmaj7" or "G/B".
 * [intervals] are semitones above the root (always containing 0), sorted.
 */
data class ParsedChord(
    val symbol: String,
    val root: Int,
    val intervals: List<Int>,
    val bass: Int? = null,
    val rootUsesFlat: Boolean = false,
    val isMinor: Boolean = false,
) {
    /** Pitch classes sounded by the chord (bass included). */
    val pitchClasses: Set<Int> get() = intervals.map { (root + it) % 12 }.toSet() + listOfNotNull(bass)
    val fifth: Int? get() = intervals.firstOrNull { it == 7 } ?: intervals.firstOrNull { it == 6 || it == 8 }
}

class ChordParseException(message: String) : IllegalArgumentException(message)

object ChordSymbols {
    private val LETTER = intArrayOf(9, 11, 0, 2, 4, 5, 7) // A B C D E F G
    val SHARP_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    val FLAT_NAMES = arrayOf("C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B")

    /** Quality suffixes, longest first so "maj7" wins over "m". Values are intervals above the root. */
    private val QUALITIES: List<Pair<String, IntArray>> = listOf(
        "m(maj7)" to intArrayOf(0, 3, 7, 11), "mmaj7" to intArrayOf(0, 3, 7, 11), "minmaj7" to intArrayOf(0, 3, 7, 11),
        "maj13" to intArrayOf(0, 4, 7, 11, 14, 21), "maj11" to intArrayOf(0, 4, 7, 11, 14, 17), "maj9" to intArrayOf(0, 4, 7, 11, 14),
        "maj7" to intArrayOf(0, 4, 7, 11), "Maj7" to intArrayOf(0, 4, 7, 11), "M7" to intArrayOf(0, 4, 7, 11),
        "Δ7" to intArrayOf(0, 4, 7, 11), "Δ" to intArrayOf(0, 4, 7, 11), "maj" to intArrayOf(0, 4, 7), "M" to intArrayOf(0, 4, 7),
        "m7b5" to intArrayOf(0, 3, 6, 10), "min7b5" to intArrayOf(0, 3, 6, 10), "ø7" to intArrayOf(0, 3, 6, 10), "ø" to intArrayOf(0, 3, 6, 10),
        "min13" to intArrayOf(0, 3, 7, 10, 14, 21), "min11" to intArrayOf(0, 3, 7, 10, 14, 17), "min9" to intArrayOf(0, 3, 7, 10, 14),
        "min7" to intArrayOf(0, 3, 7, 10), "min6" to intArrayOf(0, 3, 7, 9), "min" to intArrayOf(0, 3, 7),
        "m13" to intArrayOf(0, 3, 7, 10, 14, 21), "m11" to intArrayOf(0, 3, 7, 10, 14, 17), "m9" to intArrayOf(0, 3, 7, 10, 14),
        "m7" to intArrayOf(0, 3, 7, 10), "m6" to intArrayOf(0, 3, 7, 9), "madd9" to intArrayOf(0, 3, 7, 14), "m" to intArrayOf(0, 3, 7),
        "-7" to intArrayOf(0, 3, 7, 10), "-" to intArrayOf(0, 3, 7),
        "dim7" to intArrayOf(0, 3, 6, 9), "°7" to intArrayOf(0, 3, 6, 9), "o7" to intArrayOf(0, 3, 6, 9),
        "dim" to intArrayOf(0, 3, 6), "°" to intArrayOf(0, 3, 6), "o" to intArrayOf(0, 3, 6),
        "aug7" to intArrayOf(0, 4, 8, 10), "+7" to intArrayOf(0, 4, 8, 10), "7#5" to intArrayOf(0, 4, 8, 10),
        "aug" to intArrayOf(0, 4, 8), "+" to intArrayOf(0, 4, 8),
        "7sus4" to intArrayOf(0, 5, 7, 10), "7sus2" to intArrayOf(0, 2, 7, 10), "7sus" to intArrayOf(0, 5, 7, 10),
        "sus2" to intArrayOf(0, 2, 7), "sus4" to intArrayOf(0, 5, 7), "sus" to intArrayOf(0, 5, 7),
        "13" to intArrayOf(0, 4, 7, 10, 14, 21), "11" to intArrayOf(0, 4, 7, 10, 14, 17), "9" to intArrayOf(0, 4, 7, 10, 14),
        "7" to intArrayOf(0, 4, 7, 10), "6/9" to intArrayOf(0, 4, 7, 9, 14), "69" to intArrayOf(0, 4, 7, 9, 14),
        "6" to intArrayOf(0, 4, 7, 9), "add9" to intArrayOf(0, 4, 7, 14), "add2" to intArrayOf(0, 2, 4, 7),
        "add11" to intArrayOf(0, 4, 7, 17), "5" to intArrayOf(0, 7), "" to intArrayOf(0, 4, 7),
    )

    private val ALTERATION = Regex("""^\(?([b#+-])(5|9|11|13)\)?""")
    private val ADD = Regex("""^\(?add(9|11|13|2|4|6)\)?""")

    /** True for "N.C.", "NC", "N/C" and similar no-chord markers. */
    fun isNoChord(token: String): Boolean = token.uppercase().replace(".", "").replace("/", "") == "NC"

    fun parseOrNull(symbol: String): ParsedChord? = try { parse(symbol) } catch (_: ChordParseException) { null }

    fun parse(symbol: String): ParsedChord {
        val s = symbol.trim()
        if (s.isEmpty()) throw ChordParseException("Empty chord")
        // Slash bass: only treat "/" as a bass marker when followed by a note name (so "6/9" stays a quality).
        val slash = s.lastIndexOf('/')
        var body = s
        var bass: Int? = null
        if (slash > 0 && slash < s.length - 1 && s[slash + 1].uppercaseChar() in 'A'..'G') {
            val (bassPc, used, _) = parseRoot(s, slash + 1) ?: throw ChordParseException("Bad bass in $symbol")
            if (slash + 1 + used != s.length) throw ChordParseException("Unexpected text after bass in $symbol")
            bass = bassPc
            body = s.substring(0, slash)
        }
        val (root, rootLen, flat) = parseRoot(body, 0) ?: throw ChordParseException("Not a chord: $symbol")
        var rest = body.substring(rootLen)
        val quality = QUALITIES.firstOrNull { rest.startsWith(it.first) }
            ?: throw ChordParseException("Unknown chord quality in $symbol")
        val intervals = quality.second.toMutableSet()
        rest = rest.substring(quality.first.length)
        // Alterations and additions: b9, #11, (b5), add9 ...
        var guard = 0
        while (rest.isNotEmpty() && guard++ < 8) {
            rest = rest.removePrefix(",").trimStart()
            if (rest.isEmpty()) break
            val add = ADD.find(rest)
            if (add != null) {
                intervals += when (add.groupValues[1]) { "9", "2" -> 14; "11", "4" -> 17; "13", "6" -> 21; else -> 14 }
                rest = rest.substring(add.value.length); continue
            }
            val alt = ALTERATION.find(rest) ?: throw ChordParseException("Unexpected \"$rest\" in $symbol")
            val sign = if (alt.groupValues[1] == "#" || alt.groupValues[1] == "+") 1 else -1
            when (alt.groupValues[2]) {
                "5" -> { intervals -= 7; intervals += 7 + sign }
                "9" -> { intervals -= 14; intervals += 14 + sign; if (10 !in intervals && 11 !in intervals) intervals += 10 }
                "11" -> { intervals -= 17; intervals += 17 + sign }
                "13" -> { intervals -= 21; intervals += 21 + sign }
            }
            rest = rest.substring(alt.value.length)
        }
        if (rest.isNotEmpty()) throw ChordParseException("Unexpected \"$rest\" in $symbol")
        val sorted = intervals.sorted()
        return ParsedChord(
            symbol = s,
            root = root,
            intervals = sorted,
            bass = bass?.takeIf { it != root },
            rootUsesFlat = flat,
            isMinor = 3 in sorted && 4 !in sorted,
        )
    }

    /** Returns (pitch class, characters consumed, spelled with a flat) for a note name at [start]. */
    fun parseRoot(s: String, start: Int): Triple<Int, Int, Boolean>? {
        if (start >= s.length) return null
        val letter = s[start].uppercaseChar()
        if (letter !in 'A'..'G') return null
        var pc = LETTER[letter - 'A']
        var i = start + 1
        var flat = false
        while (i < s.length) {
            when (s[i]) {
                '#', '♯' -> pc += 1
                'b', '♭' -> {
                    // "Bb" is B-flat but in "Cb5"? ambiguous; treat 'b' as flat only when it is directly after the letter or another accidental.
                    pc -= 1; flat = true
                }
                else -> break
            }
            i++
        }
        return Triple(pc.mod(12), i - start, flat)
    }

    fun name(pc: Int, preferFlats: Boolean): String = (if (preferFlats) FLAT_NAMES else SHARP_NAMES)[pc.mod(12)]
}
