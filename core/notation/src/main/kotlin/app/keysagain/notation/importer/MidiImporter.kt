package app.keysagain.notation.importer

import app.keysagain.model.Hand
import app.keysagain.model.KeySignature
import app.keysagain.model.Measure
import app.keysagain.model.Mode
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.ScoreSource
import app.keysagain.model.TempoChange
import app.keysagain.model.TimeSignature
import app.keysagain.model.midi.SmfFile
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Standard MIDI File to [Score].
 *
 * Hands come from track/channel names ("left", "LH", "bass" …) or, failing that, from the relative
 * register of two note-bearing tracks. A single piano track is split chord by chord with a
 * pitch-continuity heuristic that starts from a split at middle C. Onsets and durations are
 * quantised (straight or triplet grid) and measures follow the file's time signatures.
 */
internal object MidiImporter {

    const val TPQ = 480
    private const val DRUM_CHANNEL = 9

    internal class RawNote(val group: Int, val pitch: Int, var start: Long, var end: Long, val velocity: Int) {
        var hand: Hand = Hand.RIGHT
    }

    fun parse(smf: SmfFile, id: String, title: String): Score {
        val srcTpq = smf.ticksPerQuarter.coerceAtLeast(1)
        val scale = TPQ.toDouble() / srcTpq
        fun rescale(t: Long): Long = (t * scale).roundToLong()

        // ---- pair note-on/off per (track, channel, pitch), FIFO for overlapping re-strikes
        val groupIds = LinkedHashMap<Int, Int>() // (track shl 4 | channel) -> group index
        val open = HashMap<Int, ArrayDeque<Pair<Long, Int>>>()
        val raw = ArrayList<RawNote>()
        val lastTick = max(smf.events.maxOfOrNull { it.tick } ?: 0L, smf.meta.maxOfOrNull { it.tick } ?: 0L)
        for (e in smf.events) {
            if (e.channel == DRUM_CHANNEL) continue
            if (!e.isNoteOn && !e.isNoteOff) continue
            val gk = (e.track shl 4) or e.channel
            val key = (gk shl 7) or (e.data1 and 0x7F)
            if (e.isNoteOn) {
                open.getOrPut(key) { ArrayDeque() }.addLast(e.tick to e.data2)
            } else {
                val q = open[key] ?: continue
                val (start, vel) = q.removeFirstOrNull() ?: continue
                val g = groupIds.getOrPut(gk) { groupIds.size }
                raw += RawNote(g, e.data1, start, max(e.tick, start + 1), vel)
            }
        }
        for ((key, q) in open) for ((start, vel) in q) {
            val gk = key shr 7
            val g = groupIds.getOrPut(gk) { groupIds.size }
            raw += RawNote(g, key and 0x7F, start, max(lastTick, start + srcTpq), vel)
        }

        // ---- quantisation grid: fine for already-quantised files, coarse for live performances
        val onGrid = if (raw.isEmpty()) 1.0 else raw.count { isOnGrid(it.start, srcTpq) }.toDouble() / raw.size
        val straight = if (onGrid >= 0.9) TPQ / 8L else TPQ / 4L
        val triplet = if (onGrid >= 0.9) TPQ / 6L else TPQ / 3L
        for (n in raw) {
            // Quantise the onset and the length (not the release time): a slightly early onset
            // with a detached release should still read as a full beat.
            val s = quantise(n.start * scale, straight, triplet)
            var d = quantise((n.end - n.start) * scale, straight, triplet)
            if (d <= 0) d = straight
            val e = s + d
            n.start = s
            n.end = e
        }

        // ---- hands
        val keyOfGroup = groupIds.entries.associate { (k, v) -> v to k }
        val groups = raw.groupBy { it.group }
        assignHands(groups, keyOfGroup, smf)

        // ---- clean overlaps per hand/pitch after quantisation
        val notesByKey = raw.groupBy { (it.hand.ordinal shl 7) or it.pitch }
        val kept = ArrayList<RawNote>(raw.size)
        for ((_, list) in notesByKey) {
            val sorted = list.sortedWith(compareBy<RawNote>({ it.start }, { -it.end }))
            var prev: RawNote? = null
            for (n in sorted) {
                if (prev != null && n.start == prev.start) continue // duplicate onset: keep the longer one
                if (prev != null && prev.end > n.start) prev.end = n.start
                kept += n
                prev = n
            }
        }
        // Remove same-pitch duplicates across hands (they cannot be played twice).
        val byOnset = HashMap<Long, RawNote>()
        val unique = ArrayList<RawNote>(kept.size)
        for (n in kept.sortedWith(compareBy({ it.start }, { it.pitch }))) {
            val k = (n.start shl 7) or n.pitch.toLong()
            val other = byOnset[k]
            if (other != null) {
                if (n.end > other.end) other.end = n.end
                continue
            }
            byOnset[k] = n
            unique += n
        }

        // ---- measures from time signatures
        val endTick = unique.maxOfOrNull { it.end } ?: TPQ * 4L
        val timeSigs = smf.timeSignatures.map { (t, ns) -> rescale(t) to TimeSignature(ns.first.coerceAtLeast(1), ns.second.coerceAtLeast(1)) }
        val measures = buildMeasures(timeSigs, endTick)

        val tempos = smf.meta.filter { it.type == 0x51 && it.data.size == 3 }.map {
            val us = ((it.data[0].toInt() and 0xFF) shl 16) or ((it.data[1].toInt() and 0xFF) shl 8) or (it.data[2].toInt() and 0xFF)
            TempoChange(rescale(it.tick), 60_000_000.0 / us.coerceAtLeast(1))
        }.sortedBy { it.tick }.distinctBy { it.tick }.ifEmpty { listOf(TempoChange(0, 120.0)) }
            .let { if (it.first().tick != 0L) listOf(TempoChange(0, it.first().bpm)) + it else it }

        val keys = smf.meta.filter { it.type == 0x59 && it.data.size >= 2 }.map {
            KeySignature(snapToMeasure(measures, rescale(it.tick)), it.data[0].toInt().coerceIn(-7, 7), if (it.data[1].toInt() == 1) Mode.MINOR else Mode.MAJOR)
        }.sortedBy { it.tick }.distinctBy { it.tick }
            .let { if (it.isEmpty()) listOf(KeySignature(0, 0, Mode.MAJOR)) else if (it.first().tick != 0L) listOf(it.first().copy(tick = 0)) + it else it }

        val starts = LongArray(measures.size) { measures[it].startTick }
        val notes = unique.sortedWith(compareBy({ it.start }, { it.pitch })).mapIndexed { i, n ->
            ScoreNote(
                id = i, pitch = n.pitch, startTick = n.start, durationTicks = n.end - n.start, hand = n.hand,
                measureIndex = measureIndexOf(starts, n.start), velocity = n.velocity.coerceIn(1, 127),
            )
        }
        return Score(
            id = id, title = title, ticksPerQuarter = TPQ, notes = notes, measures = measures,
            tempos = tempos, keySignatures = keys, source = ScoreSource.MIDI,
        )
    }

