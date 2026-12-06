package app.keysagain.notation.importer

import app.keysagain.model.ChordSymbol
import app.keysagain.model.DynamicMark
import app.keysagain.model.Hand
import app.keysagain.model.KeySignature
import app.keysagain.model.Measure
import app.keysagain.model.Mode
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.ScoreSource
import app.keysagain.model.TempoChange
import app.keysagain.model.TimeSignature
import app.keysagain.notation.importer.Xml.attr
import app.keysagain.notation.importer.Xml.child
import app.keysagain.notation.importer.Xml.childText
import app.keysagain.notation.importer.Xml.children
import app.keysagain.notation.importer.Xml.path
import org.w3c.dom.Element
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * MusicXML (partwise or timewise, 1.0–4.0) to [Score].
 *
 * Handles divisions changes, chords, ties, backup/forward, voices, multi-staff parts, key and
 * time changes, tempo (sound tempo or metronome marks), dynamics, fingering and harmony.
 * Grace notes are dropped (they carry no duration). Repeats are not expanded.
 */
internal object MusicXmlImporter {

    /** Upper bound for ticks per quarter: the MIDI header division field is 15 bits. */
    private const val MAX_TPQ = 32_767L
    private const val BASE_TPQ = 480L

    fun parse(xml: String, id: String): Score {
        val doc = Xml.parse(xml)
        val root = doc.documentElement ?: error("Empty MusicXML document")
        val timewise = when (root.tagName) {
            "score-partwise" -> false
            "score-timewise" -> true
            else -> throw IllegalArgumentException("Not a MusicXML score: <${root.tagName}>")
        }

        val partNames = LinkedHashMap<String, String>()
        root.child("part-list")?.children("score-part")?.forEach { sp ->
            val pid = sp.attr("id") ?: return@forEach
            partNames[pid] = sp.childText("part-name").orEmpty().ifBlank { sp.childText("part-abbreviation").orEmpty() }
        }

        // partId -> list of (measure attributes element, measure content element)
        val partMeasures = LinkedHashMap<String, MutableList<Pair<Element, Element>>>()
        if (!timewise) {
            for (part in root.children("part")) {
                val pid = part.attr("id") ?: "P${partMeasures.size + 1}"
                partMeasures.getOrPut(pid) { ArrayList() } += part.children("measure").map { it to it }
            }
        } else {
            for (m in root.children("measure")) {
                for (part in m.children("part")) {
                    val pid = part.attr("id") ?: continue
                    partMeasures.getOrPut(pid) { ArrayList() } += m to part
                }
            }
        }
        require(partMeasures.isNotEmpty()) { "MusicXML score has no parts" }

        val tpq = chooseTicksPerQuarter(partMeasures.values.flatMap { list -> list.map { it.second } })

        val parts = partMeasures.map { (pid, measures) ->
            parsePart(pid, partNames[pid].orEmpty(), measures, tpq)
        }

        return assemble(id, root, parts, tpq, xml)
    }

    // ---------------------------------------------------------------- ticks per quarter

    private fun chooseTicksPerQuarter(measures: List<Element>): Int {
        var l = BASE_TPQ
        for (m in measures) for (a in m.children("attributes")) {
            val d = a.childText("divisions")?.toDoubleOrNull()?.roundToLong() ?: continue
            if (d <= 0) continue
            val next = lcm(l, d)
            if (next > MAX_TPQ) return BASE_TPQ.toInt()
            l = next
        }
        return l.toInt()
    }

