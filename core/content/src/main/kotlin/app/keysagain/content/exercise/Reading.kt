package app.keysagain.content.exercise

import app.keysagain.content.score.ScoreBuilder
import app.keysagain.content.score.VoiceCursor
import app.keysagain.content.theory.Chord
import app.keysagain.content.theory.MusicKey
import app.keysagain.content.theory.RomanNumerals
import app.keysagain.content.theory.spellWithLetter
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Hand
import app.keysagain.model.Mode
import app.keysagain.model.Score
import app.keysagain.model.TimeSignature
import kotlin.math.abs
import kotlin.random.Random

/**
 * Rhythm cells in quarter-note units (negative = rest). Graded so each level adds new figures.
 * Cells are placed so they never straddle the middle of a 4/4 bar.
 */
internal object RhythmVocabulary {
    class Cell(val values: DoubleArray, val minLevel: Int) {
        val length = values.sumOf { abs(it) }
    }

    private fun c(level: Int, vararg v: Double) = Cell(v, level)

    val SIMPLE: List<Cell> = listOf(
        c(1, 1.0), c(1, 2.0), c(1, 4.0),
        c(2, 3.0), c(2, -1.0), c(2, 1.0, 1.0),
        c(3, 0.5, 0.5), c(3, 0.5, 0.5, 1.0), c(3, -2.0),
        c(4, 1.5, 0.5), c(4, -0.5, 0.5), c(4, 0.5, 0.5, 0.5, 0.5),
        c(5, 0.5, 1.0, 0.5), c(5, -1.0, 0.5, 0.5), c(5, 1.0, 0.5, 0.5),
        c(6, 0.75, 0.25), c(6, 2.5, 0.5),
        c(7, 0.25, 0.25, 0.25, 0.25), c(7, 0.5, 0.25, 0.25), c(7, 0.25, 0.25, 0.5), c(7, 0.25, 0.5, 0.25),
        c(8, 1.0 / 3, 1.0 / 3, 1.0 / 3), c(8, -0.25, 0.25, 0.5),
    )

    /** Compound time (6/8): units are still quarters, so an eighth is 0.5 and a dotted quarter 1.5. */
    val COMPOUND: List<Cell> = listOf(
        c(5, 1.5), c(5, 1.0, 0.5), c(5, 0.5, 0.5, 0.5), c(6, 3.0), c(6, 0.5, 1.0), c(6, -0.5, 0.5, 0.5),
        c(7, 0.75, 0.25, 0.5), c(7, 0.25, 0.25, 0.25, 0.25, 0.5),
    )

    /**
     * Fills a bar of [barQuarters] with cells up to [level]. [beatGroup] is the beat length that cells
     * may not straddle unless they start on it (1.0 simple time, 1.5 compound).
     */
    fun fillBar(rnd: Random, level: Int, barQuarters: Double, compound: Boolean, allowRests: Boolean, lastBar: Boolean): List<Double> {
        if (lastBar) {
            // A cadence bar: an approach note then a long final note.
            val final = when {
                compound -> barQuarters / 2
                barQuarters >= 4.0 -> 2.0
                barQuarters >= 3.0 -> 2.0
                else -> 1.0
            }
            return listOf(barQuarters - final, final)
        }
        val pool = (if (compound) COMPOUND else SIMPLE).filter { it.minLevel <= level && (allowRests || it.values.all { v -> v > 0 }) }
        val group = if (compound) 1.5 else 1.0
        val out = ArrayList<Double>()
        var pos = 0.0
        var guard = 0
        while (pos < barQuarters - 1e-9 && guard++ < 64) {
            val remaining = barQuarters - pos
            val fits = pool.filter { cell -> cell.length <= remaining + 1e-9 && placeable(cell.length, pos, group, barQuarters) }
            // Prefer newer figures at higher levels so each level actually practises its rhythms.
            val cell = fits.maxByOrNull { it.minLevel * 0.6 + rnd.nextDouble() * level }
            if (cell == null) { out += remaining; break }
            out.addAll(cell.values.toList())
            pos += cell.length
        }
        return out
    }

    /** Cells longer than a beat start on a beat; shorter ones stay inside one beat; in 4/4 only whole/dotted-half bars cross the middle. */
    private fun placeable(len: Double, pos: Double, group: Double, barQuarters: Double): Boolean {
        val eps = 1e-6
        if (len > group + eps) {
            if (!isMultiple(pos, group)) return false
            if (barQuarters == 4.0 && pos < 2.0 - eps && pos + len > 2.0 + eps) return pos < eps && (len == 4.0 || len == 3.0)
            return true
        }
        return Math.floor((pos + eps) / group) == Math.floor((pos + len - eps) / group)
    }

