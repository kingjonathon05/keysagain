package app.keysagain.coach.analysis

import app.keysagain.model.Measure
import app.keysagain.model.Score

/**
 * Where each note of a [Score] sits in its bar: printed bar number and beat. Built once per score and
 * reused for every session of that piece, so the analysis never walks the score per note.
 *
 * Beats follow the time signature: x/4 and x/2 count the denominator, compound meters (6/8, 9/8, 12/8)
 * count dotted quarters.
 */
class NotePositions(score: Score) {
    private val beatById = HashMap<Int, Int>(score.notes.size * 2)
    private val measureIndexById = HashMap<Int, Int>(score.notes.size * 2)
    private val numberByMeasureIndex = HashMap<Int, Int>(score.measures.size * 2)

    init {
        val measures = score.measures.sortedBy { it.startTick }
        for (m in measures) numberByMeasureIndex[m.index] = m.number
        val starts = LongArray(measures.size) { measures[it].startTick }
        for (note in score.notes) {
            val mi = floorIndex(starts, note.startTick)
            if (mi < 0) continue
            val m = measures[mi]
            measureIndexById[note.id] = m.index
            beatById[note.id] = beatOf(m, note.startTick, score.ticksPerQuarter)
        }
    }

    /** 1-based beat of the note within its bar, or null if the note id is unknown. */
    fun beat(noteId: Int): Int? = beatById[noteId]

    fun measureIndex(noteId: Int): Int? = measureIndexById[noteId]

    /** Printed bar number for a measure index (falls back to index + 1). */
    fun barNumber(measureIndex: Int): Int = numberByMeasureIndex[measureIndex] ?: (measureIndex + 1)

    companion object {
        private fun floorIndex(starts: LongArray, tick: Long): Int {
            var lo = 0
            var hi = starts.size - 1
            var ans = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (starts[mid] <= tick) { ans = mid; lo = mid + 1 } else hi = mid - 1
            }
            return ans
        }

        internal fun beatOf(m: Measure, tick: Long, ticksPerQuarter: Int): Int {
            val ts = m.timeSignature
            val compound = ts.denominator == 8 && ts.numerator > 3 && ts.numerator % 3 == 0
            val ticksPerBeat = if (compound) ticksPerQuarter * 3L / 2 else ticksPerQuarter * 4L / ts.denominator.coerceAtLeast(1)
            val beats = if (compound) ts.numerator / 3 else ts.numerator
            val offset = (tick - m.startTick).coerceAtLeast(0)
            return (offset / ticksPerBeat.coerceAtLeast(1)).toInt().coerceIn(0, (beats - 1).coerceAtLeast(0)) + 1
        }
    }
}
