package app.keysagain.notation.engrave

import app.keysagain.model.Hand
import app.keysagain.notation.notate.BeamKind
import app.keysagain.notation.notate.Clef
import app.keysagain.notation.notate.NotatedEvent
import app.keysagain.notation.notate.NotatedMeasure
import app.keysagain.notation.notate.NotatedNote
import app.keysagain.notation.notate.NotatedScore
import app.keysagain.notation.notate.NoteType
import app.keysagain.notation.notate.beamGroups
import app.keysagain.notation.notate.beamKind
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Static drawing instructions, in staff spaces, relative to the system's top-left corner. */
internal sealed interface DrawOp {
    class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val width: Float) : DrawOp
    /** A music-font glyph with its SMuFL origin at (x, y). */
    class Glyph(val glyph: Char, val x: Float, val y: Float, val scaleY: Float = 1f) : DrawOp
    /** Beam between two stem points; [y1]/[y2] are the outer edge, [thickness] grows towards [down]. */
    class Beam(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val thickness: Float, val down: Boolean) : DrawOp
    class Tie(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val up: Boolean) : DrawOp
    class Text(val text: String, val x: Float, val y: Float, val style: TextStyle, val centered: Boolean = false) : DrawOp
}

internal enum class TextStyle { CHORD, MEASURE_NUMBER, WORDS }

/** One line of music. Arrays hold the per-frame (dynamic) items so drawing allocates nothing. */
internal class EngravedSystem(
    val index: Int,
    val firstMeasure: Int,
    val lastMeasure: Int,
    val startTick: Long,
    val endTick: Long,
    /** Left/right x of each measure in this system (index = measure - firstMeasure). */
    val measureLeft: FloatArray,
    val measureRight: FloatArray,
    val ops: List<DrawOp>,
    val headX: FloatArray,
    val headY: FloatArray,
    val headGlyph: CharArray,
    val headNoteId: IntArray,
    val fingerX: FloatArray,
    val fingerY: FloatArray,
    val fingerGlyph: CharArray,
    val cursorTick: LongArray,
    val cursorX: FloatArray,
    val contentLeft: Float,
    val contentRight: Float,
) {
    /** X (staff spaces) of the playback cursor at [tick], interpolated between note columns. No allocation. */
    fun xForTick(tick: Long): Float {
        val t = cursorTick
        if (t.isEmpty()) return contentLeft
        if (tick <= t[0]) return cursorX[0]
        if (tick >= t[t.size - 1]) return cursorX[t.size - 1]
        var lo = 0
        var hi = t.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (t[mid] <= tick) lo = mid else hi = mid
        }
        val span = (t[hi] - t[lo]).toFloat()
        val f = if (span <= 0f) 0f else (tick - t[lo]) / span
        return cursorX[lo] + (cursorX[hi] - cursorX[lo]) * f
    }

    fun measureAtX(x: Float): Int {
        for (i in measureLeft.indices) if (x >= measureLeft[i] && x < measureRight[i]) return firstMeasure + i
        return if (x < (measureLeft.firstOrNull() ?: 0f)) firstMeasure else lastMeasure
    }
}

internal class EngravedScore(
    val systems: List<EngravedSystem>,
    /** Height of every system in staff spaces. */
    val systemHeight: Float,
    val staffTops: FloatArray,
    val widthSp: Float,
    /** measure index -> system index */
    val systemOfMeasure: IntArray,
) {
    val staffBottom: Float get() = staffTops.last() + 4f

    fun systemForTick(tick: Long): Int {
        var lo = 0
        var hi = systems.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (systems[mid].startTick <= tick) lo = mid else hi = mid - 1
        }
        return lo
    }
}

/**
 * Native engraver: lays a [NotatedScore] out into justified systems of a given width.
 * Implements the essentials of conventional engraving — proportional spacing, stem direction,
 * beams with slope limits, chord seconds, accidental stacking, ledger lines, ties across
 * systems, triplets, dynamics, chord symbols, fingering and measure numbers.
 */
internal object Engraver {

    private const val STAFF_LINE = 0.13f
    private const val STEM_W = 0.12f
    private const val LEDGER_W = 0.16f
    private const val LEDGER_EXT = 0.4f
    private const val BAR_W = 0.16f
    private const val THICK_BAR_W = 0.5f
    private const val BEAM_T = 0.5f
    private const val BEAM_STEP = 0.75f
    private const val STEM_LEN = 3.5f
    private const val ACC_COL_W = 1.1f
    private const val LEFT_MARGIN = 0.5f
    private const val RIGHT_MARGIN = 0.5f
    private const val MEASURE_PAD_L = 1.2f
    private const val MEASURE_PAD_R = 0.8f

    /** Horizontal space (staff spaces) for a note lasting [ticks]. */
    internal fun spacing(ticks: Long, tpq: Int): Float {
        val eighths = ticks.toDouble() / (tpq / 2.0)
        return (2.0 + 1.5 * ln(1.0 + eighths) / ln(2.0)).toFloat()
    }

    // ---------------------------------------------------------------- vertical metrics

    internal class Vertical(val staffTops: FloatArray, val height: Float)