    private fun isMultiple(pos: Double, unit: Double): Boolean = abs(pos / unit - Math.round(pos / unit)) < 1e-6
}

/** Level settings for generated sight-reading (levels map loosely to AMEB: 1–2 ≈ Preliminary, 8 ≈ Grade 4). */
internal data class ReadingLevel(
    val level: Int,
    val bars: Int,
    val maxAccidentals: Int,
    val minorKeys: Boolean,
    val times: List<TimeSignature>,
    /** RH melody range in scale degrees relative to the tonic at middle C's octave. */
    val rangeLow: Int,
    val rangeHigh: Int,
    val maxLeap: Int,
    val stepChance: Double,
    val lh: LhStyle,
    val chromaticChance: Double,
    val bpm: Double,
) {
    enum class LhStyle { NONE, ALTERNATE, HOLD, BLOCK, WALK, ALBERTI }

    companion object {
        private val T44 = TimeSignature(4, 4)
        private val T34 = TimeSignature(3, 4)
        private val T24 = TimeSignature(2, 4)
        private val T68 = TimeSignature(6, 8)

        fun of(level: Int): ReadingLevel = when (level.coerceIn(1, 8)) {
            1 -> ReadingLevel(1, 4, 0, false, listOf(T44), 0, 4, 1, 0.9, LhStyle.NONE, 0.0, 72.0)
            2 -> ReadingLevel(2, 4, 1, false, listOf(T44, T34), 0, 4, 2, 0.75, LhStyle.NONE, 0.0, 76.0)
            3 -> ReadingLevel(3, 8, 1, false, listOf(T44, T34), -1, 7, 2, 0.7, LhStyle.ALTERNATE, 0.0, 80.0)
            4 -> ReadingLevel(4, 8, 1, true, listOf(T44, T34, T24), -2, 7, 3, 0.65, LhStyle.HOLD, 0.0, 84.0)
            5 -> ReadingLevel(5, 8, 2, true, listOf(T44, T34, T24), -2, 8, 4, 0.6, LhStyle.BLOCK, 0.08, 88.0)
            6 -> ReadingLevel(6, 8, 3, true, listOf(T44, T34, T68), -3, 9, 5, 0.55, LhStyle.WALK, 0.12, 92.0)
            7 -> ReadingLevel(7, 12, 4, true, listOf(T44, T34, T68, T24), -3, 10, 5, 0.5, LhStyle.ALBERTI, 0.15, 96.0)
            else -> ReadingLevel(8, 16, 5, true, listOf(T44, T34, T68), -4, 11, 7, 0.45, LhStyle.ALBERTI, 0.2, 100.0)
        }
    }
}

/**
 * Endless graded sight-reading: deterministic per (level, seed), so a seed replays the same exercise and
 * a new seed gives a new one. Melodies follow a phrase harmony (half cadence midway, perfect cadence at the
 * end), favour steps and chord tones on strong beats, and add chromatic neighbours at higher levels.
 */
object SightReading {
    fun generate(spec: ExerciseSpec): Score {
        val p = Params(spec)
        val level = p.int("level", 1, 1..8)
        val lv = ReadingLevel.of(level)
        val rnd = Random(spec.seed * 1_000_003 + level * 7919)
        val key = spec.params["key"]?.let { p.key() } ?: pickKey(rnd, lv)
        val time = spec.params["time"]?.let { t -> t.split("/").let { TimeSignature(it[0].toInt(), it[1].toInt()) } } ?: lv.times[rnd.nextInt(lv.times.size)]
        val bars = p.int("bars", lv.bars, 2..32)
        val hands = p.string("hands", "auto")
        return build(spec.id, lv, rnd, key, time, bars, hands, p.double("bpm", lv.bpm))
    }

    private fun pickKey(rnd: Random, lv: ReadingLevel): MusicKey {
        val choices = (-lv.maxAccidentals..lv.maxAccidentals).flatMap { f ->
            listOfNotNull(MusicKey(f, Mode.MAJOR), if (lv.minorKeys && f in -6..5) MusicKey(f, Mode.MINOR) else null)
        }
        return choices[rnd.nextInt(choices.size)]
    }

