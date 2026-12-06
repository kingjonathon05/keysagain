package app.keysagain.importer.leadsheet

import app.keysagain.importer.audio.KeyEstimate
import app.keysagain.importer.audio.KeyEstimator
import app.keysagain.importer.common.DraftNote
import app.keysagain.importer.common.ScoreBuilder
import app.keysagain.model.ChordSymbol
import app.keysagain.model.Hand
import app.keysagain.model.KeySignature
import app.keysagain.model.Pitch
import app.keysagain.model.Score
import app.keysagain.model.ScoreSource
import app.keysagain.model.TempoChange
import app.keysagain.model.TimeSignature

enum class LeftHandStyle { ROOT, ROOT_FIFTH }
enum class RightHandStyle { NONE, BLOCK_CHORDS }

data class LeadSheetOptions(
    val leftHand: LeftHandStyle = LeftHandStyle.ROOT_FIFTH,
    val rightHand: RightHandStyle = RightHandStyle.NONE,
    val defaultBpm: Double = 90.0,
)

/** A chord held from [startTick] for [durationTicks]; [chord] null = no chord. */
data class TimedChord(val startTick: Long, val durationTicks: Long, val chord: ParsedChord?)

/** Turns chord progressions (typed charts or chords recognised from audio) into lead-sheet [Score]s. */
object LeadSheetBuilder {
    const val TPQ = 480
    /** Left-hand notes stay in G2..F#3 so they sit comfortably under a right-hand melody. */
    private const val LH_LOW = 43
    private const val RH_LOW = 60

    fun fromChart(chart: ChordChart, id: String, title: String? = null, options: LeadSheetOptions = LeadSheetOptions()): Score {
        val ts = chart.timeSignature
        val beatTicks = TPQ.toLong() * 4 / ts.denominator
        val barTicks = beatTicks * ts.numerator
        val chords = ArrayList<TimedChord>()
        chart.bars.forEachIndexed { barIdx, bar ->
            for (c in bar.chords) chords += TimedChord(barIdx * barTicks + c.beat * beatTicks, c.beats * beatTicks, c.chord)
        }
        val key = chart.key?.let { KeyEstimator.parseKey(it) } ?: estimateKey(chords)
        return build(
            id = id,
            title = title ?: chart.title ?: "Lead sheet",
            timeSignature = ts,
            bpm = chart.bpm ?: options.defaultBpm,
            chords = chords,
            melody = emptyList(),
            key = key,
            source = ScoreSource.LEAD_SHEET,
            options = options,
            endTick = chart.bars.size * barTicks,
        )
    }

    /**
     * Assembles a lead sheet from chords and an optional melody (already in [TPQ] ticks).
     * With a melody, the right hand plays the melody; otherwise [LeadSheetOptions.rightHand] decides.
     */
    fun build(
        id: String,
        title: String,
        timeSignature: TimeSignature,
        bpm: Double,
        chords: List<TimedChord>,
        melody: List<DraftNote>,
        key: KeyEstimate?,
        source: ScoreSource,
        options: LeadSheetOptions = LeadSheetOptions(),
        endTick: Long = 0,
    ): Score {
        val preferFlatsInKey = (key?.fifths ?: 0) < 0
        val notes = ArrayList<DraftNote>(melody.size + chords.size * 4)
        notes += melody.map { it.copy(hand = Hand.RIGHT) }
        val symbols = ArrayList<ChordSymbol>()
        var lastSymbol: String? = null
        for (tc in chords) {
            val chord = tc.chord
            if (chord == null) {
                if (lastSymbol != null && lastSymbol != "N.C.") { symbols += ChordSymbol(tc.startTick, "N.C."); lastSymbol = "N.C." }
                continue
            }
            if (chord.symbol != lastSymbol) { symbols += ChordSymbol(tc.startTick, chord.symbol); lastSymbol = chord.symbol }
            val flats = chord.rootUsesFlat || preferFlatsInKey
            val bassPc = chord.bass ?: chord.root
            val bass = LH_LOW + (bassPc - LH_LOW).mod(12)
            val beat = TPQ.toLong() * 4 / timeSignature.denominator
            val half = tc.durationTicks / 2
            val fifth = chord.fifth
            if (options.leftHand == LeftHandStyle.ROOT_FIFTH && fifth != null && chord.bass == null &&
                tc.durationTicks >= 4 * beat && half % beat == 0L
            ) {
                notes += DraftNote(bass, tc.startTick, half, Hand.LEFT, spelling = Pitch.name(bass, flats))
                val f = bass + fifth
                notes += DraftNote(f, tc.startTick + half, tc.durationTicks - half, Hand.LEFT, spelling = Pitch.name(f, flats))
            } else {
                notes += DraftNote(bass, tc.startTick, tc.durationTicks, Hand.LEFT, spelling = Pitch.name(bass, flats))
            }
            if (melody.isEmpty() && options.rightHand == RightHandStyle.BLOCK_CHORDS) {
                for (p in voicing(chord)) notes += DraftNote(p, tc.startTick, tc.durationTicks, Hand.RIGHT, spelling = Pitch.name(p, flats))
            }
        }
        return ScoreBuilder.build(
            id = id,
            title = title,
            notes = notes,
            ticksPerQuarter = TPQ,
            timeSignatures = listOf(0L to timeSignature),
            tempos = listOf(TempoChange(0, bpm.coerceIn(20.0, 300.0))),
            keySignatures = listOf(KeySignature(0, key?.fifths ?: 0, key?.mode ?: app.keysagain.model.Mode.MAJOR)),
            chordSymbols = symbols,
            source = source,
            minEndTick = endTick,
        )
    }

    /** Close-position right-hand voicing from middle C up: triad plus seventh, no extensions. */
    fun voicing(chord: ParsedChord): List<Int> {
        val tones = chord.intervals.filter { it < 12 }.map { (chord.root + it) % 12 }.distinct()
        val core = if (tones.size > 4) tones.filterIndexed { i, _ -> i < 4 } else tones
        return core.map { pc -> RH_LOW + (pc - RH_LOW).mod(12) }.sorted()
    }

    /** Key from chord tones weighted by duration. */
    fun estimateKey(chords: List<TimedChord>): KeyEstimate? {
        val profile = DoubleArray(12)
        for (tc in chords) {
            val c = tc.chord ?: continue
            val w = tc.durationTicks.toDouble()
            for ((i, iv) in c.intervals.withIndex()) {
                if (iv >= 12) continue
                profile[(c.root + iv) % 12] += if (i == 0) 1.5 * w else w
            }
        }
        return KeyEstimator.estimate(profile)
    }
}
