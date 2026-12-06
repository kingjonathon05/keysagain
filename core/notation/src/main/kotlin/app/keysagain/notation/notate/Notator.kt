package app.keysagain.notation.notate

import app.keysagain.model.Hand
import app.keysagain.model.Measure
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.TimeSignature
import kotlin.math.max
import kotlin.math.min

/** Written note values, whole to 64th. */
internal enum class NoteType(val shift: Int, val xmlName: String) {
    WHOLE(0, "whole"), HALF(1, "half"), QUARTER(2, "quarter"), EIGHTH(3, "eighth"),
    N16(4, "16th"), N32(5, "32nd"), N64(6, "64th");

    fun ticks(tpq: Int): Long = (tpq.toLong() * 4) shr shift
    /** Number of flags/beams. */
    val beams: Int get() = max(0, shift - 2)
}

internal enum class Clef(val sign: String, val line: Int, val topLineDiatonic: Int) {
    TREBLE("G", 2, 5 * 7 + 3), // F5 on the top line
    BASS("F", 4, 3 * 7 + 5);   // A3 on the top line

    val middleLineDiatonic get() = topLineDiatonic - 4
    val bottomLineDiatonic get() = topLineDiatonic - 8
}

internal class NotatedNote(
    /** Id of the first ScoreNote of a tie chain: used for verdict colouring and scoring links. */
    val headId: Int,
    val pitch: Int,
    val step: Int,
    val alter: Int,
    val octave: Int,
    val finger: Int?,
) {
    val diatonic: Int get() = octave * 7 + step
    /** Alteration to print (0 = natural sign), or [NONE]. */
    var accidental: Int = NONE
    var tieStart = false
    var tieStop = false
    var tieNext: NotatedNote? = null
    /** Fingering is printed on the first written note of a chain only. */
    var showFinger = false

    companion object { const val NONE = Int.MIN_VALUE }
}

internal class NotatedEvent(
    /** Ticks from the start of the measure. */
    val offset: Long,
    val duration: Long,
    val type: NoteType,
    val dots: Int,
    /** Sorted low to high; empty for rests. */
    val notes: List<NotatedNote>,
    val tuplet: Boolean,
) {
    val isRest get() = notes.isEmpty()
    /** Invisible padding in a secondary voice (exported as <forward>). */
    var hidden = false
    var measureRest = false
    var beamGroup = -1
    var tupletStart = false
    var tupletStop = false
}

internal class NotatedVoice(val number: Int, val events: List<NotatedEvent>)

internal class NotatedStaffMeasure(val voices: List<NotatedVoice>)

internal class NotatedMeasure(
    val index: Int,
    val number: Int,
    val startTick: Long,
    val length: Long,
    val time: TimeSignature,
    val fifths: Int,
    val keyChange: Boolean,
    val timeChange: Boolean,
    /** One entry per staff, same order as [NotatedScore.staves]. */
    val staves: List<NotatedStaffMeasure>,
) {
    val endTick get() = startTick + length
}

internal class StaffInfo(val hand: Hand, val clef: Clef)

internal class NotatedScore(
    val score: Score,
    val tpq: Int,
    val staves: List<StaffInfo>,
    val measures: List<NotatedMeasure>,
) {
    val isGrandStaff get() = staves.size == 2
}

/**
 * Turns a [Score] (performance-like: ticks and durations) into written notation: tie chains merged
 * and re-split at barlines and beats, voices separated, note values and dots chosen, triplets
 * detected, pitches spelled for the key, accidentals and beams assigned.
 */
internal object Notator {

    private class LNote(val headId: Int, val pitch: Int, val start: Long, var end: Long, val hand: Hand, val voice: Int, val finger: Int?, val spelling: String?)
    private class Segment(val note: LNote, val start: Long, val end: Long, val first: Boolean, val last: Boolean)
    private class Chord(val start: Long, val end: Long, val voice: Int, val segs: List<Segment>) {
        val top = segs.maxOf { it.note.pitch }
    }