    internal fun vertical(ns: NotatedScore): Vertical {
        val n = ns.staves.size
        val hi = IntArray(n) { Int.MIN_VALUE }
        val lo = IntArray(n) { Int.MAX_VALUE }
        for (m in ns.measures) for ((si, sm) in m.staves.withIndex()) for (v in sm.voices) for (e in v.events) for (note in e.notes) {
            hi[si] = max(hi[si], note.diatonic); lo[si] = min(lo[si], note.diatonic)
        }
        fun above(si: Int) = if (hi[si] == Int.MIN_VALUE) 0f else max(0f, (hi[si] - ns.staves[si].clef.topLineDiatonic) / 2f)
        fun below(si: Int) = if (lo[si] == Int.MAX_VALUE) 0f else max(0f, (ns.staves[si].clef.bottomLineDiatonic - lo[si]) / 2f)
        val chords = if (ns.score.chordSymbols.isNotEmpty()) 2.5f else 0f
        val tops = FloatArray(n)
        tops[0] = (3.5f + above(0) + chords).coerceIn(4.5f, 13f)
        for (si in 1 until n) {
            val gap = (4.5f + below(si - 1) + above(si)).coerceIn(7f, 14f)
            tops[si] = tops[si - 1] + 4f + gap
        }
        val bottom = (3f + below(n - 1)).coerceIn(4f, 11f)
        return Vertical(tops, tops[n - 1] + 4f + bottom)
    }

    // ---------------------------------------------------------------- horizontal analysis

    private class Col(val offset: Long) {
        var accW = 0f
        var minAdv = Glyphs.HEAD_W + 0.4f
        var natAdv = 0f
        var x = 0f // head x relative to measure left
    }

    private class MeasureInfo(val m: NotatedMeasure, val cols: List<Col>) {
        val colByOffset = HashMap<Long, Col>().also { map -> cols.forEach { map[it.offset] = it } }
        var fixed = 0f
        var flex = 0f
    }

    private fun analyse(ns: NotatedScore, m: NotatedMeasure): MeasureInfo {
        val offsets = sortedSetOf<Long>()
        for (sm in m.staves) for (v in sm.voices) for (e in v.events) if (!e.hidden) offsets += e.offset
        if (offsets.isEmpty()) offsets += 0L
        val cols = offsets.map { Col(it) }
        val byOffset = cols.associateBy { it.offset }
        for (sm in m.staves) for (v in sm.voices) for (e in v.events) {
            if (e.hidden) continue
            val c = byOffset.getValue(e.offset)
            if (e.isRest) {
                c.minAdv = max(c.minAdv, Glyphs.restWidth(e.type) + 0.5f + e.dots * 0.5f)
                continue
            }
            val accCols = accidentalColumns(e.notes)
            if (accCols.max > 0) c.accW = max(c.accW, accCols.width + 0.25f)
            var w = Glyphs.headWidth(e.type) * (if (hasSeconds(e.notes)) 2f else 1f)
            if (e.dots > 0) w += 0.35f + e.dots * 0.5f
            if (e.beamGroup < 0 && e.type.beams > 0) w += 0.9f
            c.minAdv = max(c.minAdv, w + 0.4f)
        }
        for ((i, c) in cols.withIndex()) {
            val next = if (i + 1 < cols.size) cols[i + 1].offset else m.length
            c.natAdv = max(c.minAdv, spacing(next - c.offset, ns.tpq))
        }
        val info = MeasureInfo(m, cols)
        info.fixed = MEASURE_PAD_L + MEASURE_PAD_R + cols.sumOf { it.accW.toDouble() }.toFloat()
        info.flex = cols.sumOf { it.natAdv.toDouble() }.toFloat()
        return info
    }

    private class AccCols(val column: IntArray, val max: Int, val width: Float)

    /** Assigns stacked accidental columns (0 = nearest the notes) to a chord's notes. */
    private fun accidentalColumns(notes: List<NotatedNote>): AccCols {
        val col = IntArray(notes.size) { -1 }
        var maxCol = 0
        var width = 0f
        val placed = ArrayList<Pair<Int, Int>>() // diatonic, column
        for (i in notes.indices.reversed()) { // top down
            val n = notes[i]
            if (n.accidental == NotatedNote.NONE) continue
            var c = 0
            while (placed.any { (d, pc) -> pc == c && abs(d - n.diatonic) < 6 }) c++
            col[i] = c
            placed += n.diatonic to c
            maxCol = max(maxCol, c + 1)
            width = max(width, (c + 1) * ACC_COL_W)
        }
        return AccCols(col, maxCol, width)
    }

    private fun hasSeconds(notes: List<NotatedNote>): Boolean {
        for (i in 1 until notes.size) if (notes[i].diatonic - notes[i - 1].diatonic == 1) return true
        return false
    }

    private fun keyWidth(fifths: Int) = if (fifths == 0) 0f else abs(fifths) * 1.05f + 0.8f
    private fun timeWidth(m: NotatedMeasure) = max(Glyphs.timeSigNumberWidth(m.time.numerator), Glyphs.timeSigNumberWidth(m.time.denominator)) + 1.2f

