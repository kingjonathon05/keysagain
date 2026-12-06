package app.keysagain.learn.music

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

/** Small helper for building generated [Score]s (exercises, prompts, compositions). */
class ScoreBuilder(
    private val id: String,
    private val title: String,
    val ticksPerQuarter: Int = 480,
    private val timeSignature: TimeSignature = TimeSignature(4, 4),
    private val bpm: Double = 90.0,
    private val key: Key = Key(0, Mode.MAJOR),
) {
    private data class Pending(val pitch: Int, val start: Long, val dur: Long, val hand: Hand, val finger: Int?, val velocity: Int?)
    private val pending = ArrayList<Pending>()
    private val chords = ArrayList<ChordSymbol>()

    val barTicks: Long get() = ticksPerQuarter.toLong() * 4 * timeSignature.numerator / timeSignature.denominator
    val q: Long get() = ticksPerQuarter.toLong()

    fun note(pitch: Int, start: Long, dur: Long, hand: Hand, finger: Int? = null, velocity: Int? = null): ScoreBuilder {
        if (pitch in 0..127 && dur > 0) pending += Pending(pitch, start, dur, hand, finger, velocity)
        return this
    }

    fun chord(pitches: Collection<Int>, start: Long, dur: Long, hand: Hand): ScoreBuilder {
        pitches.forEach { note(it, start, dur, hand) }
        return this
    }

    fun symbol(tick: Long, symbol: String): ScoreBuilder { chords += ChordSymbol(tick, symbol); return this }

    fun build(minBars: Int = 1, source: ScoreSource = ScoreSource.GENERATED): Score {
        val end = pending.maxOfOrNull { it.start + it.dur } ?: 0L
        val bars = maxOf(minBars, ((end + barTicks - 1) / barTicks).toInt(), 1)
        val measures = (0 until bars).map { Measure(it, it + 1, it * barTicks, barTicks, timeSignature) }
        val sorted = pending.sortedWith(compareBy<Pending>({ it.start }, { it.pitch }))
        val notes = sorted.mapIndexed { i, p ->
            ScoreNote(
                id = i, pitch = p.pitch, startTick = p.start, durationTicks = p.dur, hand = p.hand,
                measureIndex = (p.start / barTicks).toInt(), finger = p.finger, velocity = p.velocity,
                spelling = Notes.name(p.pitch, key.preferFlats),
            )
        }
        return Score(
            id = id, title = title, ticksPerQuarter = ticksPerQuarter, notes = notes, measures = measures,
            tempos = listOf(TempoChange(0, bpm)), keySignatures = listOf(KeySignature(0, key.fifths, key.mode)),
            chordSymbols = chords.sortedBy { it.tick }, source = source,
        )
    }
}