    fun notate(score: Score): NotatedScore {
        val tpq = score.ticksPerQuarter.coerceAtLeast(1)
        val logical = mergeTies(score.notes)
        val measures = normalizedMeasures(score, logical)
        val hasRight = logical.any { it.hand == Hand.RIGHT }
        val hasLeft = logical.any { it.hand == Hand.LEFT }
        val hands = when {
            hasRight && !hasLeft -> listOf(Hand.RIGHT)
            hasLeft && !hasRight -> listOf(Hand.LEFT)
            else -> listOf(Hand.RIGHT, Hand.LEFT)
        }
        val staves = hands.map { h -> StaffInfo(h, chooseClef(h, logical.filter { it.hand == h }.map { it.pitch })) }

        val starts = LongArray(measures.size) { measures[it].startTick }
        // Segments per (staff, measure)
        val segs = Array(staves.size) { Array(measures.size) { ArrayList<Segment>() } }
        for (n in logical) {
            val staff = hands.indexOf(n.hand).takeIf { it >= 0 } ?: continue
            var s = n.start
            var mi = indexOf(starts, s)
            var first = true
            while (s < n.end && mi < measures.size) {
                if (s < measures[mi].startTick) s = measures[mi].startTick
                val mEnd = measures[mi].startTick + measures[mi].lengthTicks
                val e = min(n.end, mEnd)
                if (e > s) segs[staff][mi] += Segment(n, s, e, first, e >= n.end)
                first = false
                s = e
                mi++
            }
        }

        val keyTicks = score.keySignatures.sortedBy { it.tick }
        fun fifthsAt(tick: Long): Int = keyTicks.lastOrNull { it.tick <= tick }?.fifths ?: 0

        val lastNotated = HashMap<LNote, NotatedNote>()
        val out = ArrayList<NotatedMeasure>(measures.size)
        var prevFifths = Int.MIN_VALUE
        var prevTime: TimeSignature? = null
        for ((mi, m) in measures.withIndex()) {
            val fifths = fifthsAt(m.startTick)
            val meter = Meter(m.timeSignature, m.lengthTicks, tpq)
            val staffMeasures = staves.indices.map { si ->
                buildStaffMeasure(segs[si][mi], m, meter, fifths, tpq, lastNotated)
            }
            out += NotatedMeasure(
                index = mi, number = m.number, startTick = m.startTick, length = m.lengthTicks, time = m.timeSignature,
                fifths = fifths, keyChange = mi > 0 && fifths != prevFifths, timeChange = mi > 0 && m.timeSignature != prevTime,
                staves = staffMeasures,
            )
            prevFifths = fifths
            prevTime = m.timeSignature
        }
        return NotatedScore(score, tpq, staves, out)
    }

    // ---------------------------------------------------------------- preparation

    private fun mergeTies(notes: List<ScoreNote>): List<LNote> {
        val sorted = notes.sortedWith(compareBy<ScoreNote>({ it.startTick }, { it.pitch }))
        val open = HashMap<Int, LNote>()
        val out = ArrayList<LNote>(sorted.size)
        for (n in sorted) {
            if (n.durationTicks <= 0 || n.startTick < 0) continue
            val key = (n.hand.ordinal shl 8) or n.pitch
            val prev = open[key]
            if (n.tiedFromPrevious && prev != null && prev.end == n.startTick) {
                prev.end = n.endTick
                continue
            }
            val l = LNote(n.id, n.pitch, n.startTick, n.endTick, n.hand, n.voice, n.finger, n.spelling)
            open[key] = l
            out += l
        }
        return out
    }

    private fun normalizedMeasures(score: Score, notes: List<LNote>): List<Measure> {
        val tpq = score.ticksPerQuarter.toLong()
        val end = notes.maxOfOrNull { it.end } ?: 0L
        val list = ArrayList<Measure>()
        var tick = 0L
        for (m in score.measures.sortedBy { it.startTick }) {
            if (m.lengthTicks <= 0 || m.startTick < tick) continue
            list += m.copy(index = list.size)
            tick = m.startTick + m.lengthTicks
        }
        val ts = list.lastOrNull()?.timeSignature ?: TimeSignature(4, 4)
        val len = (tpq * 4 * ts.numerator / ts.denominator).coerceAtLeast(1)
        var number = list.lastOrNull()?.number ?: 0
        while (tick < end || list.isEmpty()) {
            list += Measure(list.size, ++number, tick, len, ts)
            tick += len
        }
        return list
    }

