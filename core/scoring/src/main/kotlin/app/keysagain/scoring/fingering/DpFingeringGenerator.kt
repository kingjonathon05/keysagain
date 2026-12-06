package app.keysagain.scoring.fingering

import app.keysagain.model.FingeringGenerator
import app.keysagain.model.Hand
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Piano fingering by dynamic programming (Viterbi) over finger assignments, separately per hand.
 *
 * The music of one hand is cut into slices (notes that start together). Every slice has candidate states:
 * for a single note the five fingers; for a chord every order-preserving assignment of distinct fingers
 * (right hand: higher note, higher finger; left hand: mirrored). Fingers already in the score are fixed:
 * only states that keep them are allowed. The DP minimises
 *   sum(static cost of each state) + sum(transition cost between consecutive states)
 * with the cost model in [FingeringCost] (after Parncutt et al. 1997, "An ergonomic model of keyboard
 * fingering": comfortable/practical spans per finger pair, thumb-under/finger-over crossings, thumb and
 * fifth finger on black keys, the weak fourth finger, and hand-position shifts for chords).
 * Transitions after a rest are cheaper, because the hand has time to move.
 *
 * Cost is O(slices × states²) with at most 10 states per slice, so a long piece takes milliseconds.
 */
@Singleton
class DpFingeringGenerator @Inject constructor() : FingeringGenerator {

    override fun assign(score: Score): Score {
        if (score.notes.isEmpty()) return score
        val fingers = HashMap<Int, Int>()
        for (hand in Hand.entries) {
            val notes = score.notes.filter { it.hand == hand && !it.tiedFromPrevious }
            fingers.putAll(fingerHand(notes, hand, score.ticksPerQuarter))
        }
        // Tied continuations keep the finger of the note they continue.
        val lastByKey = HashMap<Int, Int>()
        val out = score.notes.sortedWith(compareBy({ it.startTick }, { it.pitch })).map { n ->
            val key = n.hand.ordinal * 128 + n.pitch
            val f = when {
                n.finger != null -> n.finger
                n.tiedFromPrevious -> lastByKey[key]
                else -> fingers[n.id]
            }
            if (f != null) lastByKey[key] = f
            if (f == n.finger) n else n.copy(finger = f)
        }
        // Keep the original ordering of the score's note list.
        val byId = out.associateBy { it.id }
        return score.copy(notes = score.notes.map { byId[it.id] ?: it })
    }

    /** Fingers for one hand's notes, by [ScoreNote.id]. Notes that cannot be fingered (chords over 5 notes) are left out. */
    fun fingerHand(notes: List<ScoreNote>, hand: Hand, ticksPerQuarter: Int = 480): Map<Int, Int> {
        if (notes.isEmpty()) return emptyMap()
        val slices = notes.groupBy { it.startTick }.toSortedMap().values.map { group ->
            Slice(fingerable(group.sortedBy { it.pitch }), group.minOf { it.startTick }, group.maxOf { it.startTick + it.durationTicks })
        }
        val states = slices.map { candidateStates(it.notes, hand) }

        val cost = ArrayList<DoubleArray>(slices.size)
        val back = ArrayList<IntArray>(slices.size)
        cost += DoubleArray(states[0].size) { FingeringCost.staticCost(slices[0].pitches, states[0][it], hand) }
        back += IntArray(states[0].size) { -1 }
        for (i in 1 until slices.size) {
            val prev = slices[i - 1]
            val cur = slices[i]
            val gapFactor = gapFactor(prev, cur, ticksPerQuarter)
            val c = DoubleArray(states[i].size)
            val b = IntArray(states[i].size)
            for (s in states[i].indices) {
                val stat = FingeringCost.staticCost(cur.pitches, states[i][s], hand)
                var best = Double.MAX_VALUE
                var arg = 0
                for (p in states[i - 1].indices) {
                    val v = cost[i - 1][p] + gapFactor * FingeringCost.transitionCost(prev.pitches, states[i - 1][p], cur.pitches, states[i][s], hand)
                    if (v < best) { best = v; arg = p }
                }
                c[s] = best + stat
                b[s] = arg
            }
            cost += c
            back += b
        }
        val result = HashMap<Int, Int>()
        var s = cost.last().indices.minBy { cost.last()[it] }
        for (i in slices.indices.reversed()) {
            val st = states[i][s]
            slices[i].notes.forEachIndexed { k, note -> result[note.id] = st[k] }
            if (i > 0) s = back[i][s]
        }
        return result
    }

