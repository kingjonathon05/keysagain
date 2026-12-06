package app.keysagain.content.score

import app.keysagain.model.Hand
import app.keysagain.model.Pitch

/**
 * Compact text notation used to author the built-in library (one string per voice).
 *
 * ```
 * E4q E4q F4q G4q | G4q F4q E4q D4q | [C4 E4 G4]h. rq | D5h.~ | D5h B4q/2
 * ```
 * - Note: pitch (`C4`, `F#3`, `Bb5`, `E##4`) + duration `w h q e s t` (whole..32nd) + optional dots `.`/`..`,
 *   optional triplet marker `3`, optional tie `~` to the next note of the same pitch, optional `/finger`.
 * - Rest: `r` + duration, e.g. `rq`, `rh.`, `re3`.
 * - Chord: `[C4 E4/3 G4/5]q` (per-note fingers inside the brackets).
 * - `|` is a barline: every bar is checked against the time signature (the first may be a pickup, the last
 *   may be short), so transcription slips fail loudly in tests instead of shifting the music.
 */
internal object NoteText {
    private val NOTE = Regex("^([A-G](?:##|#|bb|b)?-?\\d)([whqest])(\\.{0,2})(3?)(~?)(?:/([1-5]))?$")
    private val REST = Regex("^r([whqest])(\\.{0,2})(3?)$")
    private val CHORD = Regex("^\\[(.+)]([whqest])(\\.{0,2})(3?)(~?)$")
    private val CHORD_NOTE = Regex("^([A-G](?:##|#|bb|b)?-?\\d)(?:/([1-5]))?$")

    class Error(message: String) : IllegalArgumentException(message)

    /**
     * Parses [text] into [builder] on ([hand], [voice]). [label] names the piece/voice in error messages.
     * Returns the end tick.
     */
    fun write(builder: ScoreBuilder, hand: Hand, voice: Int, text: String, label: String): Long {
        val q = builder.ticksPerQuarter.toLong()
        val full = builder.measureTicks
        val pickup = builder.pickupTicks
        var tick = 0L
        var barStart = 0L
        var bar = 0
        val pendingTies = HashSet<Int>()

        fun checkBar(isLast: Boolean) {
            val len = tick - barStart
            val expected = if (bar == 0 && pickup > 0) pickup else full
            val ok = if (isLast) len in 0..expected else len == expected
            if (!ok) throw Error("$label: bar ${bar + 1} lasts ${len.toDouble() / q} quarters, expected ${expected.toDouble() / q}")
            barStart = tick
            bar++
        }

        for (token in tokenize(text)) {
            if (token == "|") { checkBar(false); continue }
            val nm = NOTE.matchEntire(token)
            val rm = if (nm == null) REST.matchEntire(token) else null
            val cmatch = if (nm == null && rm == null) CHORD.matchEntire(token) else null
            when {
                nm != null -> {
                    val spelled = nm.groupValues[1]
                    val pitch = Pitch.parse(spelled)
                    val dur = duration(nm.groupValues[2], nm.groupValues[3], nm.groupValues[4], q, token, label)
                    val tied = pendingTies.contains(pitch)
                    pendingTies.clear()
                    builder.note(hand, pitch, tick, dur, nm.groupValues[6].toIntOrNull(), voice, spelled, tied)
                    if (nm.groupValues[5] == "~") pendingTies += pitch
                    tick += dur
                }
                rm != null -> {
                    pendingTies.clear()
                    tick += duration(rm.groupValues[1], rm.groupValues[2], rm.groupValues[3], q, token, label)
                }
                cmatch != null -> {
                    val dur = duration(cmatch.groupValues[2], cmatch.groupValues[3], cmatch.groupValues[4], q, token, label)
                    val previousTies = HashSet(pendingTies)
                    pendingTies.clear()
                    for (part in cmatch.groupValues[1].trim().split(Regex("\\s+"))) {
                        val cm = CHORD_NOTE.matchEntire(part) ?: throw Error("$label: bad chord note '$part' in '$token'")
                        val pitch = Pitch.parse(cm.groupValues[1])
                        builder.note(hand, pitch, tick, dur, cm.groupValues[2].toIntOrNull(), voice, cm.groupValues[1], pitch in previousTies)
                        if (cmatch.groupValues[5] == "~") pendingTies += pitch
                    }
                    tick += dur
                }
                else -> throw Error("$label: cannot read '$token'")
            }
        }
        checkBar(true)
        return tick
    }

    private fun duration(letter: String, dots: String, triplet: String, q: Long, token: String, label: String): Long {
        var d = when (letter) {
            "w" -> q * 4; "h" -> q * 2; "q" -> q; "e" -> q / 2; "s" -> q / 4; "t" -> q / 8
            else -> throw Error("$label: bad duration in '$token'")
        }
        d = when (dots.length) { 1 -> d * 3 / 2; 2 -> d * 7 / 4; else -> d }
        if (triplet == "3") d = d * 2 / 3
        return d
    }

    internal fun tokenize(text: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isWhitespace() -> i++
                c == '|' -> { out += "|"; i++ }
                c == '[' -> {
                    val close = text.indexOf(']', i)
                    require(close > i) { "Unclosed chord in: $text" }
                    var j = close + 1
                    while (j < text.length && !text[j].isWhitespace() && text[j] != '|') j++
                    out += text.substring(i, j); i = j
                }
                else -> {
                    var j = i
                    while (j < text.length && !text[j].isWhitespace() && text[j] != '|') j++
                    out += text.substring(i, j); i = j
                }
            }
        }
        return out
    }
}