    private fun chooseClef(hand: Hand, pitches: List<Int>): Clef {
        if (pitches.isEmpty()) return if (hand == Hand.LEFT) Clef.BASS else Clef.TREBLE
        val median = pitches.sorted()[pitches.size / 2]
        return when (hand) {
            Hand.RIGHT -> if (median < 55) Clef.BASS else Clef.TREBLE
            Hand.LEFT -> if (median >= 65) Clef.TREBLE else Clef.BASS
        }
    }

    internal fun indexOf(starts: LongArray, tick: Long): Int {
        var lo = 0
        var hi = starts.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (starts[mid] <= tick) lo = mid else hi = mid - 1
        }
        return lo
    }

    // ---------------------------------------------------------------- meter and note values

    internal class Meter(val time: TimeSignature, val length: Long, val tpq: Int) {
        private val unit = tpq.toLong() * 4 / time.denominator.coerceAtLeast(1)
        val compound = time.denominator >= 8 && time.numerator % 3 == 0 && time.numerator >= 3
        /** Beat length in ticks (dotted quarter in 6/8, quarter in 4/4, half in 2/2). */
        val beat: Long = (if (compound) unit * 3 else unit).coerceAtLeast(1)
        /** Half-bar line that notes should not cross in 4/4-like meters (0 = none). */
        val middle: Long = if (!compound && time.numerator % 2 == 0 && time.numerator >= 4) length / 2 else 0
        val beamSpan: Long get() = beat
    }

    internal class Piece(val offset: Long, var duration: Long, val type: NoteType, val dots: Int, val tuplet: Boolean)

    private class Cand(val type: NoteType, val dots: Int, val ticks: Long)

    private fun candidates(tpq: Int): List<Cand> {
        val list = ArrayList<Cand>()
        for (t in NoteType.entries) {
            if ((tpq.toLong() * 4) % (1L shl t.shift) != 0L) continue
            val base = t.ticks(tpq)
            if (t != NoteType.N64 && base % 2 == 0L) list += Cand(t, 1, base * 3 / 2)
            list += Cand(t, 0, base)
        }
        return list.sortedByDescending { it.ticks }
    }

    private val candCache = HashMap<Int, List<Cand>>()
    private fun cands(tpq: Int) = synchronized(candCache) { candCache.getOrPut(tpq) { candidates(tpq) } }

    /** Splits [duration] starting at [offset] (measure-relative) into written values. */
    internal fun decompose(offset: Long, duration: Long, meter: Meter): List<Piece> {
        val tpq = meter.tpq
        val cands = cands(tpq)
        val g = max(1L, tpq / 16L)
        val gt = max(1L, tpq / 12L)
        val binary = offset % g == 0L && duration % g == 0L
        val triplet = !binary && (tpq % 12 == 0) && offset % gt == 0L && duration % gt == 0L
        val out = ArrayList<Piece>(2)
        if (triplet) {
            var s = offset
            var r = duration * 3 / 2 // written length
            while (r > 0) {
                val c = cands.firstOrNull { it.ticks <= r && it.dots == 0 } ?: cands.last { it.dots == 0 }
                val actual = min(c.ticks * 2 / 3, duration - (s - offset))
                out += Piece(s, actual, c.type, 0, true)
                s += actual
                r -= c.ticks
                if (s - offset >= duration) break
            }
            if (out.isNotEmpty()) {
                val sum = out.sumOf { it.duration }
                out.last().duration += duration - sum
            }
            return out
        }
        var s = offset
        var r = duration
        while (r > 0) {
            var chosen: Cand? = null
            for (c in cands) {
                if (c.ticks > r) continue
                if (fits(s, c, meter)) { chosen = c; break }
            }
            if (chosen == null) chosen = cands.firstOrNull { it.ticks <= r }
            if (chosen == null) {
                if (out.isNotEmpty()) out.last().duration += r else out += Piece(s, r, cands.last().type, 0, false)
                break
            }
            out += Piece(s, chosen.ticks, chosen.type, chosen.dots, false)
            s += chosen.ticks
            r -= chosen.ticks
        }
        return out
    }

    private fun fits(s: Long, c: Cand, meter: Meter): Boolean {
        val v = c.ticks
        val b = meter.beat
        if (v >= b) {
            if (s % b != 0L) return false
            if (meter.compound && v % b != 0L) return false
            if (meter.middle > 0 && s != 0L && s < meter.middle && s + v > meter.middle) return false
            return true
        }
        return s / b == (s + v - 1) / b
    }

    // ---------------------------------------------------------------- voices and events

    private fun buildStaffMeasure(
        segs: List<Segment>, m: Measure, meter: Meter, fifths: Int, tpq: Int, lastNotated: HashMap<LNote, NotatedNote>,
    ): NotatedStaffMeasure {
        val length = m.lengthTicks
        val rel = { t: Long -> t - m.startTick }

        val chords = segs.groupBy { Triple(it.note.voice, it.start, it.end) }
            .map { (k, list) -> Chord(k.second, k.third, k.first, list.sortedBy { it.note.pitch }) }
            .sortedWith(compareBy<Chord>({ it.start }, { -it.top }))
        // Source voices are honoured only when notes really overlap; otherwise one voice reads best.
        val overlapping = chords.indices.any { i -> (i + 1 until chords.size).any { j -> chords[j].start < chords[i].end && chords[i].start < chords[j].end } }
        val voiceRank = if (!overlapping) chords.associate { it.voice to 0 } else chords.map { it.voice }.distinct().sorted().withIndex().associate { (i, v) -> v to i }
        val lanes = ArrayList<ArrayList<Chord>>()
        val laneEnd = ArrayList<Long>()
        for (c in chords) {
            val pref = voiceRank.getValue(c.voice)
            while (lanes.size <= pref) { lanes += ArrayList<Chord>(); laneEnd += Long.MIN_VALUE }
            var lane = if (laneEnd[pref] <= c.start) pref else -1
            if (lane < 0) lane = laneEnd.indices.firstOrNull { laneEnd[it] <= c.start } ?: -1
            if (lane < 0) { lanes += ArrayList<Chord>(); laneEnd += Long.MIN_VALUE; lane = lanes.size - 1 }
            lanes[lane] += c
            laneEnd[lane] = c.end
        }
        if (lanes.isEmpty()) lanes += ArrayList<Chord>()

        val keyAlter = Spelling.keyAlters(fifths)
        val voices = ArrayList<NotatedVoice>()
        for ((li, lane) in lanes.withIndex()) {
            val events = ArrayList<NotatedEvent>()
            if (lane.isEmpty()) {
                if (li == 0) events += NotatedEvent(0, length, measureRestType(length, tpq), 0, emptyList(), false).also { it.measureRest = true }
                voices += NotatedVoice(li + 1, events)
                continue
            }
            var cursor = 0L
            for (c in lane) {
                val cs = rel(c.start)
                val ce = rel(c.end)
                if (cs > cursor) addRests(events, cursor, cs - cursor, meter, hidden = li > 0 && cursor == 0L)
                val pieces = decompose(cs, ce - cs, meter)
                for ((pi, p) in pieces.withIndex()) {
                    val notes = c.segs.map { seg ->
                        val sp = Spelling.spell(seg.note.pitch, fifths, seg.note.spelling)
                        NotatedNote(seg.note.headId, seg.note.pitch, sp.step, sp.alter, sp.octave, seg.note.finger).also { nn ->
                            nn.tieStop = pi > 0 || !seg.first
                            nn.tieStart = pi < pieces.size - 1 || !seg.last
                            nn.showFinger = pi == 0 && seg.first && seg.note.finger != null
                            if (nn.tieStop) lastNotated[seg.note]?.let { prev -> prev.tieNext = nn }
                            lastNotated[seg.note] = nn
                        }
                    }
                    events += NotatedEvent(p.offset, p.duration, p.type, p.dots, notes, p.tuplet)
                }
                cursor = ce
            }
            if (cursor < length) addRests(events, cursor, length - cursor, meter, hidden = li > 0)
            voices += NotatedVoice(li + 1, events)
        }

        assignAccidentals(voices, keyAlter)
        for (v in voices) { assignBeams(v, meter); assignTuplets(v, meter) }
        return NotatedStaffMeasure(voices)
    }

    private fun measureRestType(length: Long, tpq: Int): NoteType =
        NoteType.entries.firstOrNull { it.ticks(tpq) <= length } ?: NoteType.N64

    private fun addRests(events: MutableList<NotatedEvent>, start: Long, duration: Long, meter: Meter, hidden: Boolean) {
        if (hidden) {
            val type = NoteType.entries.firstOrNull { it.ticks(meter.tpq) <= duration } ?: NoteType.N64
            events += NotatedEvent(start, duration, type, 0, emptyList(), false).also { it.hidden = true }
            return
        }
        for (p in decompose(start, duration, meter)) events += NotatedEvent(p.offset, p.duration, p.type, p.dots, emptyList(), p.tuplet)
    }

    private fun assignAccidentals(voices: List<NotatedVoice>, keyAlter: IntArray) {
        val state = HashMap<Int, Int>()
        val all = voices.flatMap { it.events }.filter { !it.isRest }.sortedBy { it.offset }
        for (e in all) for (n in e.notes) {
            val current = state[n.diatonic] ?: keyAlter[n.step]
            if (n.tieStop) {
                state[n.diatonic] = n.alter
                continue
            }
            if (n.alter != current) n.accidental = n.alter
            state[n.diatonic] = n.alter
        }
    }

    private fun assignBeams(v: NotatedVoice, meter: Meter) {
        var group = 0
        var run = ArrayList<NotatedEvent>()
        var runKey = -1L
        fun flush() {
            if (run.size >= 2) { for (e in run) e.beamGroup = group; group++ }
            run = ArrayList()
            runKey = -1
        }
        val span = meter.beamSpan
        for (e in v.events) {
            val beamable = !e.isRest && !e.hidden && e.type.shift >= NoteType.EIGHTH.shift
            if (!beamable) { flush(); continue }
            val k = e.offset / span
            val kEnd = (e.offset + e.duration - 1) / span
            if (k != kEnd) { flush(); continue }
            if (runKey != k) flush()
            run += e
            runKey = k
        }
        flush()
    }

    private fun assignTuplets(v: NotatedVoice, meter: Meter) {
        var i = 0
        val ev = v.events
        while (i < ev.size) {
            if (!ev[i].tuplet || ev[i].hidden) { i++; continue }
            val span = if (ev[i].duration < meter.beat) meter.beat else meter.beat * 2
            val key = ev[i].offset / span
            var j = i
            while (j + 1 < ev.size && ev[j + 1].tuplet && !ev[j + 1].hidden && ev[j + 1].offset / span == key) j++
            ev[i].tupletStart = true
            ev[j].tupletStop = true
            i = j + 1
        }
    }
}

