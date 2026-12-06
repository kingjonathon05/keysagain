package app.keysagain.content.score

import app.keysagain.content.theory.Chord
import app.keysagain.content.theory.ChordQuality
import app.keysagain.content.theory.MusicKey
import app.keysagain.model.Mode
import app.keysagain.model.Score

/**
 * Writes a [Score] as MusicXML 4.0 (score-partwise, one piano part on two staves).
 *
 * Used for built-in pieces and generated exercises so the notation renderer can engrave them with
 * the intended spellings, fingerings, ties and chord symbols. Notes that cross a barline are split
 * and tied; durations that are not a single written value are split into tied values; overlapping
 * notes on one staff are spread over extra voices.
 */
object MusicXmlWriter {
    private class Segment(
        val staff: Int, val voicePref: Int, val pitch: Int, val spelling: String?, val start: Long, val duration: Long,
        val finger: Int?, val tieStop: Boolean, val tieStart: Boolean,
    )

    private class Event(val start: Long, val duration: Long, val voicePref: Int, val notes: MutableList<Segment>) {
        val end get() = start + duration
    }

    private class Lane(val voicePref: Int) {
        var cursor = Long.MIN_VALUE
        val events = ArrayList<Event>()
    }

    private class DurValue(val ticks: Long, val type: String, val dots: Int, val triplet: Boolean)

    fun write(score: Score): String {
        val ks = score.keySignatures.firstOrNull()
        val key = MusicKey((ks?.fifths ?: 0).coerceIn(-7, 7), ks?.mode ?: Mode.MAJOR)
        val values = durationTable(score.ticksPerQuarter)
        val measures = score.measures
        val segmentsByMeasure = Array(measures.size) { ArrayList<Segment>() }

        val tiedStarts = HashSet<Triple<Int, Int, Long>>()
        for (n in score.notes) if (n.tiedFromPrevious) tiedStarts += Triple(n.hand.ordinal, n.pitch, n.startTick)

        for (n in score.notes) {
            var start = n.startTick
            val end = n.endTick
            var first = true
            var mi = ScoreBuilder.measureIndexAt(measures, start).coerceIn(0, measures.size - 1)
            while (start < end && mi < measures.size) {
                val m = measures[mi]
                val mEnd = m.startTick + m.lengthTicks
                val segEnd = if (mi == measures.size - 1) end else minOf(end, mEnd)
                val last = segEnd >= end
                segmentsByMeasure[mi] += Segment(
                    staff = n.staff.coerceIn(1, 2), voicePref = n.voice, pitch = n.pitch, spelling = n.spelling,
                    start = start, duration = segEnd - start, finger = if (first) n.finger else null,
                    tieStop = if (first) n.tiedFromPrevious else true,
                    tieStart = !last || Triple(n.hand.ordinal, n.pitch, end) in tiedStarts,
                )
                first = false
                start = segEnd
                mi++
            }
        }

        val sb = StringBuilder(4096 + score.notes.size * 220)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\"?>\n")
        sb.append("<!DOCTYPE score-partwise PUBLIC \"-//Recordare//DTD MusicXML 4.0 Partwise//EN\" \"http://www.musicxml.org/dtds/partwise.dtd\">\n")
        sb.append("<score-partwise version=\"4.0\">\n")
        sb.append("  <work><work-title>").append(esc(score.title)).append("</work-title></work>\n")
        sb.append("  <identification>")
        score.composer?.let { sb.append("<creator type=\"composer\">").append(esc(it)).append("</creator>") }
        sb.append("<encoding><software>Keys Again</software></encoding></identification>\n")
        sb.append("  <part-list><score-part id=\"P1\"><part-name>Piano</part-name></score-part></part-list>\n")
        sb.append("  <part id=\"P1\">\n")

