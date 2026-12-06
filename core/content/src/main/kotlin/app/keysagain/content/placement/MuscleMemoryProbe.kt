package app.keysagain.content.placement

import app.keysagain.content.exercise.Progressions
import app.keysagain.content.library.BuiltInPiece
import app.keysagain.content.library.BuiltInPieces
import app.keysagain.content.theory.Chord
import app.keysagain.content.theory.ChordIdentifier
import app.keysagain.content.theory.KeyFinder
import app.keysagain.content.theory.MusicKey
import app.keysagain.content.theory.RomanNumerals
import app.keysagain.content.theory.ScaleType
import app.keysagain.model.Hand
import app.keysagain.model.Mode
import app.keysagain.model.NoteEvent
import kotlin.math.abs

data class ScaleMatch(
    val key: MusicKey,
    val type: ScaleType,
    val noteCount: Int,
    val octaves: Double,
    val startNanos: Long,
    val endNanos: Long,
    /** True for a chromatic scale; [key] then names its starting note. */
    val chromatic: Boolean = false,
) {
    val name: String get() = if (chromatic) "Chromatic scale from ${key.tonicName}" else "${key.tonicName} ${type.label} scale"
}

data class ArpeggioMatch(val chord: Chord, val noteCount: Int, val octaves: Double, val startNanos: Long, val endNanos: Long) {
    val name: String get() = "${chord.symbol()} arpeggio" + if (chord.inversion > 0) " (inversion ${chord.inversion})" else ""
}

data class ChordMatch(val chord: Chord, val symbol: String, val timeNanos: Long)
data class ProgressionMatch(val name: String, val key: MusicKey, val numerals: List<String>, val startNanos: Long)

data class PieceMatch(
    val pieceId: String,
    val title: String,
    val amebGrade: Double?,
    /** 0..1 */
    val confidence: Double,
    val matchedNotes: Int,
    /** Semitones the player was transposed from the original (0..11). */
    val transposition: Int,
    val startNanos: Long,
    val endNanos: Long,
)

data class ProbeResult(
    val noteCount: Int,
    val estimatedKey: MusicKey?,
    val scales: List<ScaleMatch>,
    val arpeggios: List<ArpeggioMatch>,
    val chords: List<ChordMatch>,
    val progressions: List<ProgressionMatch>,
    val pieces: List<PieceMatch>,
) {
    /** Human-readable findings, most interesting first. */
    val summary: List<String>
        get() = buildList {
            pieces.forEach { add("${it.title}${if (it.transposition != 0) " (transposed)" else ""} — ${(it.confidence * 100).toInt()}% match") }
            scales.distinctBy { it.name }.forEach { add(it.name) }
            arpeggios.distinctBy { it.name }.forEach { add(it.name) }
            progressions.distinctBy { it.name }.forEach { add("${it.name} progression in ${it.key.name}") }
            if (chords.isNotEmpty() && progressions.isEmpty()) add("Chords: ${chords.map { it.symbol }.distinct().take(8).joinToString(", ")}")
        }
}

/**
 * Muscle-memory probe: the player plays anything they remember; this names the scales, arpeggios, chords,
 * progressions and built-in pieces it hears. Piece matching compares interval sequences (so any transposition
 * matches) with local alignment, tolerating a few wrong or missing notes.
 */
class MuscleMemoryProbe(pieces: List<BuiltInPiece> = BuiltInPieces.all) {
    private class Melody(val piece: BuiltInPiece, val pitches: IntArray, val intervals: IntArray)

    private class Moment(val time: Long, val pitches: IntArray)

    private val melodies: List<Melody> by lazy {
        pieces.mapNotNull { p ->
            val rh = p.score.notes.filter { it.hand == Hand.RIGHT && !it.tiedFromPrevious }
            val top = rh.groupBy { it.startTick }.toSortedMap().values.map { group -> group.maxOf { it.pitch } }.toIntArray()
            if (top.size < 8) null else Melody(p, top, IntArray(top.size - 1) { top[it + 1] - top[it] })
        }
    }