    private fun keyChangeAccidentals(old: Int, new: Int): Int {
        if (new == 0) return abs(old)
        if (old == 0) return abs(new)
        val sameSign = (old > 0) == (new > 0)
        return if (sameSign) max(abs(old), abs(new)) else abs(old) + abs(new)
    }

    private fun inlineExtra(ns: NotatedScore, m: NotatedMeasure): Float {
        var w = 0f
        if (m.keyChange) {
            val prev = ns.measures[m.index - 1].fifths
            w += keyChangeAccidentals(prev, m.fifths) * 1.05f + 1.0f
        }
        if (m.timeChange) w += timeWidth(m)
        return w
    }

    private fun headerWidth(ns: NotatedScore, first: NotatedMeasure, showTime: Boolean): Float {
        var x = LEFT_MARGIN + (if (ns.isGrandStaff) 1.3f else 0.2f)
        x += 0.6f + max(Glyphs.G_CLEF_W, Glyphs.F_CLEF_W) + 0.8f
        x += keyWidth(first.fifths)
        if (showTime) x += timeWidth(first)
        return x
    }

    // ---------------------------------------------------------------- engraving

    fun engrave(ns: NotatedScore, widthSp: Float): EngravedScore {
        val vert = vertical(ns)
        val infos = ns.measures.map { analyse(ns, it) }

        // Line breaking: greedy fill, then justify.
        val lines = ArrayList<IntRange>()
        var start = 0
        while (start < infos.size) {
            val showTime = start == 0 || ns.measures[start].timeChange
            val avail = widthSp - RIGHT_MARGIN - headerWidth(ns, ns.measures[start], showTime)
            var used = 0f
            var end = start
            while (end < infos.size) {
                val extra = if (end == start) 0f else inlineExtra(ns, ns.measures[end])
                val w = infos[end].fixed + infos[end].flex + extra
                if (end > start && used + w > avail) break
                used += w
                end++
            }
            lines += start until end
            start = end
        }

        val systems = ArrayList<EngravedSystem>(lines.size)
        val systemOfMeasure = IntArray(ns.measures.size)
        val anchors = HashMap<NotatedNote, TieAnchor>()
        val builders = ArrayList<SystemBuilder>()
        for ((si, range) in lines.withIndex()) {
            for (mi in range) systemOfMeasure[mi] = si
            val b = SystemBuilder(ns, vert, si, range, widthSp, infos, anchors, isLast = si == lines.lastIndex)
            b.build()
            builders += b
        }
        // Ties need every head position first (they may cross systems).
        for (b in builders) b.addTies()
        for (b in builders) systems += b.finish()
        return EngravedScore(systems, vert.height, vert.staffTops, widthSp, systemOfMeasure)
    }

    private class TieAnchor(val system: Int, val x: Float, val y: Float, val headW: Float, val up: Boolean)

    /** Per-event placement used to draw stems, flags and beams once beam lines are known. */
    private class Placed(val e: NotatedEvent, val staff: Int) {
        var up = true
        var stemX = 0f
        var stemBaseY = 0f // at the head farthest from the stem tip
        var tipY = 0f      // at the head nearest the stem tip
        var stemEndY = 0f
        var headLeft = 0f
        var headRight = 0f
        var hasStem = false
    }