    private class Slice(val notes: List<ScoreNote>, val start: Long, val end: Long) {
        val pitches = IntArray(notes.size) { notes[it].pitch }
    }

    /** More than five notes in one hand: finger the outer notes and an even spread of the inner ones. */
    private fun fingerable(sorted: List<ScoreNote>): List<ScoreNote> {
        val distinct = sorted.distinctBy { it.pitch }
        if (distinct.size <= 5) return distinct
        val idx = listOf(0, distinct.size / 4, distinct.size / 2, (3 * distinct.size) / 4, distinct.size - 1).distinct()
        return idx.map { distinct[it] }
    }

    private fun candidateStates(notes: List<ScoreNote>, hand: Hand): List<IntArray> {
        val k = notes.size
        val all = ArrayList<IntArray>()
        // Increasing finger combinations of size k; for the left hand reverse (higher pitch = lower finger).
        fun rec(start: Int, acc: IntArray, depth: Int) {
            if (depth == k) {
                all += if (hand == Hand.RIGHT) acc.copyOf() else acc.reversedArray()
                return
            }
            for (f in start..5) { acc[depth] = f; rec(f + 1, acc, depth + 1) }
        }
        rec(1, IntArray(k), 0)
        val fixed = notes.map { it.finger?.takeIf { f -> f in 1..5 } }
        if (fixed.all { it == null }) return all
        val ok = all.filter { st -> fixed.indices.all { fixed[it] == null || fixed[it] == st[it] } }
        if (ok.isNotEmpty()) return ok
        // Inconsistent given fingers (e.g. a crossed chord fingering): honour them and fill the rest.
        val used = fixed.filterNotNull().toMutableSet()
        val free = (1..5).filter { it !in used }.let { if (hand == Hand.RIGHT) it else it.reversed() }.iterator()
        return listOf(IntArray(k) { fixed[it] ?: if (free.hasNext()) free.next() else 1 })
    }

    /** A rest (or a long note) before the next slice gives the hand time to move. */
    private fun gapFactor(prev: Slice, cur: Slice, tpq: Int): Double {
        val rest = cur.start - prev.end
        val ioi = cur.start - prev.start
        return when {
            rest >= tpq / 2 -> 0.4
            ioi >= 2L * tpq -> 0.6
            else -> 1.0
        }
    }
}

/** Ergonomic cost model for fingering. All distances are in semitones. */
internal object FingeringCost {
    /**
     * Parncutt et al. (1997) span table, right hand, for finger pairs (a < b), as the interval from the note
     * under a to the note under b: MinPrac, MinComf, MinRel, MaxRel, MaxComf, MaxPrac.
     */
    private val SPANS: Array<IntArray?> = arrayOfNulls<IntArray>(36).also { t ->
        fun put(a: Int, b: Int, vararg v: Int) { t[a * 6 + b] = v }
        put(1, 2, -5, -3, 1, 5, 8, 10)
        put(1, 3, -4, -2, 3, 7, 10, 12)
        put(1, 4, -3, -1, 5, 9, 12, 14)
        put(1, 5, -1, 1, 7, 10, 13, 15)
        put(2, 3, 1, 1, 1, 2, 3, 5)
        put(2, 4, 1, 1, 3, 4, 5, 7)
        put(2, 5, 2, 2, 5, 6, 8, 10)
        put(3, 4, 1, 1, 1, 2, 2, 4)
        put(3, 5, 1, 1, 3, 4, 5, 7)
        put(4, 5, 1, 1, 1, 2, 3, 5)
    }

    private const val CROSSING_BASE = 2.0

    /** Typical offset of each finger from the thumb in a five-finger position (C D E F G). */
    private val OFFSET = intArrayOf(0, 0, 2, 4, 5, 7)

    private fun black(p: Int) = when (p.mod(12)) { 1, 3, 6, 8, 10 -> true; else -> false }

    /** Mirrors the left hand so the same right-hand tables apply. */
    private fun m(p: Int, hand: Hand) = if (hand == Hand.RIGHT) p else -p

