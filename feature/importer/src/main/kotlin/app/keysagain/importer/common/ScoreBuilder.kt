package app.keysagain.importer.common

import app.keysagain.model.ChordSymbol
import app.keysagain.model.Hand
import app.keysagain.model.KeySignature
import app.keysagain.model.Measure
import app.keysagain.model.Mode
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.ScoreSource
import app.keysagain.model.TempoChange
import app.keysagain.model.TimeSignature

/** A note before it has an id or measure index. Ticks are at the builder's ticksPerQuarter. */
data class DraftNote(
    val pitch: Int,
    val startTick: Long,
    val durationTicks: Long,
    val hand: Hand,
    val velocity: Int? = null,
    val voice: Int = 1,
    val finger: Int? = null,
    val spelling: String? = null,
)

/**
 * Builds well-formed [Score]s (sorted notes, stable ids, measures covering every note) from loose note lists.
 * Used by every importer path that produces notes itself: MIDI fallback, transcription, lead sheets, simplifier.
 */
object ScoreBuilder {

    fun build(
        id: String,
        title: String,
        notes: List<DraftNote>,
        ticksPerQuarter: Int = 480,
        timeSignatures: List<Pair<Long, TimeSignature>> = listOf(0L to TimeSignature(4, 4)),
        tempos: List<TempoChange> = listOf(TempoChange(0, 100.0)),
        keySignatures: List<KeySignature> = listOf(KeySignature(0, 0, Mode.MAJOR)),
        chordSymbols: List<ChordSymbol> = emptyList(),
        source: ScoreSource,
        composer: String? = null,
        minEndTick: Long = 0,
    ): Score {
        require(ticksPerQuarter > 0) { "ticksPerQuarter must be positive" }
        val clean = notes.asSequence()
            .filter { it.pitch in 0..127 && it.startTick >= 0 }
            .map { if (it.durationTicks < 1) it.copy(durationTicks = 1) else it }
            .sortedWith(compareBy<DraftNote>({ it.startTick }, { it.pitch }, { it.hand }))
            .toList()
        val endTick = maxOf(
            clean.maxOfOrNull { it.startTick + it.durationTicks } ?: 0L,
            (chordSymbols.maxOfOrNull { it.tick } ?: -1L) + 1,
            minEndTick,
            1L,
        )
        val measures = measures(ticksPerQuarter, timeSignatures, endTick)
        val starts = LongArray(measures.size) { measures[it].startTick }
        val scoreNotes = clean.mapIndexed { i, n ->
            ScoreNote(
                id = i,
                pitch = n.pitch,
                startTick = n.startTick,
                durationTicks = n.durationTicks,
                hand = n.hand,
                voice = n.voice,
                measureIndex = measureIndexFor(starts, n.startTick),
                finger = n.finger,
                velocity = n.velocity?.coerceIn(1, 127),
                spelling = n.spelling,
            )
        }
        return Score(
            id = id,
            title = title,
            composer = composer,
            ticksPerQuarter = ticksPerQuarter,
            notes = scoreNotes,
            measures = measures,
            tempos = tempos.ifEmpty { listOf(TempoChange(0, 100.0)) }.sortedBy { it.tick },
            keySignatures = keySignatures.ifEmpty { listOf(KeySignature(0, 0, Mode.MAJOR)) }.sortedBy { it.tick },
            chordSymbols = chordSymbols.sortedBy { it.tick },
            source = source,
        )
    }

    /** Re-ids and re-sorts [notes] inside an existing score's measure grid, keeping everything else. */
    fun replaceNotes(score: Score, notes: List<DraftNote>, id: String = score.id, title: String = score.title): Score {
        val sigs = score.measures.map { it.startTick to it.timeSignature }
            .fold(ArrayList<Pair<Long, TimeSignature>>()) { acc, p -> if (acc.lastOrNull()?.second != p.second) acc += p; acc }
            .ifEmpty { listOf(0L to TimeSignature(4, 4)) }
        return build(
            id = id,
            title = title,
            notes = notes,
            ticksPerQuarter = score.ticksPerQuarter,
            timeSignatures = sigs,
            tempos = score.tempos,
            keySignatures = score.keySignatures,
            chordSymbols = score.chordSymbols,
            source = score.source,
            composer = score.composer,
            minEndTick = score.endTick,
        ).copy(dynamics = score.dynamics)
    }

    fun measureLength(ticksPerQuarter: Int, ts: TimeSignature): Long =
        ticksPerQuarter.toLong() * 4 * ts.numerator / ts.denominator.coerceAtLeast(1)

    /** Measures from tick 0 until [endTick] is covered, honouring time-signature changes (snapped to bar lines). */
    fun measures(ticksPerQuarter: Int, timeSignatures: List<Pair<Long, TimeSignature>>, endTick: Long): List<Measure> {
        val sigs = timeSignatures.sortedBy { it.first }.ifEmpty { listOf(0L to TimeSignature(4, 4)) }
        val out = ArrayList<Measure>()
        var tick = 0L
        var sigIdx = 0
        var ts = sigs.first().second
        while (tick < endTick || out.isEmpty()) {
            while (sigIdx < sigs.size && sigs[sigIdx].first <= tick) { ts = sigs[sigIdx].second; sigIdx++ }
            val len = measureLength(ticksPerQuarter, ts).coerceAtLeast(1)
            out += Measure(out.size, out.size + 1, tick, len, ts)
            tick += len
        }
        return out
    }

    private fun measureIndexFor(starts: LongArray, tick: Long): Int {
        var lo = 0; var hi = starts.size - 1; var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (starts[mid] <= tick) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }
}
