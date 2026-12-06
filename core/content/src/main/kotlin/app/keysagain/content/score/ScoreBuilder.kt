package app.keysagain.content.score

import app.keysagain.content.theory.MusicKey
import app.keysagain.model.ChordSymbol
import app.keysagain.model.DynamicMark
import app.keysagain.model.Hand
import app.keysagain.model.KeySignature
import app.keysagain.model.Measure
import app.keysagain.model.Score
import app.keysagain.model.ScoreNote
import app.keysagain.model.ScoreSource
import app.keysagain.model.TempoChange
import app.keysagain.model.TimeSignature

/**
 * Builds a [Score] from notes placed on independent voices. Used by the built-in library DSL and every
 * exercise generator, so all content shares one measure layout, id scheme and spelling rule.
 *
 * Ticks are at [ticksPerQuarter]. Measures follow [time] with an optional pickup bar. Notes are spelled in
 * [key] unless a spelling is given. [build] sorts notes by start then pitch and numbers them in that order.
 */
class ScoreBuilder(
    val id: String,
    val title: String,
    val key: MusicKey = MusicKey.C_MAJOR,
    val time: TimeSignature = TimeSignature(4, 4),
    val bpm: Double = 100.0,
    val ticksPerQuarter: Int = TPQ,
    val pickupTicks: Long = 0,
    val composer: String? = null,
) {
    private class Pending(
        val hand: Hand, val voice: Int, val pitch: Int, val start: Long, val duration: Long,
        val finger: Int?, val spelling: String?, val tied: Boolean, val velocity: Int?,
    )

    private val pending = ArrayList<Pending>()
    private val chordSymbols = ArrayList<ChordSymbol>()
    private val dynamics = ArrayList<DynamicMark>()
    private var minEnd = 0L

    val measureTicks: Long get() = time.numerator.toLong() * ticksPerQuarter * 4 / time.denominator
    val q: Long get() = ticksPerQuarter.toLong()

    fun voice(hand: Hand, voice: Int = 1, startTick: Long = 0): VoiceCursor = VoiceCursor(this, hand, voice, startTick)

    fun note(
        hand: Hand, pitch: Int, start: Long, duration: Long, finger: Int? = null, voice: Int = 1,
        spelling: String? = null, tiedFromPrevious: Boolean = false, velocity: Int? = null,
    ) {
        require(pitch in 0..127) { "Pitch out of range: $pitch" }
        require(duration > 0) { "Duration must be positive" }
        require(finger == null || finger in 1..5) { "Finger must be 1..5" }
        pending += Pending(hand, voice, pitch, start, duration, finger, spelling, tiedFromPrevious, velocity)
    }

    fun chordSymbol(tick: Long, symbol: String) { chordSymbols += ChordSymbol(tick, symbol) }
    fun dynamic(tick: Long, mark: String) { dynamics += DynamicMark(tick, mark) }

    /** Ensures the score lasts at least until [tick] (trailing rests). */
    fun extendTo(tick: Long) { if (tick > minEnd) minEnd = tick }

    /** Start tick of bar [index] (0-based; bar 0 is the pickup when there is one). */
    fun barStart(index: Int): Long = if (pickupTicks > 0) (if (index == 0) 0 else pickupTicks + (index - 1) * measureTicks) else index * measureTicks

    fun build(source: ScoreSource = ScoreSource.GENERATED, withMusicXml: Boolean = true): Score {
        val end = maxOf(minEnd, pending.maxOfOrNull { it.start + it.duration } ?: 0L)
        val measures = layoutMeasures(end)
        val sorted = pending.sortedWith(compareBy<Pending>({ it.start }, { it.pitch }, { it.hand }))
        val notes = sorted.mapIndexed { i, p ->
            ScoreNote(
                id = i, pitch = p.pitch, startTick = p.start, durationTicks = p.duration, hand = p.hand,
                voice = p.voice, measureIndex = measureIndexAt(measures, p.start), finger = p.finger,
                velocity = p.velocity, tiedFromPrevious = p.tied, spelling = p.spelling ?: key.spell(p.pitch),
            )
        }
        val score = Score(
            id = id, title = title, composer = composer, ticksPerQuarter = ticksPerQuarter, notes = notes,
            measures = measures, tempos = listOf(TempoChange(0, bpm)),
            keySignatures = listOf(KeySignature(0, key.fifths, key.mode)),
            chordSymbols = chordSymbols.sortedBy { it.tick }, dynamics = dynamics.sortedBy { it.tick },
            source = source,
        )
        return if (withMusicXml) score.copy(musicXml = MusicXmlWriter.write(score)) else score
    }

    private fun layoutMeasures(end: Long): List<Measure> {
        val out = ArrayList<Measure>()
        var tick = 0L
        var index = 0
        if (pickupTicks > 0) {
            out += Measure(0, 0, 0, pickupTicks, time)
            tick = pickupTicks; index = 1
        }
        val last = maxOf(end, tick + 1)
        while (tick < last) {
            val len = minOf(measureTicks, last - tick).let { if (pickupTicks == 0L) measureTicks else it }
            out += Measure(index, if (pickupTicks > 0) index else index + 1, tick, len, time)
            tick += len; index++
        }
        return out
    }

    companion object {
        const val TPQ = 480

        internal fun measureIndexAt(measures: List<Measure>, tick: Long): Int {
            var lo = 0
            var hi = measures.size - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (measures[mid].startTick <= tick) lo = mid else hi = mid - 1
            }
            return measures[lo].index
        }
    }
}

/** Sequential writer for one voice of one hand. */
class VoiceCursor internal constructor(private val b: ScoreBuilder, val hand: Hand, val voice: Int, var tick: Long) {
    fun note(pitch: Int, duration: Long, finger: Int? = null, spelling: String? = null, tiedFromPrevious: Boolean = false, velocity: Int? = null): VoiceCursor {
        b.note(hand, pitch, tick, duration, finger, voice, spelling, tiedFromPrevious, velocity)
        tick += duration
        return this
    }

    fun chord(pitches: IntArray, duration: Long, fingers: IntArray? = null, spellings: List<String?>? = null): VoiceCursor {
        for (i in pitches.indices) b.note(hand, pitches[i], tick, duration, fingers?.get(i), voice, spellings?.get(i))
        tick += duration
        return this
    }

    fun rest(duration: Long): VoiceCursor { tick += duration; return this }
}