    private fun isOnGrid(tick: Long, tpq: Int): Boolean {
        val pos = tick * 8.0 / tpq
        val posT = tick * 6.0 / tpq
        return abs(pos - Math.round(pos)) < 0.02 || abs(posT - Math.round(posT)) < 0.02
    }

    internal fun quantise(t: Double, straight: Long, triplet: Long): Long {
        val s = Math.round(t / straight) * straight
        val tr = Math.round(t / triplet) * triplet
        return if (abs(t - tr) < abs(t - s) * 0.5) tr else s
    }

    // ---------------------------------------------------------------- hands

    private val LEFT_HINT = Regex("(?<![a-z])(left|links|linke|l\\.?\\s?h|bass|lower|basso)(?![a-z])", RegexOption.IGNORE_CASE)
    private val RIGHT_HINT = Regex("(?<![a-z])(right|rechts|rechte|r\\.?\\s?h|treble|upper|melody|soprano)(?![a-z])", RegexOption.IGNORE_CASE)

    internal fun hint(name: String?): Hand? {
        if (name.isNullOrBlank()) return null
        val l = LEFT_HINT.containsMatchIn(name)
        val r = RIGHT_HINT.containsMatchIn(name)
        return when {
            l && !r -> Hand.LEFT
            r && !l -> Hand.RIGHT
            else -> null
        }
    }

    private fun assignHands(groups: Map<Int, List<RawNote>>, keyOfGroup: Map<Int, Int>, smf: SmfFile) {
        if (groups.isEmpty()) return
        val instrumentNames = smf.meta.filter { it.type == 0x04 }.associate { it.track to String(it.data, Charsets.ISO_8859_1) }
        fun nameOf(g: Int): String? {
            val track = keyOfGroup[g]?.shr(4) ?: return null
            return listOfNotNull(smf.trackNames[track], instrumentNames[track]).joinToString(" ").ifBlank { null }
        }
        val hints = groups.keys.associateWith { hint(nameOf(it)) }
        val avg = groups.mapValues { (_, l) -> l.sumOf { it.pitch }.toDouble() / l.size }

        if (groups.size == 1) {
            splitByContinuity(groups.values.first())
            return
        }
        if (groups.size == 2) {
            val (a, b) = groups.keys.toList()
            val ha = hints[a]
            val hb = hints[b]
            val handA = when {
                ha != null && hb != null && ha != hb -> ha
                ha != null -> ha
                hb != null -> if (hb == Hand.LEFT) Hand.RIGHT else Hand.LEFT
                else -> if (avg.getValue(a) >= avg.getValue(b)) Hand.RIGHT else Hand.LEFT
            }
            val handB = if (ha != null && hb != null && ha == hb) hb else if (handA == Hand.RIGHT) Hand.LEFT else Hand.RIGHT
            groups.getValue(a).forEach { it.hand = handA }
            groups.getValue(b).forEach { it.hand = handB }
            return
        }
        for ((g, list) in groups) {
            val h = hints[g]
            if (h != null) { list.forEach { it.hand = h }; continue }
            val lo = list.minOf { it.pitch }
            val hi = list.maxOf { it.pitch }
            if (hi - lo > 24) splitByContinuity(list)
            else { val hand = if (avg.getValue(g) < Pitch60) Hand.LEFT else Hand.RIGHT; list.forEach { it.hand = hand } }
        }
    }

