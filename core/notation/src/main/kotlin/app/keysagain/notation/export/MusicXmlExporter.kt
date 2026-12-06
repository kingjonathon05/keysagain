package app.keysagain.notation.export

import app.keysagain.model.Mode
import app.keysagain.model.Score
import app.keysagain.notation.notate.BeamKind
import app.keysagain.notation.notate.NotatedEvent
import app.keysagain.notation.notate.NotatedMeasure
import app.keysagain.notation.notate.NotatedNote
import app.keysagain.notation.notate.NotatedScore
import app.keysagain.notation.notate.Notator
import app.keysagain.notation.notate.Spelling
import app.keysagain.notation.notate.beamGroups
import app.keysagain.notation.notate.beamKind
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Score to partwise MusicXML 4.0: one piano part with a grand staff (or a single staff when only
 * one hand plays), voices 1–4 on staff 1 and 5–8 on staff 2 as MuseScore writes them.
 */
internal object MusicXmlExporter {

    fun export(score: Score): String {
        val ns = Notator.notate(score)
        val sb = StringBuilder(64 * 1024)
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="no"?>""").append('\n')
        sb.append("""<!DOCTYPE score-partwise PUBLIC "-//Recordare//DTD MusicXML 4.0 Partwise//EN" "http://www.musicxml.org/dtds/partwise.dtd">""").append('\n')
        sb.append("""<score-partwise version="4.0">""").append('\n')
        sb.append("  <work>\n    <work-title>").esc(score.title).append("</work-title>\n  </work>\n")
        sb.append("  <identification>\n")
        score.composer?.let { sb.append("    <creator type=\"composer\">").esc(it).append("</creator>\n") }
        sb.append("    <encoding>\n      <software>Keys Again</software>\n      <encoding-date>").append(LocalDate.now()).append("</encoding-date>\n")
        sb.append("      <supports element=\"accidental\" type=\"yes\"/>\n      <supports element=\"beam\" type=\"yes\"/>\n      <supports element=\"stem\" type=\"no\"/>\n")
        sb.append("    </encoding>\n  </identification>\n")
        sb.append(
            """
            |  <part-list>
            |    <score-part id="P1">
            |      <part-name>Piano</part-name>
            |      <part-abbreviation>Pno.</part-abbreviation>
            |      <score-instrument id="P1-I1">
            |        <instrument-name>Piano</instrument-name>
            |      </score-instrument>
            |      <midi-instrument id="P1-I1">
            |        <midi-channel>1</midi-channel>
            |        <midi-program>1</midi-program>
            |        <volume>78.7402</volume>
            |        <pan>0</pan>
            |      </midi-instrument>
            |    </score-part>
            |  </part-list>
            |""".trimMargin(),
        )
        sb.append("  <part id=\"P1\">\n")
        val byId = score.notes.associateBy { it.id }
        for (m in ns.measures) writeMeasure(sb, ns, m, score, byId)
        sb.append("  </part>\n</score-partwise>\n")
        return sb.toString()
    }

    private fun writeMeasure(sb: StringBuilder, ns: NotatedScore, m: NotatedMeasure, score: Score, byId: Map<Int, app.keysagain.model.ScoreNote>) {
        val tpq = ns.tpq
        val nominal = tpq.toLong() * 4 * m.time.numerator / m.time.denominator
        val implicit = m.index == 0 && m.length < nominal
        sb.append("    <measure number=\"").append(m.number).append('"')
        if (implicit) sb.append(" implicit=\"yes\"")
        sb.append(">\n")

        if (m.index == 0 || m.keyChange || m.timeChange) {
            sb.append("      <attributes>\n")
            if (m.index == 0) sb.append("        <divisions>").append(tpq).append("</divisions>\n")
            if (m.index == 0 || m.keyChange) {
                val mode = score.keySignatures.lastOrNull { it.tick <= m.startTick }?.mode ?: Mode.MAJOR
                sb.append("        <key>\n          <fifths>").append(m.fifths).append("</fifths>\n          <mode>")
                    .append(if (mode == Mode.MINOR) "minor" else "major").append("</mode>\n        </key>\n")
            }
            if (m.index == 0 || m.timeChange) {
                sb.append("        <time>\n          <beats>").append(m.time.numerator).append("</beats>\n          <beat-type>")
                    .append(m.time.denominator).append("</beat-type>\n        </time>\n")
            }
            if (m.index == 0) {
                if (ns.staves.size > 1) sb.append("        <staves>").append(ns.staves.size).append("</staves>\n")
                for ((i, st) in ns.staves.withIndex()) {
                    sb.append("        <clef")
                    if (ns.staves.size > 1) sb.append(" number=\"").append(i + 1).append('"')
                    sb.append(">\n          <sign>").append(st.clef.sign).append("</sign>\n          <line>").append(st.clef.line).append("</line>\n        </clef>\n")
                }
            }
            sb.append("      </attributes>\n")
        }

        // Directions and harmony are written inside staff 1 / voice 1 at their position.
        val items = ArrayList<Pair<Long, (Long) -> Unit>>()
        for (t in score.tempos) if (t.tick >= m.startTick && t.tick < m.endTick) items += (t.tick - m.startTick) to { off -> tempo(sb, t.bpm, off) }
        for (d in score.dynamics) if (d.tick >= m.startTick && d.tick < m.endTick) items += (d.tick - m.startTick) to { off -> dynamic(sb, d.mark, off) }
        for (c in score.chordSymbols) if (c.tick >= m.startTick && c.tick < m.endTick) items += (c.tick - m.startTick) to { off -> harmony(sb, c.symbol, off) }
        items.sortBy { it.first }
        var nextItem = 0

        var first = true
        for ((si, staff) in m.staves.withIndex()) {
            for (voice in staff.voices) {
                if (!first) sb.append("      <backup>\n        <duration>").append(m.length).append("</duration>\n      </backup>\n")
                first = false
                val voiceNo = si * 4 + voice.number
                val groups = beamGroups(voice).flatMap { g -> g.mapIndexed { i, e -> e to (g to i) } }.toMap()
                for (e in voice.events) {
                    if (si == 0 && voice.number == 1) {
                        while (nextItem < items.size && items[nextItem].first < e.offset + e.duration) {
                            items[nextItem].second(items[nextItem].first - e.offset)
                            nextItem++
                        }
                    }
                    if (e.hidden) {
                        sb.append("      <forward>\n        <duration>").append(e.duration).append("</duration>\n        <voice>").append(voiceNo)
                            .append("</voice>\n")
                        if (ns.staves.size > 1) sb.append("        <staff>").append(si + 1).append("</staff>\n")
                        sb.append("      </forward>\n")
                        continue
                    }
                    writeEvent(sb, ns, e, si, voiceNo, groups[e], byId)
                }
            }
        }
        // Anything left (e.g. directions in an empty staff-1 voice) goes at the end with an offset.
        while (nextItem < items.size) { items[nextItem].second(0); nextItem++ }

        if (m.index == ns.measures.lastIndex) {
            sb.append("      <barline location=\"right\">\n        <bar-style>light-heavy</bar-style>\n      </barline>\n")
        }
        sb.append("    </measure>\n")
    }

    private fun writeEvent(
        sb: StringBuilder, ns: NotatedScore, e: NotatedEvent, si: Int, voiceNo: Int,
        beam: Pair<List<NotatedEvent>, Int>?, byId: Map<Int, app.keysagain.model.ScoreNote>,
    ) {
        val multiStaff = ns.staves.size > 1
        if (e.isRest) {
            sb.append("      <note>\n")
            if (e.measureRest) sb.append("        <rest measure=\"yes\"/>\n") else sb.append("        <rest/>\n")
            sb.append("        <duration>").append(e.duration).append("</duration>\n")
            sb.append("        <voice>").append(voiceNo).append("</voice>\n")
            if (!e.measureRest) {
                sb.append("        <type>").append(e.type.xmlName).append("</type>\n")
                repeat(e.dots) { sb.append("        <dot/>\n") }
                if (e.tuplet) timeModification(sb)
            }
            if (multiStaff) sb.append("        <staff>").append(si + 1).append("</staff>\n")
            if (e.tuplet && (e.tupletStart || e.tupletStop)) {
                sb.append("        <notations>\n")
                tupletMarks(sb, e)
                sb.append("        </notations>\n")
            }
            sb.append("      </note>\n")
            return
        }
        val notes = e.notes
        for ((ni, n) in notes.withIndex()) {
            val source = byId[n.headId]
            sb.append("      <note")
            source?.velocity?.let { sb.append(" dynamics=\"").append(String.format(java.util.Locale.ROOT, "%.2f", it / 0.9)).append('"') }
            sb.append(">\n")
            if (ni > 0) sb.append("        <chord/>\n")
            sb.append("        <pitch>\n          <step>").append(Spelling.LETTERS[n.step]).append("</step>\n")
            if (n.alter != 0) sb.append("          <alter>").append(n.alter).append("</alter>\n")
            sb.append("          <octave>").append(n.octave).append("</octave>\n        </pitch>\n")
            sb.append("        <duration>").append(e.duration).append("</duration>\n")
            if (n.tieStop) sb.append("        <tie type=\"stop\"/>\n")
            if (n.tieStart) sb.append("        <tie type=\"start\"/>\n")
            sb.append("        <voice>").append(voiceNo).append("</voice>\n")
            sb.append("        <type>").append(e.type.xmlName).append("</type>\n")
            repeat(e.dots) { sb.append("        <dot/>\n") }
            if (n.accidental != NotatedNote.NONE) sb.append("        <accidental>").append(accidentalName(n.accidental)).append("</accidental>\n")
            if (e.tuplet) timeModification(sb)
            if (multiStaff) sb.append("        <staff>").append(si + 1).append("</staff>\n")
            if (ni == 0 && beam != null) {
                val (group, idx) = beam
                for (level in 1..e.type.beams.coerceAtMost(6)) {
                    val kind = beamKind(group, idx, level)
                    if (kind == BeamKind.NONE) continue
                    sb.append("        <beam number=\"").append(level).append("\">").append(beamName(kind)).append("</beam>\n")
                }
            }
            val showFinger = n.showFinger && n.finger != null
            val tupletHere = ni == 0 && e.tuplet && (e.tupletStart || e.tupletStop)
            if (n.tieStart || n.tieStop || showFinger || tupletHere) {
                sb.append("        <notations>\n")
                if (n.tieStop) sb.append("          <tied type=\"stop\"/>\n")
                if (n.tieStart) sb.append("          <tied type=\"start\"/>\n")
                if (tupletHere) tupletMarks(sb, e)
                if (showFinger) sb.append("          <technical>\n            <fingering>").append(n.finger).append("</fingering>\n          </technical>\n")
                sb.append("        </notations>\n")
            }
            sb.append("      </note>\n")
        }
    }

    private fun timeModification(sb: StringBuilder) {
        sb.append("        <time-modification>\n          <actual-notes>3</actual-notes>\n          <normal-notes>2</normal-notes>\n        </time-modification>\n")
    }

    private fun tupletMarks(sb: StringBuilder, e: NotatedEvent) {
        if (e.tupletStart) sb.append("          <tuplet type=\"start\" bracket=\"").append(if (e.beamGroup >= 0) "no" else "yes").append("\"/>\n")
        if (e.tupletStop) sb.append("          <tuplet type=\"stop\"/>\n")
    }

    private fun accidentalName(alter: Int) = when (alter) {
        -2 -> "flat-flat"; -1 -> "flat"; 1 -> "sharp"; 2 -> "double-sharp"; else -> "natural"
    }

    private fun beamName(k: BeamKind) = when (k) {
        BeamKind.BEGIN -> "begin"; BeamKind.CONTINUE -> "continue"; BeamKind.END -> "end"
        BeamKind.FORWARD_HOOK -> "forward hook"; BeamKind.BACKWARD_HOOK -> "backward hook"; BeamKind.NONE -> ""
    }

    private fun offset(sb: StringBuilder, off: Long) {
        if (off != 0L) sb.append("        <offset>").append(off).append("</offset>\n")
    }

    private fun tempo(sb: StringBuilder, bpm: Double, off: Long) {
        val shown = bpm.roundToInt()
        sb.append("      <direction placement=\"above\">\n        <direction-type>\n          <metronome parentheses=\"no\">\n")
        sb.append("            <beat-unit>quarter</beat-unit>\n            <per-minute>").append(shown).append("</per-minute>\n")
        sb.append("          </metronome>\n        </direction-type>\n")
        offset(sb, off)
        sb.append("        <staff>1</staff>\n")
        sb.append("        <sound tempo=\"").append(fmt(bpm)).append("\"/>\n      </direction>\n")
    }

    private val DYNAMIC_ELEMENTS = setOf(
        "p", "pp", "ppp", "pppp", "ppppp", "pppppp", "f", "ff", "fff", "ffff", "fffff", "ffffff",
        "mp", "mf", "sf", "sfp", "sfpp", "fp", "rf", "rfz", "sfz", "sffz", "fz", "n", "pf", "sfzp",
    )
    private val LEVEL_VELOCITY = mapOf("ppp" to 24, "pp" to 36, "p" to 49, "mp" to 64, "mf" to 80, "f" to 96, "ff" to 112, "fff" to 120)

    private fun dynamic(sb: StringBuilder, mark: String, off: Long) {
        sb.append("      <direction placement=\"below\">\n        <direction-type>\n")
        when {
            mark in DYNAMIC_ELEMENTS -> sb.append("          <dynamics>\n            <").append(mark).append("/>\n          </dynamics>\n")
            mark.startsWith("cresc") || mark.startsWith("dim") || mark.startsWith("decresc") ->
                sb.append("          <words font-style=\"italic\">").esc(mark).append("</words>\n")
            else -> sb.append("          <dynamics>\n            <other-dynamics>").esc(mark).append("</other-dynamics>\n          </dynamics>\n")
        }
        sb.append("        </direction-type>\n")
        offset(sb, off)
        sb.append("        <staff>1</staff>\n")
        LEVEL_VELOCITY[mark]?.let { sb.append("        <sound dynamics=\"").append(fmt(it / 0.9)).append("\"/>\n") }
        sb.append("      </direction>\n")
    }

    private val KIND_BY_SUFFIX = mapOf(
        "" to "major", "m" to "minor", "min" to "minor", "-" to "minor", "+" to "augmented", "aug" to "augmented",
        "dim" to "diminished", "o" to "diminished", "7" to "dominant", "maj7" to "major-seventh", "M7" to "major-seventh",
        "m7" to "minor-seventh", "min7" to "minor-seventh", "dim7" to "diminished-seventh", "o7" to "diminished-seventh",
        "+7" to "augmented-seventh", "aug7" to "augmented-seventh", "m7b5" to "half-diminished", "ø" to "half-diminished",
        "m(maj7)" to "major-minor", "mMaj7" to "major-minor", "6" to "major-sixth", "m6" to "minor-sixth",
        "9" to "dominant-ninth", "maj9" to "major-ninth", "m9" to "minor-ninth", "11" to "dominant-11th",
        "maj11" to "major-11th", "m11" to "minor-11th", "13" to "dominant-13th", "maj13" to "major-13th",
        "m13" to "minor-13th", "sus2" to "suspended-second", "sus4" to "suspended-fourth", "sus" to "suspended-fourth", "5" to "power",
    )

    private fun harmony(sb: StringBuilder, symbol: String, off: Long) {
        val m = Regex("^([A-Ga-g])([#b]{0,2})(.*?)(?:/([A-Ga-g])([#b]{0,2}))?$").matchEntire(symbol.trim())
        sb.append("      <harmony print-frame=\"no\">\n")
        if (m == null) {
            sb.append("        <root>\n          <root-step>C</root-step>\n        </root>\n")
            sb.append("        <kind text=\"").escAttr(symbol).append("\">none</kind>\n")
        } else {
            val (step, acc, suffix, bassStep, bassAcc) = m.destructured
            sb.append("        <root>\n          <root-step>").append(step.uppercase()).append("</root-step>\n")
            alterOf(acc).takeIf { it != 0 }?.let { sb.append("          <root-alter>").append(it).append("</root-alter>\n") }
            sb.append("        </root>\n")
            val kind = KIND_BY_SUFFIX[suffix] ?: "other"
            sb.append("        <kind text=\"").escAttr(suffix).append("\">").append(kind).append("</kind>\n")
            if (bassStep.isNotEmpty()) {
                sb.append("        <bass>\n          <bass-step>").append(bassStep.uppercase()).append("</bass-step>\n")
                alterOf(bassAcc).takeIf { it != 0 }?.let { sb.append("          <bass-alter>").append(it).append("</bass-alter>\n") }
                sb.append("        </bass>\n")
            }
        }
        offset(sb, off)
        sb.append("      </harmony>\n")
    }

    private fun alterOf(acc: String) = acc.count { it == '#' } - acc.count { it == 'b' }

    private fun fmt(d: Double) = String.format(java.util.Locale.ROOT, "%.2f", d).trimEnd('0').trimEnd('.')

    private fun StringBuilder.esc(s: String): StringBuilder {
        for (c in s) when (c) {
            '<' -> append("&lt;"); '>' -> append("&gt;"); '&' -> append("&amp;")
            else -> if (c.code >= 0x20 || c == '\n' || c == '\t') append(c)
        }
        return this
    }

    private fun StringBuilder.escAttr(s: String): StringBuilder {
        for (c in s) when (c) {
            '<' -> append("&lt;"); '>' -> append("&gt;"); '&' -> append("&amp;"); '"' -> append("&quot;")
            else -> if (c.code >= 0x20) append(c)
        }
        return this
    }
}