internal enum class BeamKind { NONE, BEGIN, CONTINUE, END, FORWARD_HOOK, BACKWARD_HOOK }

/** Beam state of [group]`[i]` at beam [level] (1 = eighth beam, 2 = sixteenth …). */
internal fun beamKind(group: List<NotatedEvent>, i: Int, level: Int): BeamKind {
    val e = group[i]
    if (e.type.beams < level) return BeamKind.NONE
    if (level == 1) return when (i) { 0 -> BeamKind.BEGIN; group.lastIndex -> BeamKind.END; else -> BeamKind.CONTINUE }
    val prev = i > 0 && group[i - 1].type.beams >= level
    val next = i < group.lastIndex && group[i + 1].type.beams >= level
    return when {
        prev && next -> BeamKind.CONTINUE
        prev -> BeamKind.END
        next -> BeamKind.BEGIN
        i == group.lastIndex -> BeamKind.BACKWARD_HOOK
        else -> BeamKind.FORWARD_HOOK
    }
}

/** Groups of beamed events in a voice, in order. */
internal fun beamGroups(v: NotatedVoice): List<List<NotatedEvent>> {
    val out = ArrayList<List<NotatedEvent>>()
    var cur = ArrayList<NotatedEvent>()
    var id = -1
    for (e in v.events) {
        if (e.beamGroup < 0) { if (cur.isNotEmpty()) { out += cur; cur = ArrayList() }; id = -1; continue }
        if (e.beamGroup != id && cur.isNotEmpty()) { out += cur; cur = ArrayList() }
        id = e.beamGroup
        cur += e
    }
    if (cur.isNotEmpty()) out += cur
    return out
}
