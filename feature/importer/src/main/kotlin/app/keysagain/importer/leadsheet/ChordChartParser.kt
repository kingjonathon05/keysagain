package app.keysagain.importer.leadsheet

import app.keysagain.model.TimeSignature

/** One chord (or no-chord when [chord] is null) occupying [beats] beats starting at [beat] within its bar. */
data class ChartChord(val beat: Int, val beats: Int, val chord: ParsedChord?)

data class ChartBar(val chords: List<ChartChord>)

data class ChordChart(
    val title: String?,
    val bpm: Double?,
    val timeSignature: TimeSignature,
    /** Key as written ("G", "Em"), if the chart declares one. */
    val key: String?,
    val bars: List<ChartBar>,
    /** Tokens that could not be read, with their line number (1-based). Parsing continues past them. */
    val warnings: List<String>,
)

class ChordChartException(message: String) : IllegalArgumentException(message)

/**
 * Parses pasted chord charts, e.g.
 * ```
 * Title: Let It Be
 * Tempo: 72
 * 4/4
 * [Verse]
 * | C | G | Am | F |
 * | C / G / | F / C / |
 * |: Am | F :| x2
 * | % | N.C. |
 * C G Am F
 * ```
 * Bars are split on `|`. Inside a bar, `/` or `.` repeats the previous chord for one beat; with no slashes the
 * chords share the bar evenly (front-loaded). `%` repeats the previous bar. `|:` … `:|` repeats once, or
 * `xN` times when followed by `xN`. Lines without bar lines hold one chord per bar.
 */