    private fun build(id: String, lv: ReadingLevel, rnd: Random, key: MusicKey, time: TimeSignature, bars: Int, hands: String, bpm: Double): Score {
        val title = "Sight-reading, level ${lv.level}: ${key.name}, ${time.numerator}/${time.denominator}"
        val b = ScoreBuilder(id, title, key = key, time = time, bpm = bpm)
        val q = b.q
        val barQ = b.measureTicks.toDouble() / q
        val compound = time.denominator == 8 && time.numerator % 3 == 0
        val harmony = harmonyPlan(bars, rnd)
        val tonicMidi = key.tonicAtOrAbove(60).let { if (it > 66) it - 12 else it }
        val lhTonic = tonicMidi - 12

        val rhOnly = hands == "right" || (hands == "auto" && lv.lh == ReadingLevel.LhStyle.NONE)
        val lhOnly = hands == "left"
        val alternate = hands == "auto" && lv.lh == ReadingLevel.LhStyle.ALTERNATE

        val rh = b.voice(Hand.RIGHT)
        val lh = b.voice(Hand.LEFT)
        var prevDegree = listOf(0, 2, 4).filter { it in lv.rangeLow..lv.rangeHigh }.let { it[rnd.nextInt(it.size)] }
        var lhPrevDegree = 0
        var forcedNext: Int? = null
        for (bar in 0 until bars) {
            forcedNext = null
            val last = bar == bars - 1
            val rhythm = RhythmVocabulary.fillBar(rnd, lv.level, barQ, compound, allowRests = lv.level >= 2, lastBar = last)
            val chordDegree = harmony[bar]
            val melodyInLeft = lhOnly || (alternate && bar % 2 == 1)
            val melodyVoice = if (melodyInLeft) lh else rh
            val baseMidi = if (melodyInLeft) lhTonic else tonicMidi
            var pos = 0.0
            for ((i, v) in rhythm.withIndex()) {
                val ticks = Math.round(abs(v) * q)
                if (v < 0) { melodyVoice.rest(ticks); pos += -v; continue }
                val strong = isStrong(pos, barQ, compound)
                val isFinal = last && i == rhythm.lastIndex
                val isPenultimate = last && i == rhythm.lastIndex - 1
                var degree = when {
                    forcedNext != null && !isFinal -> forcedNext
                    isFinal -> nearestOf(listOf(0, 7, -7), if (melodyInLeft) lhPrevDegree else prevDegree, lv)
                    isPenultimate -> nearestOf(listOf(1, -1, 6, 8), if (melodyInLeft) lhPrevDegree else prevDegree, lv)
                    else -> nextDegree(rnd, lv, if (melodyInLeft) lhPrevDegree else prevDegree, chordDegree, strong)
                }
                degree = degree.coerceIn(lv.rangeLow, lv.rangeHigh)
                var pitch = key.degreePitch(baseMidi, degree)
                val letter = key.letterOfDegree(degree)
                var spelled = spellWithLetter(pitch, letter)
                if (!strong && !isFinal && !isPenultimate && rnd.nextDouble() < lv.chromaticChance) {
                    // Chromatic lower neighbour: raise a note that sits a whole step below the next degree (e.g. F# leading to G).
                    val target = key.degreePitch(baseMidi, degree + 1)
                    val raised = if (target - pitch == 2) runCatching { spellWithLetter(pitch + 1, letter) }.getOrNull() else null
                    if (raised != null && degree + 1 <= lv.rangeHigh) { pitch += 1; spelled = raised; forcedNext = degree + 1 } else forcedNext = null
                } else forcedNext = null
                melodyVoice.note(pitch, ticks, null, spelled)
                if (melodyInLeft) lhPrevDegree = degree else prevDegree = degree
                pos += v
            }
            val other = if (melodyInLeft) rh else lh
            when {
                rhOnly && !melodyInLeft -> lh.rest(b.measureTicks)
                lhOnly -> rh.rest(b.measureTicks)
                alternate -> other.rest(b.measureTicks)
                else -> accompany(b, lh, key, chordDegree, lhTonic, lv, last, compound)
            }
            rh.tick = b.barStart(bar + 1)
            lh.tick = b.barStart(bar + 1)
        }
        b.extendTo(b.barStart(bars))
        return b.build()
    }

