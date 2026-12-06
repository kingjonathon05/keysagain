package app.keysagain.importer.simplify

import app.keysagain.importer.common.DraftNote
import app.keysagain.importer.common.ScoreBuilder
import app.keysagain.importer.leadsheet.ChordSymbols
import app.keysagain.model.ArrangementLevel
import app.keysagain.model.Hand
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import javax.inject.Inject

/**
 * Arrangement simplifier: makes EASY / MEDIUM versions of a score.
 *
 * :core:content (workstream 4) owns the production simplifier; until its public API lands this interface is the
 * seam the importer uses, with [DefaultSimplifier] bound in [app.keysagain.importer.ImporterModule]. At integration
 * either bind this to an adapter over ws4's implementation or replace the uses.
 */
interface Simplifier {
    /** Returns a new score (same measures, tempo, key and chord symbols) arranged at [level]. FULL returns the notes unchanged. */
    fun simplify(score: Score, level: ArrangementLevel): Score
}

/**
 * Rule-based simplifier.
 * - MEDIUM: right-hand chords thinned to the top note plus one more chord tone within an octave; left hand to the
 *   bass plus one note; octave doublings removed.
 * - EASY: right hand is the melody only (top line); left hand is one bass note per half bar (whole bar in 3/4),
 *   kept between G2 and B3. When the left hand is empty, it is built from the chord symbols.
 */
class DefaultSimplifier @Inject constructor() : Simplifier {

    override fun simplify(score: Score, level: ArrangementLevel): Score {
        if (level == ArrangementLevel.FULL) return score
        val rh = score.notes.filter { it.hand == Hand.RIGHT }
        val lh = score.notes.filter { it.hand == Hand.LEFT }
        val notes = ArrayList<DraftNote>()
        when (level) {
            ArrangementLevel.MEDIUM -> {
                notes += thin(rh, keepTop = true, maxNotes = 2)
                notes += thin(lh, keepTop = false, maxNotes = 2).map { foldUp(it, 36) }
            }
            ArrangementLevel.EASY -> {
                notes += melody(rh)
                notes += if (lh.isNotEmpty()) bassLine(score, lh) else bassFromChords(score)
            }
            ArrangementLevel.FULL -> Unit
        }
        return ScoreBuilder.replaceNotes(score, notes).copy(musicXml = null)
    }

    private fun ScoreNote.draft(pitch: Int = this.pitch, start: Long = startTick, dur: Long = durationTicks) =
        DraftNote(pitch, start, dur, hand, velocity, voice, finger = null, spelling = if (pitch == this.pitch) spelling else null)

    /** Per onset: keep the outer note (top for RH, bottom for LH) plus up to [maxNotes]-1 other pitch classes within an octave. */
    private fun thin(notes: List<ScoreNote>, keepTop: Boolean, maxNotes: Int): List<DraftNote> {
        val out = ArrayList<DraftNote>()
        for ((_, group) in notes.groupBy { it.startTick }) {
            val ordered = if (keepTop) group.sortedByDescending { it.pitch } else group.sortedBy { it.pitch }
            val anchor = ordered.first()
            val kept = arrayListOf(anchor)
            for (n in ordered.drop(1)) {
                if (kept.size >= maxNotes) break
                if (kept.any { it.pitch % 12 == n.pitch % 12 }) continue // octave doubling
                if (kotlin.math.abs(n.pitch - anchor.pitch) > 12) continue
                kept += n
            }
            kept.mapTo(out) { it.draft() }
        }
        return out
    }

    /** Top line: highest note of each onset; a note is cut where the next melody note starts. */
    private fun melody(notes: List<ScoreNote>): List<DraftNote> {
        val tops = notes.groupBy { it.startTick }.toSortedMap().values.map { g -> g.maxBy { it.pitch } }
        val out = ArrayList<DraftNote>(tops.size)
        for ((i, n) in tops.withIndex()) {
            val next = tops.getOrNull(i + 1)
            val dur = if (next != null && n.endTick > next.startTick) next.startTick - n.startTick else n.durationTicks
            out += n.draft(dur = dur.coerceAtLeast(1))
        }
        return out
    }

    /** Lowest note per segment (half bar, or whole bar in triple time), held to the segment end. */
    private fun bassLine(score: Score, lh: List<ScoreNote>): List<DraftNote> {
        val out = ArrayList<DraftNote>()
        val sorted = lh.sortedBy { it.startTick }
        var idx = 0
        for (m in score.measures) {
            val segs = segmentsPerBar(m.timeSignature.numerator)
            val segLen = m.lengthTicks / segs
            for (s in 0 until segs) {
                val a = m.startTick + s * segLen
                val b = if (s == segs - 1) m.startTick + m.lengthTicks else a + segLen
                while (idx < sorted.size && sorted[idx].startTick < a) idx++
                var j = idx
                var bass: ScoreNote? = null
                var firstOnset = Long.MAX_VALUE
                while (j < sorted.size && sorted[j].startTick < b) {
                    val n = sorted[j]
                    if (n.startTick < firstOnset) firstOnset = n.startTick
                    if (bass == null || n.pitch < bass.pitch) bass = n
                    j++
                }
                if (bass != null) {
                    val p = fold(bass.pitch)
                    out += bass.draft(pitch = p, start = firstOnset, dur = b - firstOnset)
                }
            }
        }
        return out
    }

    private fun bassFromChords(score: Score): List<DraftNote> {
        val symbols = score.chordSymbols.sortedBy { it.tick }
        val out = ArrayList<DraftNote>()
        for ((i, cs) in symbols.withIndex()) {
            val chord = ChordSymbols.parseOrNull(cs.symbol) ?: continue
            val end = symbols.getOrNull(i + 1)?.tick ?: score.endTick
            // Split at bar lines.
            var t = cs.tick
            while (t < end) {
                val m = score.measureAt(t) ?: break
                val stop = minOf(end, m.startTick + m.lengthTicks)
                if (stop <= t) break
                out += DraftNote(fold(chord.bass ?: chord.root), t, stop - t, Hand.LEFT)
                t = stop
            }
        }
        return out
    }

    private fun segmentsPerBar(numerator: Int) = when {
        numerator % 3 == 0 && numerator > 3 -> numerator / 3 // 6/8 -> 2, 9/8 -> 3, 12/8 -> 4
        numerator % 2 == 0 -> 2
        else -> 1
    }

    private fun fold(pitch: Int): Int {
        var p = pitch
        while (p < EASY_LH_LOW) p += 12
        while (p > EASY_LH_HIGH) p -= 12
        return p
    }

    private fun foldUp(n: DraftNote, low: Int): DraftNote {
        var p = n.pitch
        while (p < low) p += 12
        return if (p == n.pitch) n else n.copy(pitch = p, spelling = null)
    }

    companion object {
        const val EASY_LH_LOW = 43  // G2
        const val EASY_LH_HIGH = 59 // B3
    }
}