    private fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)
    private fun lcm(a: Long, b: Long): Long = a / gcd(a, b) * b

    // ---------------------------------------------------------------- per-part parsing

    private class RawNote(
        val relTick: Long, val dur: Long, val pitch: Int, val staff: Int, val voice: Int,
        val tieStart: Boolean, val tieStop: Boolean, val finger: Int?, val spelling: String, val velocityAttr: Int?,
    )

    private class MeasureContent(val numberAttr: String?, val implicit: Boolean) {
        val notes = ArrayList<RawNote>()
        val dynamics = ArrayList<Triple<Long, String, Int?>>() // relTick, mark, velocity from <sound dynamics>
        val tempos = ArrayList<Pair<Long, Double>>()
        val harmonies = ArrayList<Pair<Long, String>>()
        var time: TimeSignature? = null
        var key: Pair<Int, Mode>? = null
        var keyRelTick = 0L
        var contentLength = 0L
    }

    private class PartData(val id: String, val name: String) {
        var staves = 1
        val clefSigns = HashMap<Int, String>()
        val measures = ArrayList<MeasureContent>()
        val pitchSum: Long get() = measures.sumOf { m -> m.notes.sumOf { it.pitch.toLong() } }
        val noteCount: Int get() = measures.sumOf { it.notes.size }
        val avgPitch: Double get() = if (noteCount == 0) 60.0 else pitchSum.toDouble() / noteCount
    }

    private fun parsePart(pid: String, name: String, measures: List<Pair<Element, Element>>, tpq: Int): PartData {
        val part = PartData(pid, name)
        var divisions = 1.0
        for ((attrsEl, content) in measures) {
            val mc = MeasureContent(attrsEl.attr("number"), attrsEl.attr("implicit") == "yes")
            var pos = 0L
            var maxPos = 0L
            var lastNoteStart = 0L
            fun ticks(div: Double): Long = (div * tpq / divisions).roundToLong()

            for (el in content.children()) {
                when (el.tagName) {
                    "attributes" -> {
                        el.childText("divisions")?.toDoubleOrNull()?.takeIf { it > 0 }?.let { divisions = it }
                        el.childText("staves")?.toIntOrNull()?.let { part.staves = max(part.staves, it) }
                        el.children("key").firstOrNull()?.let { k ->
                            val fifths = k.childText("fifths")?.toIntOrNull()
                            if (fifths != null) {
                                val mode = if (k.childText("mode")?.lowercase() == "minor") Mode.MINOR else Mode.MAJOR
                                mc.key = fifths.coerceIn(-7, 7) to mode
                                mc.keyRelTick = pos
                            }
                        }
                        el.children("time").firstOrNull()?.let { t -> parseTime(t)?.let { mc.time = it } }
                        for (clef in el.children("clef")) {
                            val n = clef.attr("number")?.toIntOrNull() ?: 1
                            clef.childText("sign")?.let { part.clefSigns.putIfAbsent(n, it.uppercase()) }
                        }
                    }
                    "note" -> {
                        if (el.child("grace") != null) continue
                        val isChord = el.child("chord") != null
                        val dur = ticks(el.childText("duration")?.toDoubleOrNull() ?: 0.0)
                        val start = if (isChord) lastNoteStart else pos
                        if (!isChord) {
                            lastNoteStart = pos
                            pos += dur
                        }
                        maxPos = max(maxPos, max(pos, start + dur))
                        if (el.child("cue") != null || el.child("rest") != null) continue
                        val pitchEl = el.child("pitch") ?: continue // unpitched percussion is skipped
                        val step = pitchEl.childText("step")?.uppercase()?.firstOrNull() ?: continue
                        val letter = "CDEFGAB".indexOf(step).takeIf { it >= 0 } ?: continue
                        val alter = pitchEl.childText("alter")?.toDoubleOrNull()?.let { Math.round(it).toInt() } ?: 0
                        val octave = pitchEl.childText("octave")?.toIntOrNull() ?: 4
                        val midi = (octave + 1) * 12 + NATURAL_PC[letter] + alter
                        if (midi !in 0..127) continue
                        val ties = el.children("tie").mapNotNull { it.attr("type") } +
                            el.children("notations").flatMap { n -> n.children("tied").mapNotNull { it.attr("type") } }
                        val finger = el.children("notations").asSequence()
                            .mapNotNull { it.child("technical") }
                            .flatMap { it.children("fingering").asSequence() }
                            .mapNotNull { f -> f.textContent.trim().firstOrNull { it in '1'..'5' }?.digitToInt() }
                            .firstOrNull()
                        val velocityAttr = el.attr("dynamics")?.toDoubleOrNull()?.let { (it * 0.9).roundToInt127() }
                        val spelling = "$step" + (if (alter > 0) "#".repeat(alter) else "b".repeat(-alter)) + octave
                        mc.notes += RawNote(
                            relTick = start, dur = dur, pitch = midi,
                            staff = el.childText("staff")?.toIntOrNull() ?: 1,
                            voice = el.childText("voice")?.toIntOrNull() ?: 1,
                            tieStart = "start" in ties, tieStop = "stop" in ties || "continue" in ties,
                            finger = finger, spelling = spelling, velocityAttr = velocityAttr,
                        )
                    }
                    "backup" -> pos = (pos - ticks(el.childText("duration")?.toDoubleOrNull() ?: 0.0)).coerceAtLeast(0)
                    "forward" -> {
                        pos += ticks(el.childText("duration")?.toDoubleOrNull() ?: 0.0)
                        maxPos = max(maxPos, pos)
                    }
                    "direction" -> {
                        val tick = (pos + ticks(el.childText("offset")?.toDoubleOrNull() ?: 0.0)).coerceAtLeast(0)
                        parseDirection(el, tick, mc)
                    }
                    "sound" -> el.attr("tempo")?.toDoubleOrNull()?.takeIf { it > 0 }?.let { mc.tempos += pos to it }
                    "harmony" -> {
                        val tick = (pos + ticks(el.childText("offset")?.toDoubleOrNull() ?: 0.0)).coerceAtLeast(0)
                        parseHarmony(el)?.let { mc.harmonies += tick to it }
                    }
                }
            }
            mc.contentLength = maxPos
            part.measures += mc
        }
        return part
    }

    private fun Double.roundToInt127(): Int = Math.round(this).toInt().coerceIn(1, 127)

    private fun parseTime(t: Element): TimeSignature? {
        if (t.child("senza-misura") != null) return null
        val beats = t.children("beats").map { b -> b.textContent.trim().split('+').sumOf { it.trim().toIntOrNull() ?: 0 } }
        val types = t.children("beat-type").mapNotNull { it.textContent.trim().toIntOrNull() }
        if (beats.isEmpty() || types.isEmpty()) return null
        if (beats.size == 1 || types.size == 1) {
            val n = beats.sum()
            return if (n > 0 && types[0] > 0) TimeSignature(n, types[0]) else null
        }
        // Composite like 3/8 + 2/4: express over the largest denominator.
        val den = types.max()
        val num = beats.zip(types).sumOf { (b, ty) -> b * (den / ty) }
        return if (num > 0) TimeSignature(num, den) else null
    }

    private val DYNAMIC_TAGS = setOf(
        "p", "pp", "ppp", "pppp", "ppppp", "pppppp", "f", "ff", "fff", "ffff", "fffff", "ffffff",
        "mp", "mf", "sf", "sfp", "sfpp", "fp", "rf", "rfz", "sfz", "sffz", "fz", "n", "pf", "sfzp",
    )

    private fun parseDirection(el: Element, tick: Long, mc: MeasureContent) {
        val sound = el.child("sound")
        val soundTempo = sound?.attr("tempo")?.toDoubleOrNull()?.takeIf { it > 0 }
        val soundDyn = sound?.attr("dynamics")?.toDoubleOrNull()?.let { (it * 0.9).roundToInt127() }
        var metronomeBpm: Double? = null
        for (dt in el.children("direction-type")) {
            for (c in dt.children()) {
                when (c.tagName) {
                    "dynamics" -> for (d in c.children()) {
                        val mark = if (d.tagName == "other-dynamics") d.textContent.trim() else d.tagName
                        if (mark.isNotEmpty() && (mark in DYNAMIC_TAGS || d.tagName == "other-dynamics")) mc.dynamics += Triple(tick, mark, soundDyn)
                    }
                    "words" -> {
                        val w = c.textContent.trim().lowercase()
                        when {
                            w.startsWith("cresc") -> mc.dynamics += Triple(tick, "cresc.", null)
                            w.startsWith("decresc") -> mc.dynamics += Triple(tick, "decresc.", null)
                            w.startsWith("dim") -> mc.dynamics += Triple(tick, "dim.", null)
                        }
                    }
                    "wedge" -> when (c.attr("type")) {
                        "crescendo" -> mc.dynamics += Triple(tick, "cresc.", null)
                        "diminuendo" -> mc.dynamics += Triple(tick, "dim.", null)
                    }
                    "metronome" -> {
                        val unit = c.childText("beat-unit") ?: continue
                        val perMinute = c.childText("per-minute")?.let { Regex("\\d+(\\.\\d+)?").find(it)?.value?.toDoubleOrNull() } ?: continue
                        val dots = c.children("beat-unit-dot").size
                        val quarters = BEAT_UNIT_QUARTERS[unit] ?: continue
                        var mult = quarters
                        var add = quarters
                        repeat(dots) { add /= 2; mult += add }
                        metronomeBpm = perMinute * mult
                    }
                }
            }
        }
        (soundTempo ?: metronomeBpm)?.let { mc.tempos += tick to it }
        // A <sound dynamics> without a printed mark still sets the playback level.
        if (soundDyn != null && mc.dynamics.none { it.first == tick }) mc.dynamics += Triple(tick, "", soundDyn)
    }

    private val BEAT_UNIT_QUARTERS = mapOf(
        "whole" to 4.0, "half" to 2.0, "quarter" to 1.0, "eighth" to 0.5, "16th" to 0.25, "32nd" to 0.125, "breve" to 8.0,
    )

    private val KIND_SUFFIX = mapOf(
        "major" to "", "minor" to "m", "augmented" to "+", "diminished" to "dim",
        "dominant" to "7", "major-seventh" to "maj7", "minor-seventh" to "m7", "diminished-seventh" to "dim7",
        "augmented-seventh" to "+7", "half-diminished" to "m7b5", "major-minor" to "m(maj7)",
        "major-sixth" to "6", "minor-sixth" to "m6", "dominant-ninth" to "9", "major-ninth" to "maj9",
        "minor-ninth" to "m9", "dominant-11th" to "11", "major-11th" to "maj11", "minor-11th" to "m11",
        "dominant-13th" to "13", "major-13th" to "maj13", "minor-13th" to "m13",
        "suspended-second" to "sus2", "suspended-fourth" to "sus4", "power" to "5",
        "pedal" to "ped", "Neapolitan" to "N6", "Italian" to "It+6", "French" to "Fr+6", "German" to "Ger+6", "Tristan" to "Tristan",
    )

    private fun accidental(alter: Int) = if (alter > 0) "#".repeat(alter) else "b".repeat(-alter)

    internal fun parseHarmony(el: Element): String? {
        val kindEl = el.child("kind")
        val kind = kindEl?.textContent?.trim().orEmpty()
        if (kind == "none") return "N.C."
        val rootEl = el.child("root") ?: return null
        val rootStep = rootEl.childText("root-step")?.uppercase() ?: return null
        val rootAlter = rootEl.childText("root-alter")?.toDoubleOrNull()?.let { Math.round(it).toInt() } ?: 0
        val sb = StringBuilder(rootStep).append(accidental(rootAlter))
        val text = kindEl?.attr("text")
        if (text != null && (text.isNotEmpty() || kind == "major")) {
            sb.append(text)
        } else {
            sb.append(KIND_SUFFIX[kind] ?: "")
            for (d in el.children("degree")) {
                val value = d.childText("degree-value") ?: continue
                val alter = d.childText("degree-alter")?.toDoubleOrNull()?.let { Math.round(it).toInt() } ?: 0
                when (d.childText("degree-type")) {
                    "add" -> sb.append("add").append(accidental(alter)).append(value)
                    "alter" -> sb.append(accidental(alter)).append(value)
                    "subtract" -> sb.append("no").append(value)
                }
            }
        }
        el.path("bass", "bass-step")?.textContent?.trim()?.uppercase()?.let { b ->
            val bAlter = el.path("bass", "bass-alter")?.textContent?.trim()?.toDoubleOrNull()?.let { Math.round(it).toInt() } ?: 0
            sb.append('/').append(b).append(accidental(bAlter))
        }
        return sb.toString()
    }

    // ---------------------------------------------------------------- assembly

    private fun assemble(id: String, root: Element, parts: List<PartData>, tpq: Int, xml: String): Score {
        // Which parts carry the piano, and which hand each staff is.
        val pianoParts = parts.filter { it.staves >= 2 }
        val handOf: (PartData, Int) -> Hand?
        val used: List<PartData>
        when {
            pianoParts.isNotEmpty() -> {
                val piano = pianoParts.firstOrNull { p -> PIANO_NAMES.any { p.name.lowercase().contains(it) } } ?: pianoParts.first()
                used = listOf(piano)
                handOf = { _, staff -> if (staff >= 2) Hand.LEFT else Hand.RIGHT }
            }
            parts.size == 2 && parts.all { it.noteCount > 0 } -> {
                used = parts
                val right = if (parts[0].avgPitch >= parts[1].avgPitch) parts[0] else parts[1]
                handOf = { p, _ -> if (p === right) Hand.RIGHT else Hand.LEFT }
            }
            else -> {
                used = parts
                handOf = { p, staff -> if (p.clefSigns[staff] == "F" || (p.clefSigns[staff] == null && p.avgPitch < 55.0)) Hand.LEFT else Hand.RIGHT }
            }
        }

        val measureCount = parts.maxOf { it.measures.size }
        val master = used.first()

        // Measure timing: lengths come from the longest content across all parts.
        val measures = ArrayList<Measure>(measureCount)
        var time = TimeSignature(4, 4)
        var start = 0L
        var lastNumber = 0
        for (i in 0 until measureCount) {
            val mc = master.measures.getOrNull(i) ?: parts.firstNotNullOf { it.measures.getOrNull(i) }
            (mc.time ?: parts.firstNotNullOfOrNull { it.measures.getOrNull(i)?.time })?.let { time = it }
            val nominal = tpq.toLong() * 4 * time.numerator / time.denominator
            val content = parts.maxOf { it.measures.getOrNull(i)?.contentLength ?: 0L }
            val length = when {
                content <= 0 -> nominal
                mc.implicit || i == 0 || i == measureCount - 1 -> content
                else -> max(content, nominal)
            }
            val number = mc.numberAttr?.let { Regex("^-?\\d+").find(it.trim())?.value?.toIntOrNull() } ?: (lastNumber + 1)
            lastNumber = number
            measures += Measure(i, number, start, length, time)
            start += length
        }

        // Notes
        data class Pending(val pitch: Int, val start: Long, val dur: Long, val hand: Hand, val staff: Int, val voice: Int, val measure: Int, val finger: Int?, val vel: Int?, val tiedFrom: Boolean, val spelling: String)
        val pending = ArrayList<Pending>()
        for (p in used) {
            for ((i, mc) in p.measures.withIndex()) {
                val m = measures[i]
                for (n in mc.notes) {
                    val hand = handOf(p, n.staff) ?: continue
                    if (n.dur <= 0) continue
                    pending += Pending(n.pitch, m.startTick + n.relTick, n.dur, hand, if (hand == Hand.LEFT) 2 else 1, n.voice, i, n.finger, n.velocityAttr, n.tieStop, n.spelling)
                }
            }
        }

        // Dynamics (from the used parts) and velocities.
        val dynamics = ArrayList<DynamicMark>()
        val levels = ArrayList<Pair<Long, Int>>()
        for (p in used) for ((i, mc) in p.measures.withIndex()) for ((rel, mark, vel) in mc.dynamics) {
            val tick = measures[i].startTick + rel
            if (mark.isNotEmpty()) dynamics += DynamicMark(tick, mark)
            (vel ?: DYNAMIC_VELOCITY[mark])?.let { levels += tick to it }
        }
        dynamics.sortBy { it.tick }
        levels.sortBy { it.first }
        val dedupedDynamics = dynamics.distinctBy { it.tick to it.mark }

        // Ties: a stop note that continues an open chain is marked tiedFromPrevious only when a
        // matching earlier note ends exactly where it starts (tolerates sloppy exports).
        pending.sortWith(compareBy<Pending>({ it.start }, { it.pitch }))
        val openEnds = HashMap<Long, Long>() // key(hand,pitch) -> end tick of the most recent note
        val notes = ArrayList<ScoreNote>(pending.size)
        val seen = HashMap<Long, Int>() // (start, pitch) -> index in notes, for de-duplicating unisons
        for (n in pending) {
            val key = (n.hand.ordinal.toLong() shl 8) or n.pitch.toLong()
            val tied = n.tiedFrom && openEnds[key]?.let { kotlin.math.abs(it - n.start) <= tpq / 32 } == true
            openEnds[key] = max(openEnds[key] ?: 0L, n.start + n.dur)
            val dupKey = (n.start shl 8) or n.pitch.toLong()
            val existing = seen[dupKey]
            if (existing != null) {
                val e = notes[existing]
                if (n.dur > e.durationTicks) notes[existing] = e.copy(durationTicks = n.dur, finger = e.finger ?: n.finger)
                continue
            }
            val velocity = n.vel ?: levelAt(levels, n.start)
            seen[dupKey] = notes.size
            notes += ScoreNote(
                id = 0, pitch = n.pitch, startTick = n.start, durationTicks = n.dur, hand = n.hand, staff = n.staff,
                voice = n.voice, measureIndex = n.measure, finger = n.finger, velocity = velocity,
                tiedFromPrevious = tied, spelling = n.spelling,
            )
        }
        val sorted = notes.sortedWith(compareBy<ScoreNote>({ it.startTick }, { it.pitch })).mapIndexed { i, n -> n.copy(id = i) }

        // Tempos, keys, harmony (from every part; first occurrence per tick wins).
        val tempos = parts.flatMap { p -> p.measures.flatMapIndexed { i, mc -> mc.tempos.map { (rel, bpm) -> TempoChange(measures[i].startTick + rel, bpm) } } }
            .sortedBy { it.tick }.distinctBy { it.tick }
            .fold(ArrayList<TempoChange>()) { acc, t -> if (acc.lastOrNull()?.bpm != t.bpm) acc += t; acc }
        val keys = ArrayList<KeySignature>()
        for ((i, mc) in master.measures.withIndex()) {
            val (fifths, mode) = mc.key ?: continue
            val tick = measures[i].startTick + mc.keyRelTick
            if (keys.lastOrNull()?.let { it.fifths == fifths && it.mode == mode } == true) continue
            keys += KeySignature(tick, fifths, mode)
        }
        if (keys.isEmpty() || keys.first().tick != 0L) keys.add(0, KeySignature(0, keys.firstOrNull()?.fifths ?: 0, keys.firstOrNull()?.mode ?: Mode.MAJOR))
        val chords = parts.flatMap { p -> p.measures.flatMapIndexed { i, mc -> mc.harmonies.map { (rel, s) -> ChordSymbol(measures[i].startTick + rel, s) } } }
            .sortedBy { it.tick }.distinctBy { it.tick }

        val title = root.path("work", "work-title")?.textContent?.trim()?.takeIf { it.isNotEmpty() }
            ?: root.childText("movement-title")?.takeIf { it.isNotEmpty() }
            ?: root.children("credit").firstOrNull { c -> c.childText("credit-type") == "title" }?.childText("credit-words")
            ?: root.children("credit").firstNotNullOfOrNull { it.childText("credit-words")?.takeIf { w -> w.isNotEmpty() } }
            ?: "Untitled"
        val composer = root.child("identification")?.children("creator")?.firstOrNull { it.attr("type") == "composer" }?.textContent?.trim()?.takeIf { it.isNotEmpty() }
            ?: root.children("credit").firstOrNull { c -> c.childText("credit-type") == "composer" }?.childText("credit-words")

        return Score(
            id = id, title = title, composer = composer, ticksPerQuarter = tpq,
            notes = sorted, measures = measures,
            tempos = tempos.ifEmpty { listOf(TempoChange(0, 100.0)) }.let { if (it.first().tick != 0L) listOf(TempoChange(0, it.first().bpm)) + it else it },
            keySignatures = keys, chordSymbols = chords, dynamics = dedupedDynamics,
            musicXml = xml, source = ScoreSource.MUSICXML,
        )
    }

    private fun levelAt(levels: List<Pair<Long, Int>>, tick: Long): Int? {
        var v: Int? = null
        for ((t, vel) in levels) { if (t <= tick) v = vel else break }
        return v
    }

    private val PIANO_NAMES = listOf("piano", "pno", "klavier", "keyboard", "pianoforte")

    val NATURAL_PC = intArrayOf(0, 2, 4, 5, 7, 9, 11)

    /** Expected velocity for a dynamic level (accents leave the level unchanged). */
    val DYNAMIC_VELOCITY = mapOf(
        "pppppp" to 8, "ppppp" to 12, "pppp" to 16, "ppp" to 24, "pp" to 36, "p" to 49, "mp" to 64,
        "mf" to 80, "f" to 96, "ff" to 112, "fff" to 120, "ffff" to 124, "fffff" to 126, "ffffff" to 127,
        "fp" to 49, "sfp" to 49, "sfpp" to 36, "pf" to 96, "n" to 8,
    )
}