    private fun isStrong(pos: Double, barQ: Double, compound: Boolean): Boolean {
        if (abs(pos) < 1e-6) return true
        val mid = if (compound) barQ / 2 else if (barQ == 4.0) 2.0 else -1.0
        return abs(pos - mid) < 1e-6
    }

    private fun nearestOf(options: List<Int>, from: Int, lv: ReadingLevel): Int =
        (options.filter { it in lv.rangeLow..lv.rangeHigh }.ifEmpty { options }).minBy { abs(it - from) }

    private fun nextDegree(rnd: Random, lv: ReadingLevel, prev: Int, chordDegree: Int, strong: Boolean): Int {
        if (strong) {
            val tones = listOf(chordDegree, chordDegree + 2, chordDegree + 4).flatMap { listOf(it, it - 7, it + 7) }
                .filter { abs(it - prev) <= lv.maxLeap && it in lv.rangeLow..lv.rangeHigh }
            if (tones.isNotEmpty()) return tones[rnd.nextInt(tones.size)]
        }
        return if (rnd.nextDouble() < lv.stepChance) {
            val dir = if (prev >= lv.rangeHigh) -1 else if (prev <= lv.rangeLow) 1 else if (rnd.nextBoolean()) 1 else -1
            prev + dir
        } else {
            val leap = 2 + rnd.nextInt((lv.maxLeap - 1).coerceAtLeast(1))
            val up = prev + leap <= lv.rangeHigh && (prev - leap < lv.rangeLow || rnd.nextBoolean())
            if (up) prev + leap else prev - leap
        }
    }

    /** Chord degree (0 = I, 3 = IV, 4 = V, 5 = vi, 1 = ii) per bar: phrases of 4 bars, half cadence then perfect cadence. */
    private fun harmonyPlan(bars: Int, rnd: Random): IntArray {
        val openings = listOf(intArrayOf(0, 3), intArrayOf(0, 5), intArrayOf(0, 0), intArrayOf(0, 1), intArrayOf(0, 4))
        val plan = IntArray(bars)
        var i = 0
        var phrase = 0
        while (i < bars) {
            val len = minOf(4, bars - i)
            val finalPhrase = i + len >= bars
            val o = openings[rnd.nextInt(openings.size)]
            for (k in 0 until len) {
                plan[i + k] = when {
                    k == len - 1 && finalPhrase -> 0
                    k == len - 1 -> 4
                    k == len - 2 && finalPhrase -> 4
                    k < 2 -> o[k]
                    else -> listOf(3, 1, 5)[rnd.nextInt(3)]
                }
            }
            i += len; phrase++
        }
        return plan
    }

    private fun accompany(b: ScoreBuilder, lh: VoiceCursor, key: MusicKey, chordDegree: Int, lhTonic: Int, lv: ReadingLevel, last: Boolean, compound: Boolean) {
        val chord: Chord = RomanNumerals.diatonicTriad(key, chordDegree)
        val rootDeg = chordDegree
        val root = key.degreePitch(lhTonic, rootDeg).let { if (it > lhTonic + 4) it - 12 else it }
        val fifth = root + (chord.tones[2] - chord.tones[0] + 12) % 12
        val third = root + (chord.tones[1] - chord.tones[0] + 12) % 12
        val m = b.measureTicks
        val q = b.q
        val rl = key.letterOfDegree(rootDeg)
        fun sp(p: Int, letterOffset: Int) = spellWithLetter(p, (rl + letterOffset) % 7)
        val style = if (last && lv.lh != ReadingLevel.LhStyle.HOLD) ReadingLevel.LhStyle.BLOCK else lv.lh
        when (style) {
            ReadingLevel.LhStyle.HOLD -> lh.note(root, m, null, sp(root, 0))
            ReadingLevel.LhStyle.BLOCK -> {
                val notes = intArrayOf(root, fifth)
                val sps = listOf(sp(root, 0), sp(fifth, 4))
                if (last || compound || m <= 2 * q) lh.chord(notes, m, null, sps)
                else { lh.chord(notes, m / 2, null, sps); lh.chord(notes, m - m / 2, null, sps) }
            }
            ReadingLevel.LhStyle.WALK -> {
                val seq = intArrayOf(root, fifth, root + 12, fifth)
                val offs = intArrayOf(0, 4, 0, 4)
                val step = if (compound) q * 3 / 2 else q
                var t = 0L; var i = 0
                while (t < m) { val d = minOf(step, m - t); lh.note(seq[i % 4], d, null, sp(seq[i % 4], offs[i % 4])); t += d; i++ }
            }
            ReadingLevel.LhStyle.ALBERTI -> {
                val seq = if (compound) intArrayOf(root, third, fifth, third, fifth, third) else intArrayOf(root, fifth, third, fifth)
                val offs = if (compound) intArrayOf(0, 2, 4, 2, 4, 2) else intArrayOf(0, 4, 2, 4)
                val step = q / 2
                var t = 0L; var i = 0
                while (t < m) { val d = minOf(step, m - t); lh.note(seq[i % seq.size], d, null, sp(seq[i % seq.size], offs[i % seq.size])); t += d; i++ }
            }
            else -> lh.rest(m)
        }
    }
}