    /** Cost of fingers [f1]/[f2] on pitches [p1]/[p2], together (chord) or one after the other. */
    fun pairCost(f1: Int, p1: Int, f2: Int, p2: Int, hand: Hand, sequential: Boolean): Double {
        if (f1 == f2) return if (p1 == p2) 0.0 else 5.0 + abs(p1 - p2)
        val (a, pa, b, pb) = if (f1 < f2) Quad(f1, p1, f2, p2) else Quad(f2, p2, f1, p1)
        val d = m(pb, hand) - m(pa, hand)
        val s = SPANS[a * 6 + b]!!
        val minPrac = s[0]; val minComf = s[1]; val minRel = s[2]; val maxRel = s[3]; val maxComf = s[4]; val maxPrac = s[5]
        val thumb = a == 1
        var c = 0.0
        // Stretch rule.
        if (d > maxComf) c += 2.0 * (d - maxComf)
        if (d < minComf) c += 2.0 * (minComf - d)
        // Small-span and large-span rules (relaxed range).
        if (d < minRel) c += (minRel - d) * (if (thumb) 1.0 else 2.0)
        if (d > maxRel) c += (d - maxRel) * (if (thumb) 1.0 else 2.0)
        // Beyond what a hand can do at all.
        if (d > maxPrac) c += 10.0 * (d - maxPrac)
        if (d < minPrac) c += 10.0 * (minPrac - d)
        if (sequential) {
            // Thumb passing under / finger crossing over the thumb. Parncutt's thumb-passing rule (1 same level,
            // 3 thumb on black under white) plus a base cost for the crossing itself, so the hand only crosses
            // when it has to rather than to save a weak-finger point.
            if (thumb && d < 0) {
                val tb = black(pa); val ob = black(pb)
                c += CROSSING_BASE + when {
                    tb == ob -> 1.0
                    tb && !ob -> 3.0
                    else -> 0.0
                }
            }
            // Thumb or fifth finger landing on / leaving a black key next to a white one.
            if (f2 == 1 && black(p2) && !black(p1)) c += 2.0
            if (f1 == 1 && black(p1) && !black(p2)) c += 2.0
            if (f2 == 5 && black(p2) && !black(p1)) c += 2.0
            if (f1 == 5 && black(p1) && !black(p2)) c += 2.0
            // Three-four rule.
            if ((f1 == 3 && f2 == 4) || (f1 == 4 && f2 == 3)) c += 1.0
            if (f1 == 3 && f2 == 4 && !black(p1) && black(p2)) c += 1.0
        }
        return c
    }

    /** Cost of a state on its own: weak fourth finger, thumb on black, and the chord shape. */
    fun staticCost(pitches: IntArray, fingers: IntArray, hand: Hand): Double {
        var c = 0.0
        for (i in pitches.indices) {
            if (fingers[i] == 4) c += 1.0
            if (fingers[i] == 1 && black(pitches[i])) c += 1.0
        }
        if (pitches.size > 1) {
            for (i in 0 until pitches.size - 1) c += pairCost(fingers[i], pitches[i], fingers[i + 1], pitches[i + 1], hand, sequential = false)
            // Black-key thumb in a chord is awkward (the hand has to move in).
            for (i in pitches.indices) if (fingers[i] == 1 && black(pitches[i]) && pitches.any { !black(it) }) c += 1.0
        }
        return c
    }

    /** Cost of moving from one slice's state to the next. */
    fun transitionCost(prevPitches: IntArray, prevFingers: IntArray, pitches: IntArray, fingers: IntArray, hand: Hand): Double {
        if (prevPitches.size == 1 && pitches.size == 1) {
            return pairCost(prevFingers[0], prevPitches[0], fingers[0], pitches[0], hand, sequential = true)
        }
        // With a chord on either side, judge the shift of the whole hand position, plus same-finger repositioning.
        val shift = abs(handPosition(pitches, fingers, hand) - handPosition(prevPitches, prevFingers, hand))
        var c = 0.6 * shift + if (shift > 7) (shift - 7) else 0.0
        // A finger that stays down on a held/common note is free; a finger asked to jump while others stay is not.
        for (i in pitches.indices) for (k in prevPitches.indices) {
            if (fingers[i] == prevFingers[k] && pitches[i] != prevPitches[k] && shift < 1.0) c += 2.0
            if (pitches[i] == prevPitches[k] && fingers[i] != prevFingers[k]) c += 1.0
        }
        return c
    }

    private fun handPosition(pitches: IntArray, fingers: IntArray, hand: Hand): Double {
        var sum = 0.0
        for (i in pitches.indices) sum += m(pitches[i], hand) - OFFSET[fingers[i]]
        return sum / pitches.size
    }

    private data class Quad(val a: Int, val pa: Int, val b: Int, val pb: Int)
}