    fun analyze(events: List<NoteEvent>, chordWindowMs: Double = 50.0): ProbeResult {
        val ons = events.filterIsInstance<NoteEvent.NoteOn>().sortedBy { it.timeNanos }
        if (ons.isEmpty()) return ProbeResult(0, null, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        val moments = ArrayList<Moment>()
        var group = ArrayList<Int>()
        var start = ons[0].timeNanos
        for (e in ons) {
            if (group.isNotEmpty() && (e.timeNanos - start) / 1e6 > chordWindowMs) { moments += Moment(start, group.sorted().toIntArray()); group = ArrayList() }
            if (group.isEmpty()) start = e.timeNanos
            group += e.note
        }
        moments += Moment(start, group.sorted().toIntArray())

        val key = KeyFinder.estimate(ons.map { it.note })
        val top = moments.map { it.pitches.last() }.toIntArray()
        val topTimes = moments.map { it.time }.toLongArray()
        val low = moments.filter { it.pitches.size >= 2 || it.pitches[0] < 55 }
        val bottom = low.map { it.pitches.first() }.toIntArray()
        val bottomTimes = low.map { it.time }.toLongArray()

        val scales = (findScales(top, topTimes) + findScales(bottom, bottomTimes)).distinctBy { Triple(it.key, it.type, it.startNanos / 500_000_000) }
        val arps = (findArpeggios(top, topTimes) + findArpeggios(bottom, bottomTimes)).distinctBy { Pair(it.chord, it.startNanos / 500_000_000) }
        val chords = findChords(moments)
        val progressions = if (key != null) findProgressions(chords, key) else emptyList()
        val covered = (scales.map { it.startNanos..it.endNanos } + arps.map { it.startNanos..it.endNanos })
        val pieces = findPieces(top, topTimes, covered)
        return ProbeResult(ons.size, key, scales, arps, chords, progressions, pieces)
    }

    // ---------- scales ----------

    private fun findScales(line: IntArray, times: LongArray): List<ScaleMatch> {
        val out = ArrayList<ScaleMatch>()
        for ((s, e) in runs(line) { d -> abs(d) in 1..3 }) {
            if (e - s + 1 < 7) continue
            var mask = 0
            for (i in s..e) mask = mask or (1 shl Math.floorMod(line[i], 12))
            val lowest = (s..e).minOf { line[it] }
            val span = (s..e).maxOf { line[it] } - lowest
            val octaves = span / 12.0
            if (Integer.bitCount(mask) >= 11 && (s until e).all { abs(line[it + 1] - line[it]) == 1 }) {
                out += ScaleMatch(MusicKey.forTonic(Math.floorMod(line[s], 12), Mode.MAJOR), ScaleType.MAJOR, e - s + 1, octaves, times[s], times[e], chromatic = true)
                continue
            }
            if (Integer.bitCount(mask) < 6) continue
            val lowPc = Math.floorMod(lowest, 12)
            val firstPc = Math.floorMod(line[s], 12)
            var best: Pair<MusicKey, ScaleType>? = null
            var bestScore = Int.MIN_VALUE
            for (k in MusicKey.ALL24) for (t in if (k.isMajor) listOf(ScaleType.MAJOR) else listOf(ScaleType.HARMONIC_MINOR, ScaleType.NATURAL_MINOR)) {
                var sMask = 0
                for (pc in k.scalePitchClasses(t)) sMask = sMask or (1 shl pc)
                if (mask and sMask.inv() != 0) continue
                val score = Integer.bitCount(mask) * 4 + (if (k.tonic == lowPc) 6 else 0) + (if (k.tonic == firstPc) 4 else 0) + (if (t == ScaleType.MAJOR) 1 else 0)
                if (score > bestScore) { bestScore = score; best = k to t }
            }
            val (k, t) = best ?: continue
            out += ScaleMatch(k, t, e - s + 1, octaves, times[s], times[e])
        }
        return out
    }

    // ---------- arpeggios ----------

    private fun findArpeggios(line: IntArray, times: LongArray): List<ArpeggioMatch> {
        val out = ArrayList<ArpeggioMatch>()
        for ((s, e) in runs(line) { d -> abs(d) in 3..6 }) {
            if (e - s + 1 < 5) continue
            val span = (s..e).maxOf { line[it] } - (s..e).minOf { line[it] }
            if (span < 12) continue
            val pcs = (s..e).map { line[it] }
            val chord = ChordIdentifier.identify(pcs) ?: continue
            if (chord.pitchClasses.size != pcs.map { Math.floorMod(it, 12) }.toSet().size) continue
            // Report the inversion from the starting note rather than the lowest note.
            val startPc = Math.floorMod(line[s], 12)
            val c = if (startPc in chord.tones) chord.copy(bass = startPc) else chord
            out += ArpeggioMatch(c, e - s + 1, span / 12.0, times[s], times[e])
        }
        return out
    }

    /** Maximal index ranges where every consecutive difference satisfies [ok]. */
    private inline fun runs(line: IntArray, ok: (Int) -> Boolean): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var s = 0
        for (i in 1..line.size) {
            if (i == line.size || !ok(line[i] - line[i - 1])) {
                if (i - 1 > s) out += s to (i - 1)
                s = i
            }
        }
        return out
    }

    // ---------- chords and progressions ----------

    private fun findChords(moments: List<Moment>): List<ChordMatch> {
        val out = ArrayList<ChordMatch>()
        for (m in moments) {
            if (m.pitches.size < 3) continue
            val c = ChordIdentifier.identify(m.pitches.toList()) ?: continue
            if (out.lastOrNull()?.chord == c) continue
            out += ChordMatch(c, c.symbol(), m.time)
        }
        return out
    }