object ChordChartParser {
    private val HEADER = Regex("""^\s*(title|tempo|bpm|time|key|artist)\s*[:=]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val TIME = Regex("""^\s*(\d{1,2})\s*/\s*(\d{1,2})\s*$""")
    private val BPM = Regex("""(\d{2,3}(?:\.\d+)?)""")
    private val REPEAT_COUNT = Regex("""^[xX×](\d{1,2})$""")
    private val WS = Regex("\\s+")
    private val SECTION = Regex("""^\s*(\[[^\]]*]|[A-Za-z][A-Za-z0-9 ]{0,24}:)\s*$""")

    fun parse(text: String): ChordChart {
        var title: String? = null
        var bpm: Double? = null
        var key: String? = null
        var ts = TimeSignature(4, 4)
        val warnings = ArrayList<String>()
        // Raw bars as token lists, before time-signature-dependent beat allocation.
        val rawBars = ArrayList<List<String>>()
        var repeatStart = -1

        text.lineSequence().forEachIndexed { lineNo, rawLine ->
            val line = stripInlineSections(rawLine.substringBefore("//").trim())
            if (line.isBlank()) return@forEachIndexed
            HEADER.matchEntire(line)?.let { m ->
                val value = m.groupValues[2].trim()
                when (m.groupValues[1].lowercase()) {
                    "title" -> title = value
                    "tempo", "bpm" -> {
                        val v = BPM.find(value)?.value?.toDoubleOrNull()?.takeIf { it in 20.0..300.0 }
                        if (v != null) bpm = v else warnings += "Line ${lineNo + 1}: tempo \"$value\" not understood"
                    }
                    "time" -> {
                        val t = TIME.matchEntire(value)
                        if (t != null) ts = timeSig(t) else warnings += "Line ${lineNo + 1}: time signature \"$value\" not understood"
                    }
                    "key" -> key = value
                }
                return@forEachIndexed
            }
            TIME.matchEntire(line)?.let { ts = timeSig(it); return@forEachIndexed }
            if (SECTION.matches(line)) return@forEachIndexed
            if (line.lowercase().endsWith("bpm")) { BPM.find(line)?.value?.toDoubleOrNull()?.let { bpm = it }; return@forEachIndexed }

            if ('|' !in line) {
                // One chord per bar; "x3" repeats the previous bar.
                for (tok in line.split(WS).filter { it.isNotBlank() }) {
                    val rep = REPEAT_COUNT.matchEntire(tok)
                    if (rep != null) repeatLast(rawBars, rep.groupValues[1].toInt()) else rawBars.add(listOf(tok))
                }
                return@forEachIndexed
            }

            // Bar-line syntax as a token stream: "|", "|:", ":|", "xN" and chord words.
            val stream = line.replace("||", "|").replace("|:", " \u0001 ").replace(":|", " \u0002 ").replace("|", " | ")
                .split(WS).filter { it.isNotBlank() }
            val current = ArrayList<String>()
            fun flush() {
                if (current.isEmpty()) return
                if (current.size == 1 && current[0] == "%") {
                    if (rawBars.isEmpty()) warnings += "Line ${lineNo + 1}: % with no previous bar" else rawBars += rawBars.last()
                } else rawBars += current.toList()
                current.clear()
            }
            var i = 0
            while (i < stream.size) {
                val t = stream[i]
                when {
                    t == "|" -> flush()
                    t == "\u0001" -> { flush(); repeatStart = rawBars.size }
                    t == "\u0002" -> {
                        flush()
                        // Look past bar lines for an "xN" count.
                        var j = i + 1
                        while (j < stream.size && stream[j] == "|") j++
                        var times = 2
                        REPEAT_COUNT.matchEntire(stream.getOrElse(j) { "" })?.let { times = it.groupValues[1].toInt().coerceIn(1, 16); i = j }
                        val from = if (repeatStart in 0..rawBars.size) repeatStart else 0
                        val section = rawBars.subList(from, rawBars.size).toList()
                        repeat(times - 1) { rawBars.addAll(section) }
                        repeatStart = -1
                    }
                    REPEAT_COUNT.matches(t) -> { flush(); repeatLast(rawBars, REPEAT_COUNT.matchEntire(t)!!.groupValues[1].toInt()) }
                    else -> current += t
                }
                i++
            }
            flush()
        }

        if (rawBars.isEmpty()) throw ChordChartException("No chords found. Write bars like | C | Am | F G |")
        val beatsPerBar = ts.numerator
        val bars = ArrayList<ChartBar>(rawBars.size)
        var previous: ParsedChord? = null
        for ((barIdx, tokens) in rawBars.withIndex()) {
            val slots = ArrayList<ParsedChord?>() // one entry per written token: a chord, null (N.C.), or "continue"
            val continues = ArrayList<Boolean>()
            for (tok in tokens) {
                when {
                    tok == "/" || tok == "." || tok == "-" -> { slots += previous; continues += true }
                    tok == "%" -> { slots += previous; continues += true }
                    ChordSymbols.isNoChord(tok) -> { slots += null; continues += false; previous = null }
                    else -> {
                        val c = ChordSymbols.parseOrNull(tok.trim(',', ';'))
                        if (c == null) { warnings += "Bar ${barIdx + 1}: \"$tok\" is not a chord"; continue }
                        slots += c; continues += false; previous = c
                    }
                }
            }
            if (slots.isEmpty()) continue
            bars += ChartBar(allocate(slots, continues, beatsPerBar))
        }
        if (bars.isEmpty()) throw ChordChartException("No readable chords found")
        return ChordChart(title, bpm, ts, key, bars, warnings)
    }

    /** Spreads the written tokens across [beats] beats and merges continuation slashes into the chord before them. */
    private fun allocate(slots: List<ParsedChord?>, continues: List<Boolean>, beats: Int): List<ChartChord> {
        // With one token per beat (e.g. "C / G /") each token is a beat; otherwise tokens share the bar evenly.
        val beatCounts = IntArray(slots.size)
        distribute(beatCounts, beats)
        val out = ArrayList<ChartChord>()
        var beat = 0
        for (i in slots.indices) {
            val n = beatCounts[i]
            if (n == 0) continue
            if (continues[i] && out.isNotEmpty()) {
                val last = out.removeAt(out.size - 1)
                out += last.copy(beats = last.beats + n)
            } else {
                out += ChartChord(beat, n, slots[i])
            }
            beat += n
        }
        return out
    }

    private fun distribute(counts: IntArray, beats: Int) {
        val n = counts.size
        if (n >= beats) {
            // More chords than beats: the first [beats] get one beat each, the rest are dropped.
            for (i in 0 until n) counts[i] = if (i < beats) 1 else 0
            return
        }
        val base = beats / n
        var rem = beats % n
        for (i in 0 until n) { counts[i] = base + if (rem > 0) 1 else 0; if (rem > 0) rem-- }
    }

    /** "xN" after a bar: the bar is played N times in total. */
    private fun repeatLast(bars: MutableList<List<String>>, times: Int) {
        if (bars.isEmpty()) return
        val last = bars.last()
        repeat((times - 1).coerceIn(0, 15)) { bars.add(last) }
    }

    private fun stripInlineSections(line: String): String = line.replace(Regex("""\[[^\]]*]"""), " ").trim()

    private fun timeSig(m: MatchResult): TimeSignature {
        val num = m.groupValues[1].toInt().coerceIn(1, 16)
        val den = m.groupValues[2].toInt().let { if (it in setOf(1, 2, 4, 8, 16)) it else 4 }
        return TimeSignature(num, den)
    }
}