        var prevTime: Pair<Int, Int>? = null
        for ((mi, m) in measures.withIndex()) {
            val mStart = m.startTick
            val mEnd = m.startTick + m.lengthTicks
            sb.append("    <measure number=\"").append(m.number).append('"')
            if (m.number == 0) sb.append(" implicit=\"yes\"")
            sb.append(">\n")
            val ts = m.timeSignature.numerator to m.timeSignature.denominator
            if (mi == 0) {
                sb.append("      <attributes><divisions>").append(score.ticksPerQuarter).append("</divisions>")
                sb.append("<key><fifths>").append(key.fifths).append("</fifths><mode>").append(if (key.isMajor) "major" else "minor").append("</mode></key>")
                sb.append("<time><beats>").append(ts.first).append("</beats><beat-type>").append(ts.second).append("</beat-type></time>")
                sb.append("<staves>2</staves><clef number=\"1\"><sign>G</sign><line>2</line></clef><clef number=\"2\"><sign>F</sign><line>4</line></clef></attributes>\n")
                val bpm = score.tempos.firstOrNull()?.bpm ?: 100.0
                val bpmText = if (bpm % 1.0 == 0.0) bpm.toLong().toString() else "%.1f".format(java.util.Locale.ROOT, bpm)
                sb.append("      <direction placement=\"above\"><direction-type><metronome><beat-unit>quarter</beat-unit><per-minute>")
                    .append(bpmText).append("</per-minute></metronome></direction-type><sound tempo=\"").append(bpmText).append("\"/></direction>\n")
            } else if (prevTime != ts) {
                sb.append("      <attributes><time><beats>").append(ts.first).append("</beats><beat-type>").append(ts.second).append("</beat-type></time></attributes>\n")
            }
            prevTime = ts

            for (cs in score.chordSymbols) if (cs.tick in mStart until mEnd) appendHarmony(sb, cs.symbol, cs.tick - mStart)
            for (d in score.dynamics) if (d.tick in mStart until mEnd) appendDynamic(sb, d.mark, d.tick - mStart)

            var position = mStart
            for (staff in 1..2) {
                val lanes = buildLanes(segmentsByMeasure[mi].filter { it.staff == staff })
                if (lanes.isEmpty()) {
                    if (position > mStart) { backup(sb, position - mStart); position = mStart }
                    sb.append("      <note><rest measure=\"yes\"/><duration>").append(m.lengthTicks).append("</duration><voice>")
                        .append((staff - 1) * 4 + 1).append("</voice><staff>").append(staff).append("</staff></note>\n")
                    position = mEnd
                    continue
                }
                for ((li, lane) in lanes.withIndex()) {
                    if (position > mStart) { backup(sb, position - mStart); position = mStart }
                    val voice = (staff - 1) * 4 + li + 1
                    var cursor = mStart
                    for (e in lane.events) {
                        if (e.start > cursor) appendRests(sb, e.start - cursor, voice, staff, values)
                        appendEvent(sb, e, voice, staff, key, values)
                        cursor = e.end
                    }
                    if (li == 0 && cursor < mEnd) { appendRests(sb, mEnd - cursor, voice, staff, values); cursor = mEnd }
                    position = cursor
                }
            }
            sb.append("    </measure>\n")
        }
        sb.append("  </part>\n</score-partwise>\n")
        return sb.toString()
    }

    private fun buildLanes(segments: List<Segment>): List<Lane> {
        if (segments.isEmpty()) return emptyList()
        val events = ArrayList<Event>()
        val byKey = LinkedHashMap<Triple<Long, Long, Int>, Event>()
        for (s in segments.sortedWith(compareBy({ it.start }, { it.voicePref }, { it.pitch }))) {
            val k = Triple(s.start, s.duration, s.voicePref)
            val e = byKey.getOrPut(k) { Event(s.start, s.duration, s.voicePref, ArrayList()).also { events += it } }
            if (e.notes.none { it.pitch == s.pitch }) e.notes += s
        }
        val lanes = ArrayList<Lane>()
        for (e in events.sortedWith(compareBy({ it.start }, { it.voicePref }))) {
            val lane = lanes.firstOrNull { it.voicePref == e.voicePref && it.cursor <= e.start }
                ?: lanes.firstOrNull { it.cursor <= e.start }
                ?: Lane(e.voicePref).also { lanes += it }
            lane.events += e
            lane.cursor = e.end
        }
        return lanes.sortedBy { it.voicePref }.let { sorted ->
            // Keep the lane holding the earliest event first so voice 1 always starts the measure.
            val primary = sorted.minByOrNull { it.events.first().start * 16 + it.voicePref }!!
            listOf(primary) + (sorted - primary)
        }
    }

    private fun appendEvent(sb: StringBuilder, e: Event, voice: Int, staff: Int, key: MusicKey, values: List<DurValue>) {
        val pieces = decompose(e.duration, values)
        val notes = e.notes.sortedBy { it.pitch }
        for ((pi, piece) in pieces.withIndex()) {
            val firstPiece = pi == 0
            val lastPiece = pi == pieces.size - 1
            for ((ni, s) in notes.withIndex()) {
                sb.append("      <note>")
                if (ni > 0) sb.append("<chord/>")
                val (step, alter, octave) = pitchParts(s.pitch, s.spelling, key)
                sb.append("<pitch><step>").append(step).append("</step>")
                if (alter != 0) sb.append("<alter>").append(alter).append("</alter>")
                sb.append("<octave>").append(octave).append("</octave></pitch>")
                sb.append("<duration>").append(piece.ticks).append("</duration>")
                val stop = if (firstPiece) s.tieStop else true
                val start = if (lastPiece) s.tieStart else true
                if (stop) sb.append("<tie type=\"stop\"/>")
                if (start) sb.append("<tie type=\"start\"/>")
                sb.append("<voice>").append(voice).append("</voice>")
                appendType(sb, piece)
                sb.append("<staff>").append(staff).append("</staff>")
                val finger = if (firstPiece) s.finger else null
                if (stop || start || finger != null) {
                    sb.append("<notations>")
                    if (stop) sb.append("<tied type=\"stop\"/>")
                    if (start) sb.append("<tied type=\"start\"/>")
                    if (finger != null) sb.append("<technical><fingering>").append(finger).append("</fingering></technical>")
                    sb.append("</notations>")
                }
                sb.append("</note>\n")
            }
        }
    }

    private fun appendRests(sb: StringBuilder, ticks: Long, voice: Int, staff: Int, values: List<DurValue>) {
        for (piece in decompose(ticks, values)) {
            sb.append("      <note><rest/><duration>").append(piece.ticks).append("</duration><voice>").append(voice).append("</voice>")
            appendType(sb, piece)
            sb.append("<staff>").append(staff).append("</staff></note>\n")
        }
    }

    private fun appendType(sb: StringBuilder, v: DurValue) {
        sb.append("<type>").append(v.type).append("</type>")
        repeat(v.dots) { sb.append("<dot/>") }
        if (v.triplet) sb.append("<time-modification><actual-notes>3</actual-notes><normal-notes>2</normal-notes></time-modification>")
    }

    private fun backup(sb: StringBuilder, ticks: Long) {
        sb.append("      <backup><duration>").append(ticks).append("</duration></backup>\n")
    }

    private fun appendHarmony(sb: StringBuilder, symbol: String, offset: Long) {
        val m = Regex("^([A-G])(#|b)?([^/]*)(?:/([A-G])(#|b)?)?$").matchEntire(symbol.trim())
        val chord = Chord.parse(symbol)
        if (m == null || chord == null) return
        sb.append("      <harmony><root><root-step>").append(m.groupValues[1]).append("</root-step>")
        alterOf(m.groupValues[2]).takeIf { it != 0 }?.let { sb.append("<root-alter>").append(it).append("</root-alter>") }
        sb.append("</root><kind text=\"").append(esc(m.groupValues[3])).append("\">").append(kindName(chord.quality)).append("</kind>")
        if (m.groupValues[4].isNotEmpty()) {
            sb.append("<bass><bass-step>").append(m.groupValues[4]).append("</bass-step>")
            alterOf(m.groupValues[5]).takeIf { it != 0 }?.let { sb.append("<bass-alter>").append(it).append("</bass-alter>") }
            sb.append("</bass>")
        }
        if (offset > 0) sb.append("<offset>").append(offset).append("</offset>")
        sb.append("</harmony>\n")
    }

    private val DYNAMICS = setOf("ppp", "pp", "p", "mp", "mf", "f", "ff", "fff", "sf", "sfz", "fp", "rf", "rfz", "fz")

    private fun appendDynamic(sb: StringBuilder, mark: String, offset: Long) {
        sb.append("      <direction placement=\"below\"><direction-type>")
        if (mark in DYNAMICS) sb.append("<dynamics><").append(mark).append("/></dynamics>")
        else sb.append("<words>").append(esc(mark)).append("</words>")
        sb.append("</direction-type>")
        if (offset > 0) sb.append("<offset>").append(offset).append("</offset>")
        sb.append("<staff>1</staff></direction>\n")
    }

    private fun kindName(q: ChordQuality): String = when (q) {
        ChordQuality.MAJOR -> "major"
        ChordQuality.MINOR -> "minor"
        ChordQuality.DIMINISHED -> "diminished"
        ChordQuality.AUGMENTED -> "augmented"
        ChordQuality.SUS2 -> "suspended-second"
        ChordQuality.SUS4 -> "suspended-fourth"
        ChordQuality.DOMINANT_7 -> "dominant"
        ChordQuality.MAJOR_7 -> "major-seventh"
        ChordQuality.MINOR_7 -> "minor-seventh"
        ChordQuality.HALF_DIMINISHED_7 -> "half-diminished"
        ChordQuality.DIMINISHED_7 -> "diminished-seventh"
        ChordQuality.MAJOR_6 -> "major-sixth"
        ChordQuality.MINOR_6 -> "minor-sixth"
    }

    private fun alterOf(acc: String): Int = when (acc) { "#" -> 1; "##" -> 2; "b" -> -1; "bb" -> -2; else -> 0 }

    private val SPELLING = Regex("^([A-G])(##|#|bb|b)?(-?\\d+)$")
    private val STEP_PC = intArrayOf(0, 2, 4, 5, 7, 9, 11)

    /** (step, alter, octave) from the note's spelling when it agrees with the pitch, else spelled in [key]. */
    internal fun pitchParts(pitch: Int, spelling: String?, key: MusicKey): Triple<Char, Int, Int> {
        for (text in listOf(spelling, key.spell(pitch))) {
            val m = text?.let { SPELLING.matchEntire(it) } ?: continue
            val step = m.groupValues[1][0]
            val alter = alterOf(m.groupValues[2])
            val octave = m.groupValues[3].toInt()
            if ((octave + 1) * 12 + STEP_PC["CDEFGAB".indexOf(step)] + alter == pitch) return Triple(step, alter, octave)
        }
        error("Unspellable pitch $pitch")
    }

    private fun durationTable(tpq: Int): List<DurValue> {
        val q = tpq.toLong()
        val bases = listOf("whole" to q * 4, "half" to q * 2, "quarter" to q, "eighth" to q / 2, "16th" to q / 4, "32nd" to q / 8, "64th" to q / 16)
        val out = ArrayList<DurValue>()
        for ((name, t) in bases) {
            if (t <= 0) continue
            out += DurValue(t, name, 0, false)
            if (t * 3 % 2 == 0L) out += DurValue(t * 3 / 2, name, 1, false)
            if (t * 7 % 4 == 0L) out += DurValue(t * 7 / 4, name, 2, false)
            if (t * 2 % 3 == 0L) out += DurValue(t * 2 / 3, name, 0, true)
        }
        return out.sortedWith(compareByDescending<DurValue> { it.ticks }.thenBy { it.triplet }.thenBy { it.dots })
    }

    private fun decompose(ticks: Long, values: List<DurValue>): List<DurValue> {
        values.firstOrNull { it.ticks == ticks && !it.triplet }?.let { return listOf(it) }
        values.firstOrNull { it.ticks == ticks }?.let { return listOf(it) }
        val plainUnit = values.filter { !it.triplet }.minOf { it.ticks }
        val allowTriplets = ticks % plainUnit != 0L
        val out = ArrayList<DurValue>()
        var rest = ticks
        while (rest > 0) {
            val v = values.firstOrNull { it.ticks <= rest && (allowTriplets || !it.triplet) && (it.dots == 0 || out.isEmpty()) }
            if (v == null) {
                // Not expressible as written values: keep the exact duration on the smallest written value.
                out += DurValue(rest, values.last().type, 0, false)
                break
            }
            out += v
            rest -= v.ticks
        }
        return out
    }

    private fun esc(s: String): String = buildString(s.length) {
        for (c in s) when (c) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;"); '\'' -> append("&apos;")
            else -> append(c)
        }
    }
}
