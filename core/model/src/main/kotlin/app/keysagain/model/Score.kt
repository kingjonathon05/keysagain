package app.keysagain.model

import kotlinx.serialization.Serializable

/**
 * FROZEN CONTRACT — the Score model.
 *
 * Everything that has notes (imported MusicXML/MIDI, generated exercises, OMR output, transcribed
 * audio, arrangements) becomes a [Score]. Time is in ticks at [ticksPerQuarter]; use [TempoMap] to
 * convert to milliseconds. Notes are sorted by [ScoreNote.startTick], then pitch.
 */
@Serializable
data class Score(
    val id: String,
    val title: String,
    val composer: String? = null,
    val ticksPerQuarter: Int = 480,
    val notes: List<ScoreNote>,
    val measures: List<Measure>,
    val tempos: List<TempoChange> = listOf(TempoChange(0, 100.0)),
    val keySignatures: List<KeySignature> = listOf(KeySignature(0, 0, Mode.MAJOR)),
    val chordSymbols: List<ChordSymbol> = emptyList(),
    val dynamics: List<DynamicMark> = emptyList(),
    /** Original MusicXML when the score came from one, so the notation renderer can engrave it faithfully. */
    val musicXml: String? = null,
    val source: ScoreSource = ScoreSource.GENERATED,
) {
    val tempoMap: TempoMap get() = TempoMap(ticksPerQuarter, tempos)
    val endTick: Long get() = measures.lastOrNull()?.let { it.startTick + it.lengthTicks } ?: notes.maxOfOrNull { it.endTick } ?: 0L
    fun notesFor(hand: Hand?): List<ScoreNote> = if (hand == null) notes else notes.filter { it.hand == hand }
    fun measureAt(tick: Long): Measure? = measures.lastOrNull { it.startTick <= tick }
}

@Serializable
data class ScoreNote(
    /** Stable within a score; used to link ScoredNote results and fingering back to the note. */
    val id: Int,
    val pitch: Int,
    val startTick: Long,
    val durationTicks: Long,
    val hand: Hand,
    val staff: Int = if (hand == Hand.LEFT) 2 else 1,
    val voice: Int = 1,
    val measureIndex: Int,
    /** 1 = thumb .. 5 = little finger. Null until the fingering generator or the user fills it in. */
    val finger: Int? = null,
    /** Expected loudness 1..127 derived from dynamics, or null when unmarked. */
    val velocity: Int? = null,
    val tiedFromPrevious: Boolean = false,
    /** Spelled name (e.g. "F#4" vs "Gb4") when known from the source. */
    val spelling: String? = null,
) {
    val endTick: Long get() = startTick + durationTicks
}

@Serializable
enum class Hand { LEFT, RIGHT }

@Serializable
data class Measure(val index: Int, val number: Int, val startTick: Long, val lengthTicks: Long, val timeSignature: TimeSignature)

@Serializable
data class TimeSignature(val numerator: Int, val denominator: Int)

@Serializable
data class TempoChange(val tick: Long, val bpm: Double)

@Serializable
enum class Mode { MAJOR, MINOR }

/** [fifths] -7..7 (negative = flats). */
@Serializable
data class KeySignature(val tick: Long, val fifths: Int, val mode: Mode)

/** [symbol] as written, e.g. "Cmaj7", "F#m7b5", "G/B". */
@Serializable
data class ChordSymbol(val tick: Long, val symbol: String)

@Serializable
data class DynamicMark(val tick: Long, val mark: String) // "pp", "mf", "cresc." …

@Serializable
enum class ScoreSource { MUSICXML, MIDI, OMR, AUDIO_TRANSCRIPTION, LEAD_SHEET, GENERATED, BUILT_IN }

/** Converts ticks <-> milliseconds. */
class TempoMap(private val ticksPerQuarter: Int, tempos: List<TempoChange>) {
    private val changes = (if (tempos.isEmpty() || tempos.first().tick != 0L) listOf(TempoChange(0, 100.0)) + tempos else tempos).sortedBy { it.tick }
    private val startMs = DoubleArray(changes.size).also { arr ->
        for (i in 1 until changes.size) {
            val prev = changes[i - 1]
            arr[i] = arr[i - 1] + (changes[i].tick - prev.tick) * msPerTick(prev.bpm)
        }
    }

    private fun msPerTick(bpm: Double) = 60_000.0 / bpm / ticksPerQuarter

    fun tickToMs(tick: Long): Double {
        val i = changes.indexOfLast { it.tick <= tick }.coerceAtLeast(0)
        return startMs[i] + (tick - changes[i].tick) * msPerTick(changes[i].bpm)
    }

    fun msToTick(ms: Double): Long {
        val i = startMs.indexOfLast { it <= ms + 1e-9 }.coerceAtLeast(0)
        return changes[i].tick + Math.round((ms - startMs[i]) / msPerTick(changes[i].bpm))
    }

    fun bpmAt(tick: Long): Double = changes.last { it.tick <= tick || it === changes.first() }.bpm
}