    private const val Pitch60 = 60.0

    /**
     * Splits one stream of notes into hands. Each onset cluster is divided at the split point that
     * keeps each hand closest to where it was playing, within a reachable span, with a mild pull
     * towards the conventional split at middle C.
     */
    internal fun splitByContinuity(notes: List<RawNote>) {
        if (notes.isEmpty()) return
        val sorted = notes.sortedWith(compareBy({ it.start }, { it.pitch }))
        var rhCenter = 67.0
        var lhCenter = 48.0
        val soundingRh = ArrayList<RawNote>()
        val soundingLh = ArrayList<RawNote>()
        var i = 0
        while (i < sorted.size) {
            var j = i
            while (j < sorted.size && sorted[j].start == sorted[i].start) j++
            val chord = sorted.subList(i, j)
            val now = chord[0].start
            soundingRh.removeAll { it.end <= now }
            soundingLh.removeAll { it.end <= now }

            var bestK = 0
            var bestCost = Double.MAX_VALUE
            for (k in 0..chord.size) {
                val cost = handCost(chord, 0, k, lhCenter, soundingLh, left = true) + handCost(chord, k, chord.size, rhCenter, soundingRh, left = false)
                if (cost < bestCost) { bestCost = cost; bestK = k }
            }
            var lhSum = 0.0
            var rhSum = 0.0
            for ((idx, n) in chord.withIndex()) {
                if (idx < bestK) { n.hand = Hand.LEFT; lhSum += n.pitch; soundingLh += n } else { n.hand = Hand.RIGHT; rhSum += n.pitch; soundingRh += n }
            }
            if (bestK > 0) lhCenter = 0.6 * lhCenter + 0.4 * (lhSum / bestK)
            if (bestK < chord.size) rhCenter = 0.6 * rhCenter + 0.4 * (rhSum / (chord.size - bestK))
            if (rhCenter - lhCenter < 7) {
                val mid = (rhCenter + lhCenter) / 2
                rhCenter = mid + 3.5
                lhCenter = mid - 3.5
            }
            i = j
        }
    }

    private fun handCost(chord: List<RawNote>, from: Int, to: Int, center: Double, sounding: List<RawNote>, left: Boolean): Double {
        if (from >= to) return 0.0
        var cost = 0.0
        var lo = chord[from].pitch
        var hi = chord[to - 1].pitch
        for (idx in from until to) {
            val p = chord[idx].pitch
            cost += abs(p - center) * 0.5
            if (left && p > 64) cost += (p - 64) * 0.6
            if (!left && p < 55) cost += (55 - p) * 0.6
        }
        for (s in sounding) { lo = min(lo, s.pitch); hi = max(hi, s.pitch) }
        val span = hi - lo
        if (span > 14) cost += (span - 14) * 12.0
        val count = to - from + sounding.size
        if (count > 5) cost += (count - 5) * 40.0
        return cost
    }

    // ---------------------------------------------------------------- measures

    internal fun buildMeasures(timeSigs: List<Pair<Long, TimeSignature>>, endTick: Long, tpq: Int = TPQ): List<Measure> {
        val changes = timeSigs.sortedBy { it.first }
        val out = ArrayList<Measure>()
        var tick = 0L
        var ts = changes.firstOrNull { it.first <= 0 }?.second ?: TimeSignature(4, 4)
        var next = changes.indexOfFirst { it.first > 0 }.let { if (it < 0) changes.size else it }
        var index = 0
        do {
            // A change takes effect at the first barline at or after its tick.
            while (next < changes.size && changes[next].first <= tick) { ts = changes[next].second; next++ }
            val len = tpq.toLong() * 4 * ts.numerator / ts.denominator
            out += Measure(index, index + 1, tick, len, ts)
            index++
            tick += len
        } while (tick < endTick)
        return out
    }

    private fun snapToMeasure(measures: List<Measure>, tick: Long): Long =
        measures.firstOrNull { it.startTick >= tick }?.startTick ?: measures.last().startTick

    internal fun measureIndexOf(starts: LongArray, tick: Long): Int {
        var lo = 0
        var hi = starts.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (starts[mid] <= tick) lo = mid else hi = mid - 1
        }
        return lo
    }
}