    private fun findProgressions(chords: List<ChordMatch>, key: MusicKey): List<ProgressionMatch> {
        if (chords.size < 3) return emptyList()
        val numerals = chords.map { RomanNumerals.numeral(it.chord.copy(bass = it.chord.root), key)?.let(::normalize) }
        val out = ArrayList<ProgressionMatch>()
        for ((name, pattern) in Progressions.NAMED) {
            val p = pattern.map(::normalize)
            if (p.size < 3) continue
            for (i in 0..numerals.size - p.size) {
                if ((p.indices).all { numerals[i + it] == p[it] }) {
                    out += ProgressionMatch(name, key, pattern, chords[i].timeNanos)
                    break
                }
            }
        }
        // Longer named patterns first; drop patterns contained in a longer match at the same place.
        return out.sortedByDescending { it.numerals.size }
    }

    private fun normalize(numeral: String): String = numeral.replace(Regex("(maj7|7|65|43|42|64|6)$"), "").replace("maj", "")

    // ---------- pieces ----------

    private fun findPieces(line: IntArray, times: LongArray, covered: List<LongRange>): List<PieceMatch> {
        if (line.size < 7) return emptyList()
        val q = IntArray(line.size - 1) { line[it + 1] - line[it] }
        val out = ArrayList<PieceMatch>()
        for (m in melodies) {
            val a = align(q, m.intervals) ?: continue
            val (score, qStart, qEnd, pStart, exact) = a
            val denom = minOf(q.size, m.intervals.size).coerceAtLeast(1)
            val confidence = (score / (2.0 * denom)).coerceIn(0.0, 1.0)
            if (exact < 7 || confidence < 0.6) continue
            val startT = times[qStart]
            val endT = times[(qEnd + 1).coerceAtMost(times.size - 1)]
            val coveredBySkills = covered.sumOf { r -> overlap(r, startT, endT) }.toDouble() / (endT - startT).coerceAtLeast(1)
            if (coveredBySkills > 0.5) continue
            val transposition = Math.floorMod(line[qStart] - m.pitches[pStart], 12)
            out += PieceMatch(m.piece.id, m.piece.piece.title, m.piece.piece.amebGrade, confidence, exact + 1, transposition, startT, endT)
        }
        return out.sortedByDescending { it.confidence }
    }

    private fun overlap(r: LongRange, a: Long, b: Long): Long = (minOf(r.last, b) - maxOf(r.first, a)).coerceAtLeast(0)

    private data class Alignment(val score: Double, val qStart: Int, val qEnd: Int, val pStart: Int, val exact: Int)

    /** Smith–Waterman local alignment of interval sequences (two rolling rows, with start tracking). */
    private fun align(q: IntArray, p: IntArray): Alignment? {
        val m = p.size
        var prevH = DoubleArray(m + 1); var curH = DoubleArray(m + 1)
        var prevQs = IntArray(m + 1); var curQs = IntArray(m + 1)
        var prevPs = IntArray(m + 1); var curPs = IntArray(m + 1)
        var prevEx = IntArray(m + 1); var curEx = IntArray(m + 1)
        var best = 0.0; var bestQs = 0; var bestQe = 0; var bestPs = 0; var bestEx = 0
        for (i in 1..q.size) {
            curH[0] = 0.0
            for (j in 1..m) {
                val d = abs(q[i - 1] - p[j - 1])
                val sub = if (d == 0) 2.0 else if (d == 1 || (d == 12)) 0.0 else -1.5
                var h = 0.0; var qs = i - 1; var ps = j - 1; var ex = 0
                val diag = prevH[j - 1] + sub
                if (diag > h) { h = diag; if (prevH[j - 1] > 0) { qs = prevQs[j - 1]; ps = prevPs[j - 1]; ex = prevEx[j - 1] }; if (d == 0) ex++ }
                val up = prevH[j] - 1.5
                if (up > h) { h = up; qs = prevQs[j]; ps = prevPs[j]; ex = prevEx[j] }
                val left = curH[j - 1] - 1.5
                if (left > h) { h = left; qs = curQs[j - 1]; ps = curPs[j - 1]; ex = curEx[j - 1] }
                curH[j] = h; curQs[j] = qs; curPs[j] = ps; curEx[j] = if (h > 0) ex else 0
                if (h > best) { best = h; bestQs = qs; bestQe = i - 1; bestPs = ps; bestEx = curEx[j] }
            }
            val th = prevH; prevH = curH; curH = th
            val tq = prevQs; prevQs = curQs; curQs = tq
            val tp = prevPs; prevPs = curPs; curPs = tp
            val te = prevEx; prevEx = curEx; curEx = te
        }
        return if (best <= 0) null else Alignment(best, bestQs, bestQe, bestPs, bestEx)
    }
}