    private class SystemBuilder(
        val ns: NotatedScore,
        val vert: Vertical,
        val index: Int,
        val range: IntRange,
        val widthSp: Float,
        val infos: List<MeasureInfo>,
        val anchors: HashMap<NotatedNote, TieAnchor>,
        val isLast: Boolean,
    ) {
        val ops = ArrayList<DrawOp>()
        val heads = ArrayList<FloatArray>() // x, y
        val headGlyphs = StringBuilder()
        val headIds = ArrayList<Int>()
        val fingers = ArrayList<FloatArray>()
        val fingerGlyphs = StringBuilder()
        val cursorTicks = ArrayList<Long>()
        val cursorXs = ArrayList<Float>()
        val measureLeft = FloatArray(range.count())
        val measureRight = FloatArray(range.count())
        val tops = vert.staffTops
        var contentLeft = 0f
        var contentRight = 0f
        val tieSources = ArrayList<NotatedNote>()
        val systemTopY get() = tops[0]
        val systemBottomY get() = tops.last() + 4f

        fun staffY(staff: Int, diatonic: Int): Float = tops[staff] + (ns.staves[staff].clef.topLineDiatonic - diatonic) * 0.5f

        fun build() {
            val first = ns.measures[range.first]
            val showTime = range.first == 0 || first.timeChange
            val header = headerWidth(ns, first, showTime)
            val avail = widthSp - RIGHT_MARGIN - header
            var fixed = 0f
            var flex = 0f
            for (mi in range) {
                fixed += infos[mi].fixed + if (mi == range.first) 0f else inlineExtra(ns, ns.measures[mi])
                flex += infos[mi].flex
            }
            var factor = if (flex > 0f) (avail - fixed) / flex else 1f
            if (isLast && factor > 1f && (fixed + flex) / avail < 0.7f) factor = 1f
            if (factor <= 0f) factor = 0.3f

            // System frame
            val x0 = LEFT_MARGIN + (if (ns.isGrandStaff) 1.3f else 0.2f)
            var x = x0
            if (ns.isGrandStaff) {
                val h = tops.last() + 4f - tops[0]
                ops += DrawOp.Glyph(Glyphs.BRACE, LEFT_MARGIN, tops.last() + 4f, scaleY = h / 4f)
            }
            x += 0.6f
            for ((s, st) in ns.staves.withIndex()) {
                if (st.clef == Clef.TREBLE) ops += DrawOp.Glyph(Glyphs.G_CLEF, x, tops[s] + 3f)
                else ops += DrawOp.Glyph(Glyphs.F_CLEF, x, tops[s] + 1f)
            }
            x += max(Glyphs.G_CLEF_W, Glyphs.F_CLEF_W) + 0.8f
            x = drawKey(x, first.fifths, 0)
            if (showTime) x = drawTime(x, first)
            contentLeft = x

            for ((k, mi) in range.withIndex()) {
                val info = infos[mi]
                val m = info.m
                measureLeft[k] = x
                if (k > 0 && m.keyChange) x = drawKey(x + 0.6f, m.fifths, ns.measures[mi - 1].fifths) - 0.4f
                if (k > 0 && m.timeChange) x = drawTime(x, m)
                var cx = x + MEASURE_PAD_L
                for (c in info.cols) {
                    cx += c.accW
                    c.x = cx
                    cx += c.natAdv * factor
                }
                x = cx + MEASURE_PAD_R
                measureRight[k] = x
                drawMeasure(m, info, measureLeft[k], measureRight[k])
                val last = mi == ns.measures.lastIndex
                barline(x, last)
                if (k == 0 && m.number > 0 && !(index == 0 && m.number <= 1)) {
                    ops += DrawOp.Text(m.number.toString(), measureLeft[0], tops[0] - 1.6f, TextStyle.MEASURE_NUMBER)
                }
            }
            contentRight = x
            // Staff lines and the system's opening barline
            for (s in tops.indices) for (l in 0..4) {
                ops.add(0, DrawOp.Line(x0, tops[s] + l, contentRight, tops[s] + l, STAFF_LINE))
            }
            ops += DrawOp.Line(x0, tops[0] - STAFF_LINE / 2, x0, tops.last() + 4f + STAFF_LINE / 2, BAR_W)

            val lastM = ns.measures[range.last]
            cursorTicks += lastM.endTick
            cursorXs += contentRight - 0.6f
            drawDirections()
        }

        private fun drawKey(xStart: Float, fifths: Int, previous: Int): Float {
            var x = xStart
            // Cancellation naturals for accidentals the new key drops.
            val cancel = when {
                fifths == 0 -> abs(previous)
                previous == 0 -> 0
                (previous > 0) != (fifths > 0) -> abs(previous)
                abs(fifths) < abs(previous) -> abs(previous) - abs(fifths)
                else -> 0
            }
            if (cancel > 0) {
                val sharps = previous > 0
                val startIdx = if ((previous > 0) == (fifths > 0) && fifths != 0) abs(fifths) else 0
                for (i in startIdx until startIdx + cancel) {
                    for (s in ns.staves.indices) ops += DrawOp.Glyph(Glyphs.NATURAL, x, staffY(s, keyDiatonic(ns.staves[s].clef, sharps, i)))
                    x += 1.05f
                }
                x += 0.5f
            }
            if (fifths != 0) {
                val sharps = fifths > 0
                for (i in 0 until abs(fifths)) {
                    for (s in ns.staves.indices) ops += DrawOp.Glyph(if (sharps) Glyphs.SHARP else Glyphs.FLAT, x, staffY(s, keyDiatonic(ns.staves[s].clef, sharps, i)))
                    x += 1.05f
                }
                x += 0.8f
            }
            return x
        }

        private fun drawTime(xStart: Float, m: NotatedMeasure): Float {
            val w = max(Glyphs.timeSigNumberWidth(m.time.numerator), Glyphs.timeSigNumberWidth(m.time.denominator))
            for (s in tops.indices) {
                digits(m.time.numerator, xStart + (w - Glyphs.timeSigNumberWidth(m.time.numerator)) / 2, tops[s] + 1f)
                digits(m.time.denominator, xStart + (w - Glyphs.timeSigNumberWidth(m.time.denominator)) / 2, tops[s] + 3f)
            }
            return xStart + w + 1.2f
        }

        private fun digits(n: Int, xStart: Float, y: Float) {
            var x = xStart
            for (ch in n.toString()) {
                val d = ch - '0'
                ops += DrawOp.Glyph(Glyphs.timeSigDigit(d), x, y)
                x += Glyphs.timeSigWidth(d)
            }
        }

        private fun barline(x: Float, final: Boolean) {
            val y1 = tops[0]
            val y2 = tops.last() + 4f
            if (final) {
                ops += DrawOp.Line(x - THICK_BAR_W - 0.4f, y1, x - THICK_BAR_W - 0.4f, y2, BAR_W)
                ops += DrawOp.Line(x - THICK_BAR_W / 2, y1, x - THICK_BAR_W / 2, y2, THICK_BAR_W)
            } else {
                ops += DrawOp.Line(x, y1, x, y2, BAR_W)
            }
        }

        // ------------------------------------------------------------ measure contents

        private fun drawMeasure(m: NotatedMeasure, info: MeasureInfo, left: Float, right: Float) {
            for (c in info.cols) {
                cursorTicks += m.startTick + c.offset
                cursorXs += c.x + Glyphs.HEAD_W / 2
            }
            for ((s, sm) in m.staves.withIndex()) {
                val clef = ns.staves[s].clef
                val middleY = tops[s] + 2f
                val visibleVoices = sm.voices.count { v -> v.events.any { !it.isRest && !it.hidden } }
                val multi = visibleVoices > 1
                for (v in sm.voices) {
                    val groups = beamGroups(v)
                    val groupUp = HashMap<NotatedEvent, Boolean>()
                    for (g in groups) {
                        val up = if (multi) v.number == 1 else {
                            var sum = 0
                            for (e in g) for (n in e.notes) sum += n.diatonic - clef.middleLineDiatonic
                            sum < 0
                        }
                        for (e in g) groupUp[e] = up
                    }
                    val placed = ArrayList<Placed>()
                    for (e in v.events) {
                        if (e.hidden) continue
                        if (e.isRest) { drawRest(e, s, v.number, multi, info, left, right); continue }
                        val up = groupUp[e] ?: if (multi) v.number == 1 else {
                            val hi = e.notes.last().diatonic - clef.middleLineDiatonic
                            val lo = e.notes.first().diatonic - clef.middleLineDiatonic
                            hi + lo < 0
                        }
                        placed += drawChord(e, s, up, info.colByOffset.getValue(e.offset).x, middleY)
                    }
                    for (g in groups) drawBeamGroup(g, placed.filter { it.e in g.toSet() }, middleY)
                    for (p in placed) if (p.e.beamGroup < 0) drawStemAndFlag(p, middleY)
                    drawTuplets(v.events, placed)
                }
            }
        }

        private fun drawRest(e: NotatedEvent, s: Int, voice: Int, multi: Boolean, info: MeasureInfo, left: Float, right: Float) {
            val shift = if (!multi) 0f else if (voice == 1) -2f else 2f
            if (e.measureRest) {
                val x = (left + right) / 2 - Glyphs.restWidth(NoteType.WHOLE) / 2
                ops += DrawOp.Glyph(Glyphs.REST_WHOLE, x, tops[s] + 1f + shift)
                return
            }
            val x = info.colByOffset.getValue(e.offset).x
            val y = when (e.type) {
                NoteType.WHOLE -> tops[s] + 1f
                else -> tops[s] + 2f
            } + shift
            ops += DrawOp.Glyph(Glyphs.rest(e.type), x, y)
            var dx = x + Glyphs.restWidth(e.type) + 0.3f
            repeat(e.dots) {
                ops += DrawOp.Glyph(Glyphs.AUG_DOT, dx, tops[s] + 1.5f + shift)
                dx += 0.5f
            }
        }

        private fun drawChord(e: NotatedEvent, s: Int, up: Boolean, colX: Float, middleY: Float): Placed {
            val p = Placed(e, s)
            p.up = up
            val notes = e.notes
            val hw = Glyphs.headWidth(e.type)
            val seconds = hasSeconds(notes)
            val baseX = if (!up && seconds && e.type != NoteType.WHOLE) colX + hw else colX
            // Second displacement
            val displaced = BooleanArray(notes.size)
            if (up || e.type == NoteType.WHOLE) {
                for (i in 1 until notes.size) if (notes[i].diatonic - notes[i - 1].diatonic == 1 && !displaced[i - 1]) displaced[i] = true
            } else {
                for (i in notes.size - 2 downTo 0) if (notes[i + 1].diatonic - notes[i].diatonic == 1 && !displaced[i + 1]) displaced[i] = true
            }
            val clef = ns.staves[s].clef
            var minX = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            val glyph = Glyphs.head(e.type)
            for ((i, n) in notes.withIndex()) {
                val dx = if (!displaced[i]) 0f else if (up || e.type == NoteType.WHOLE) hw - STEM_W else -(hw - STEM_W)
                val hx = baseX + dx
                val hy = staffY(s, n.diatonic)
                minX = min(minX, hx)
                maxX = max(maxX, hx + hw)
                heads += floatArrayOf(hx, hy)
                headGlyphs.append(glyph)
                headIds += n.headId
                ledgers(n.diatonic, clef, s, hx, hw)
                anchors[n] = TieAnchor(index, hx, hy, hw, tieUp(n, notes, up))
                if (n.tieStart && n.tieNext != null) tieSources += n
            }
            p.headLeft = minX
            p.headRight = maxX
            // Accidentals
            val acc = accidentalColumns(notes)
            for ((i, n) in notes.withIndex()) {
                if (acc.column[i] < 0) continue
                val w = Glyphs.accidentalWidth(n.accidental)
                val ax = minX - 0.2f - acc.column[i] * ACC_COL_W - w
                ops += DrawOp.Glyph(Glyphs.accidental(n.accidental), ax, staffY(s, n.diatonic))
            }
            // Dots
            if (e.dots > 0) {
                val dotYs = HashSet<Float>()
                for (n in notes) {
                    val onLine = (clef.topLineDiatonic - n.diatonic) % 2 == 0
                    val y = staffY(s, n.diatonic) - if (onLine) 0.5f else 0f
                    if (!dotYs.add(y)) continue
                    var dx = maxX + 0.35f + if (up && e.beamGroup < 0 && e.type.beams > 0) 0.8f else 0f
                    repeat(e.dots) { ops += DrawOp.Glyph(Glyphs.AUG_DOT, dx, y); dx += 0.5f }
                }
            }
            // Fingering
            val hand = ns.staves[s].hand
            var k = 0
            // Stacked top-to-bottom in pitch order: above the chord for the right hand, below for the left.
            if (hand == Hand.RIGHT) {
                for (i in notes.indices) k = finger(notes[i], baseX + hw / 2, staffY(s, notes.last().diatonic), k, above = true)
            } else {
                for (i in notes.indices.reversed()) k = finger(notes[i], baseX + hw / 2, staffY(s, notes.first().diatonic), k, above = false)
            }
            // Stem geometry
            if (e.type != NoteType.WHOLE) {
                p.hasStem = true
                val topY = staffY(s, notes.last().diatonic)
                val botY = staffY(s, notes.first().diatonic)
                val extra = max(0, e.type.beams - 1) * (if (e.beamGroup >= 0) BEAM_STEP else 0.5f)
                if (up) {
                    p.stemX = baseX + hw - STEM_W / 2
                    p.stemBaseY = botY - 0.168f
                    p.tipY = topY
                    p.stemEndY = min(topY - STEM_LEN - extra, middleY)
                } else {
                    p.stemX = baseX + STEM_W / 2
                    p.stemBaseY = topY + 0.168f
                    p.tipY = botY
                    p.stemEndY = max(botY + STEM_LEN + extra, middleY)
                }
            }
            return p
        }

        private fun finger(n: NotatedNote, cx: Float, edgeY: Float, k: Int, above: Boolean): Int {
            val f = n.finger
            if (!n.showFinger || f == null) return k
            val w = Glyphs.fingeringWidth(f)
            val y = if (above) edgeY - 0.9f - k * 1.15f else edgeY + 1.9f + k * 1.15f
            fingers += floatArrayOf(cx - w / 2, y)
            fingerGlyphs.append(Glyphs.fingering(f))
            return k + 1
        }

        private fun tieUp(n: NotatedNote, notes: List<NotatedNote>, stemUp: Boolean): Boolean {
            if (notes.size > 1) return notes.indexOf(n) * 2 >= notes.size
            return !stemUp
        }

        private fun ledgers(d: Int, clef: Clef, s: Int, hx: Float, hw: Float) {
            var l = clef.topLineDiatonic + 2
            while (l <= d) {
                val y = staffY(s, l)
                ops += DrawOp.Line(hx - LEDGER_EXT, y, hx + hw + LEDGER_EXT, y, LEDGER_W)
                l += 2
            }
            l = clef.bottomLineDiatonic - 2
            while (l >= d) {
                val y = staffY(s, l)
                ops += DrawOp.Line(hx - LEDGER_EXT, y, hx + hw + LEDGER_EXT, y, LEDGER_W)
                l -= 2
            }
        }

        private fun drawStemAndFlag(p: Placed, @Suppress("UNUSED_PARAMETER") middleY: Float) {
            if (!p.hasStem) return
            ops += DrawOp.Line(p.stemX, p.stemBaseY, p.stemX, p.stemEndY, STEM_W)
            val beams = p.e.type.beams
            if (beams > 0) ops += DrawOp.Glyph(Glyphs.flag(beams, p.up), p.stemX - STEM_W / 2, p.stemEndY)
        }

        private fun drawBeamGroup(group: List<NotatedEvent>, placed: List<Placed>, middleY: Float) {
            if (placed.size < 2) { placed.forEach { drawStemAndFlag(it, middleY) }; return }
            val up = placed.first().up
            val first = placed.first()
            val last = placed.last()
            val levelsMax = group.maxOf { it.type.beams }
            val sign = if (up) -1f else 1f
            var y1 = first.tipY + sign * (STEM_LEN + (levelsMax - 1) * BEAM_STEP)
            var y2 = last.tipY + sign * (STEM_LEN + (levelsMax - 1) * BEAM_STEP)
            val dx = (last.stemX - first.stemX).coerceAtLeast(0.01f)
            // Limit slope; flat when the outer notes match or the inner notes are more extreme.
            var dy = (y2 - y1).coerceIn(-1.0f, 1.0f)
            if (first.tipY == last.tipY) dy = 0f
            val inner = placed.subList(1, placed.size - 1)
            if (inner.isNotEmpty()) {
                val innerExtreme = if (up) inner.minOf { it.tipY } else inner.maxOf { it.tipY }
                val outerExtreme = if (up) min(first.tipY, last.tipY) else max(first.tipY, last.tipY)
                if ((up && innerExtreme < outerExtreme) || (!up && innerExtreme > outerExtreme)) dy = 0f
            }
            y2 = y1 + dy
            val slope = dy / dx
            // Shift so every stem has its minimum length.
            var shift = 0f
            for (p in placed) {
                val by = y1 + (p.stemX - first.stemX) * slope
                val minLen = 2.75f + (p.e.type.beams - 1).coerceAtLeast(0) * BEAM_STEP
                val need = if (up) by - (p.tipY - minLen) else (p.tipY + minLen) - by
                if (need > shift) shift = need
            }
            y1 += sign * shift
            y2 += sign * shift
            // Reach at least the middle line.
            if (up && min(y1, y2) > middleY) { val d = min(y1, y2) - middleY; y1 -= d; y2 -= d }
            if (!up && max(y1, y2) < middleY) { val d = middleY - max(y1, y2); y1 += d; y2 += d }
            fun beamY(x: Float) = y1 + (x - first.stemX) * slope

            for (p in placed) {
                p.stemEndY = beamY(p.stemX)
                ops += DrawOp.Line(p.stemX, p.stemBaseY, p.stemX, p.stemEndY, STEM_W)
            }
            val half = STEM_W / 2
            for (level in 1..levelsMax) {
                val off = (level - 1) * BEAM_STEP * -sign
                var i = 0
                while (i < placed.size) {
                    val gi = group.indexOf(placed[i].e)
                    when (beamKind(group, gi, level)) {
                        BeamKind.BEGIN -> {
                            var j = i
                            while (j + 1 < placed.size && beamKind(group, group.indexOf(placed[j + 1].e), level) == BeamKind.CONTINUE) j++
                            if (j + 1 < placed.size) j++
                            val xa = placed[i].stemX - half
                            val xb = placed[j].stemX + half
                            ops += DrawOp.Beam(xa, beamY(xa) + off, xb, beamY(xb) + off, BEAM_T, down = up)
                            i = j + 1
                            continue
                        }
                        BeamKind.FORWARD_HOOK -> {
                            val xa = placed[i].stemX - half
                            val xb = xa + 1.1f
                            ops += DrawOp.Beam(xa, beamY(xa) + off, xb, beamY(xb) + off, BEAM_T, down = up)
                        }
                        BeamKind.BACKWARD_HOOK -> {
                            val xb = placed[i].stemX + half
                            val xa = xb - 1.1f
                            ops += DrawOp.Beam(xa, beamY(xa) + off, xb, beamY(xb) + off, BEAM_T, down = up)
                        }
                        else -> {}
                    }
                    i++
                }
            }
        }

        private fun drawTuplets(events: List<NotatedEvent>, placed: List<Placed>) {
            var i = 0
            while (i < events.size) {
                val e = events[i]
                if (!e.tupletStart) { i++; continue }
                var j = i
                while (j < events.size && !events[j].tupletStop) j++
                if (j >= events.size) j = events.size - 1
                val group = events.subList(i, j + 1)
                val ps = placed.filter { it.e in group }
                if (ps.isNotEmpty()) {
                    val up = ps.first().up
                    val xa = ps.first().headLeft
                    val xb = ps.last().headRight
                    val cx = (xa + xb) / 2
                    val y = if (up) min(ps.minOf { it.stemEndY }, ps.minOf { it.tipY }) - 0.9f else max(ps.maxOf { it.stemEndY }, ps.maxOf { it.tipY }) + 2.1f
                    ops += DrawOp.Glyph(Glyphs.TUPLET_3, cx - Glyphs.TUPLET_3_W / 2, y)
                    val beamed = group.all { it.beamGroup >= 0 && it.beamGroup == group.first().beamGroup }
                    if (!beamed) {
                        val by = if (up) y - 0.75f else y - 0.75f
                        val hook = if (up) 0.6f else -0.6f
                        ops += DrawOp.Line(xa, by, cx - Glyphs.TUPLET_3_W / 2 - 0.3f, by, 0.16f)
                        ops += DrawOp.Line(cx + Glyphs.TUPLET_3_W / 2 + 0.3f, by, xb, by, 0.16f)
                        ops += DrawOp.Line(xa, by, xa, by + hook, 0.16f)
                        ops += DrawOp.Line(xb, by, xb, by + hook, 0.16f)
                    }
                }
                i = j + 1
            }
        }

        // ------------------------------------------------------------ directions

        private fun xForTick(tick: Long): Float {
            val n = cursorTicks.size
            if (n == 0) return contentLeft
            val sortedIdx = cursorTicks.indices.sortedBy { cursorTicks[it] }
            var best = cursorXs[sortedIdx.first()]
            for (k in sortedIdx.indices) {
                val i = sortedIdx[k]
                if (cursorTicks[i] <= tick) {
                    best = cursorXs[i]
                    if (k + 1 < sortedIdx.size) {
                        val j = sortedIdx[k + 1]
                        if (cursorTicks[j] > tick && cursorTicks[j] != cursorTicks[i]) {
                            val f = (tick - cursorTicks[i]).toFloat() / (cursorTicks[j] - cursorTicks[i])
                            best = cursorXs[i] + (cursorXs[j] - cursorXs[i]) * f
                        }
                    }
                }
            }
            return best
        }

        private fun drawDirections() {
            val startTick = ns.measures[range.first].startTick
            val endTick = ns.measures[range.last].endTick
            val score = ns.score
            // Chord symbols above staff 1, clear of the highest notes.
            val chords = score.chordSymbols.filter { it.tick in startTick until endTick }
            if (chords.isNotEmpty()) {
                var minY = tops[0]
                for (h in heads) if (h[1] < tops[0] + 4f) minY = min(minY, h[1] - 0.5f)
                for (f in fingers) if (f[1] < tops[0]) minY = min(minY, f[1] - 1.1f)
                val y = max(1.4f, min(tops[0] - 1.8f, minY - 1.2f))
                for (c in chords) ops += DrawOp.Text(c.symbol, xForTick(c.tick) - 0.4f, y, TextStyle.CHORD)
            }
            val dyn = score.dynamics.filter { it.tick in startTick until endTick }
            if (dyn.isNotEmpty()) {
                val y = if (tops.size > 1) (tops[0] + 4f + tops[1]) / 2 + 0.6f else tops[0] + 4f + 3f
                for (d in dyn) {
                    val x = xForTick(d.tick) - 0.3f
                    if (d.mark.isNotEmpty() && d.mark.all { Glyphs.dynamicLetter(it) != null }) {
                        var gx = x
                        for (ch in d.mark) { ops += DrawOp.Glyph(Glyphs.dynamicLetter(ch)!!, gx, y); gx += Glyphs.dynamicLetterWidth(ch) - 0.1f }
                    } else if (d.mark.isNotEmpty()) {
                        ops += DrawOp.Text(d.mark, x, y, TextStyle.WORDS)
                    }
                }
            }
        }

        // ------------------------------------------------------------ ties

        fun addTies() {
            for (n in tieSources) {
                val a = anchors[n] ?: continue
                val target = n.tieNext ?: continue
                val b = anchors[target] ?: continue
                val dy = if (a.up) -0.55f else 0.55f
                if (b.system == a.system) {
                    ops += DrawOp.Tie(a.x + a.headW + 0.1f, a.y + dy, b.x - 0.1f, b.y + dy, a.up)
                } else {
                    ops += DrawOp.Tie(a.x + a.headW + 0.1f, a.y + dy, contentRight - 0.2f, a.y + dy, a.up)
                }
            }
            // Incoming ties from the previous system start at this system's content edge.
            for ((note, anchor) in anchors) {
                if (anchor.system != index || !note.tieStop) continue
                val dy = if (anchor.up) -0.55f else 0.55f
                val prevAnchorSystem = previousAnchorSystem(note)
                if (prevAnchorSystem != null && prevAnchorSystem < index) {
                    ops += DrawOp.Tie(contentLeft - 1.2f, anchor.y + dy, anchor.x - 0.1f, anchor.y + dy, anchor.up)
                }
            }
        }

        private fun previousAnchorSystem(target: NotatedNote): Int? {
            for ((n, a) in anchors) if (n.tieNext === target) return a.system
            return null
        }

        fun finish(): EngravedSystem {
            val order = cursorTicks.indices.sortedWith(compareBy({ cursorTicks[it] }, { cursorXs[it] }))
            val ct = LongArray(order.size) { cursorTicks[order[it]] }
            val cx = FloatArray(order.size) { cursorXs[order[it]] }
            return EngravedSystem(
                index = index, firstMeasure = range.first, lastMeasure = range.last,
                startTick = ns.measures[range.first].startTick, endTick = ns.measures[range.last].endTick,
                measureLeft = measureLeft, measureRight = measureRight, ops = ops,
                headX = FloatArray(heads.size) { heads[it][0] }, headY = FloatArray(heads.size) { heads[it][1] },
                headGlyph = headGlyphs.toString().toCharArray(), headNoteId = headIds.toIntArray(),
                fingerX = FloatArray(fingers.size) { fingers[it][0] }, fingerY = FloatArray(fingers.size) { fingers[it][1] },
                fingerGlyph = fingerGlyphs.toString().toCharArray(),
                cursorTick = ct, cursorX = cx, contentLeft = contentLeft, contentRight = contentRight,
            )
        }
    }

    /** Diatonic position of the i-th accidental of a key signature on [clef]. */
    internal fun keyDiatonic(clef: Clef, sharps: Boolean, i: Int): Int {
        val treble = if (sharps) SHARP_POS_TREBLE[i] else FLAT_POS_TREBLE[i]
        return if (clef == Clef.TREBLE) treble else treble - 14
    }

    private val SHARP_POS_TREBLE = intArrayOf(38, 35, 39, 36, 33, 37, 34) // F5 C5 G5 D5 A4 E5 B4
    private val FLAT_POS_TREBLE = intArrayOf(34, 37, 33, 36, 32, 35, 31)  // B4 E5 A4 D5 G4 C5 F4
}