/** Note-reading flashcards: single quarter notes in a clef, range graded by level, never the same note twice running. */
object NoteReading {
    private val TREBLE = arrayOf(60..67, 60..72, 57..79, 53..84, 53..84)
    private val BASS = arrayOf(48..55, 48..60, 40..60, 36..64, 36..64)

    fun generate(spec: ExerciseSpec): Score {
        val p = Params(spec)
        val clef = p.string("clef", "treble")
        val level = p.int("level", 1, 1..5)
        val count = p.int("count", 16, 4..64).let { (it + 3) / 4 * 4 }
        val rnd = Random(spec.seed * 31 + level)
        val key = if (level >= 5) MusicKey.MAJORS[rnd.nextInt(MusicKey.MAJORS.size)].let { if (abs(it.fifths) > 3) MusicKey.C_MAJOR else it } else MusicKey.C_MAJOR
        val b = ScoreBuilder(spec.id, "Note reading (${clef}), level $level", key = key, bpm = p.double("bpm", 60.0))
        val rh = b.voice(Hand.RIGHT)
        val lh = b.voice(Hand.LEFT)
        var prev = -1
        for (i in 0 until count) {
            val useBass = when (clef) { "bass" -> true; "grand" -> rnd.nextBoolean(); else -> false }
            val range = (if (useBass) BASS else TREBLE)[level - 1]
            val diatonic = range.filter { key.degreeOf(Math.floorMod(it, 12)) >= 0 }
            var pitch: Int
            do { pitch = diatonic[rnd.nextInt(diatonic.size)] } while (pitch == prev)
            prev = pitch
            val target = if (useBass) lh else rh
            val other = if (useBass) rh else lh
            target.note(pitch, b.q, null, key.spell(pitch))
            other.rest(b.q)
        }
        return b.build()
    }
}

/** Rhythm exercises on one pitch per hand; level 8 sets the hands against each other. */
object RhythmExercises {
    fun generate(spec: ExerciseSpec): Score {
        val p = Params(spec)
        val level = p.int("level", 1, 1..8)
        val rnd = Random(spec.seed * 131 + level)
        val time = spec.params["time"]?.split("/")?.let { TimeSignature(it[0].toInt(), it[1].toInt()) }
            ?: if (level >= 6 && rnd.nextInt(3) == 0) TimeSignature(6, 8) else listOf(TimeSignature(4, 4), TimeSignature(3, 4), TimeSignature(2, 4))[rnd.nextInt(if (level >= 2) 3 else 1)]
        val bars = p.int("bars", if (level <= 2) 4 else 8, 1..32)
        val bothHands = p.string("hands", if (level >= 8) "both" else "right") == "both"
        val b = ScoreBuilder(spec.id, "Rhythm, level $level (${time.numerator}/${time.denominator})", time = time, bpm = p.double("bpm", 80.0 + level * 4))
        val compound = time.denominator == 8
        val barQ = b.measureTicks.toDouble() / b.q
        val lines = if (bothHands) listOf(Hand.RIGHT to 72, Hand.LEFT to 48) else listOf(Hand.RIGHT to 72)
        for ((hand, pitch) in lines) {
            val v = b.voice(hand)
            for (bar in 0 until bars) {
                val cells = RhythmVocabulary.fillBar(rnd, level, barQ, compound, allowRests = level >= 2, lastBar = bar == bars - 1)
                for (c in cells) {
                    val t = Math.round(abs(c) * b.q)
                    if (c < 0) v.rest(t) else v.note(pitch, t, 3)
                }
                v.tick = b.barStart(bar + 1)
            }
        }
        b.extendTo(b.barStart(bars))
        return b.build()
    }
}
