package app.keysagain.learn.music

import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Hand
import app.keysagain.model.Mode
import app.keysagain.model.Score
import app.keysagain.model.TimeSignature
import kotlin.random.Random

/** Parameter names used in [ExerciseSpec.params] by the learning screens. */
object ExerciseParams {
    const val KEY = "key"            // Key.id(), e.g. "0M" (C major), "9m" (A minor)
    const val HANDS = "hands"        // LEFT | RIGHT | BOTH
    const val OCTAVES = "octaves"    // 1..4
    const val MOTION = "motion"      // parallel | contrary | thirds | sixths
    const val BPM = "bpm"
    const val SUBDIVISION = "subdivision" // notes per beat: 1, 2, 4
    const val NUMBER = "number"      // Hanon exercise number
    const val PROGRESSION = "progression" // roman numerals separated by '-', e.g. "I-IV-V7-I"
    const val LEVEL = "level"        // sight-reading level 1..10
    const val BARS = "bars"

    const val SCALE = "scale"
    const val ARPEGGIO = "arpeggio"
    const val FIVE_FINGER = "fivefinger"
    const val HANON = "hanon"
    const val CHORD_INVERSIONS = "chord-inversions"
    const val CHORD_PROGRESSION = "chord-progression"
    const val SIGHT_READ = "sightread"

    val ALL = setOf(SCALE, ARPEGGIO, FIVE_FINGER, HANON, CHORD_INVERSIONS, CHORD_PROGRESSION, SIGHT_READ)
}

/**
 * Deterministic local exercise generators. The learning screens prefer :core:content's
 * [app.keysagain.model.ExerciseGenerator] for any generator id it supports and use these otherwise.
 */
object LocalExercises {
    fun supports(generator: String) = generator in ExerciseParams.ALL

    fun generate(spec: ExerciseSpec): Score {
        val p = spec.params
        val key = p[ExerciseParams.KEY]?.let { Key.fromId(it) } ?: Key(0, Mode.MAJOR)
        val hands = p[ExerciseParams.HANDS] ?: "RIGHT"
        val bpm = p[ExerciseParams.BPM]?.toDoubleOrNull() ?: 80.0
        return when (spec.generator) {
            ExerciseParams.SCALE -> scale(spec.id, key, hands, p[ExerciseParams.OCTAVES]?.toIntOrNull() ?: 1, p[ExerciseParams.MOTION] ?: "parallel", bpm, p[ExerciseParams.SUBDIVISION]?.toIntOrNull() ?: 2)
            ExerciseParams.ARPEGGIO -> arpeggio(spec.id, key, hands, p[ExerciseParams.OCTAVES]?.toIntOrNull() ?: 1, bpm, p[ExerciseParams.SUBDIVISION]?.toIntOrNull() ?: 2)
            ExerciseParams.FIVE_FINGER -> fiveFinger(spec.id, key, hands, bpm)
            ExerciseParams.HANON -> hanon(spec.id, p[ExerciseParams.NUMBER]?.toIntOrNull() ?: 1, key, hands, bpm)
            ExerciseParams.CHORD_INVERSIONS -> inversions(spec.id, key, hands, bpm)
            ExerciseParams.CHORD_PROGRESSION -> progression(spec.id, key, p[ExerciseParams.PROGRESSION] ?: "I-IV-V7-I", bpm)
            ExerciseParams.SIGHT_READ -> sightRead(spec.id, p[ExerciseParams.LEVEL]?.toIntOrNull() ?: 1, spec.seed, p[ExerciseParams.BARS]?.toIntOrNull())
            else -> error("Unknown generator ${spec.generator}")
        }
    }

    private fun handsOf(h: String) = when (h.uppercase()) { "LEFT" -> listOf(Hand.LEFT); "BOTH" -> listOf(Hand.RIGHT, Hand.LEFT); else -> listOf(Hand.RIGHT) }

    /** Tonic in the octave starting at or above [floor]. */
    private fun tonicAbove(key: Key, floor: Int) = floor + (key.tonic - floor).mod(12)

    /** Pitch of scale degree [degree] (may be negative or > 6) above [tonic]. */
    fun degreePitch(tonic: Int, scale: IntArray, degree: Int): Int {
        val oct = Math.floorDiv(degree, scale.size)
        return tonic + 12 * oct + scale[degree.mod(scale.size)]
    }

    fun scale(id: String, key: Key, hands: String, octaves: Int, motion: String, bpm: Double, subdivision: Int): Score {
        val oct = octaves.coerceIn(1, 4)
        val b = ScoreBuilder(id, "${key.name} scale", bpm = bpm, key = key)
        val step = b.q / subdivision.coerceIn(1, 4)
        val steps = key.scale
        val up = (0..oct * 7).toList()
        val degrees = up + up.reversed().drop(1)
        val rhTonic = tonicAbove(key, 60)
        val lhTonic = rhTonic - 12 * if (oct >= 2) 2 else 1
        for (h in handsOf(hands)) {
            degrees.forEachIndexed { i, d ->
                val start = i * step
                val pitch = when (h) {
                    Hand.RIGHT -> when (motion) {
                        "thirds" -> degreePitch(rhTonic, steps, d + 2)
                        else -> degreePitch(rhTonic, steps, d)
                    }
                    Hand.LEFT -> when (motion) {
                        "contrary" -> degreePitch(rhTonic, steps, -d)
                        "sixths" -> degreePitch(lhTonic, steps, d - 5)
                        else -> degreePitch(lhTonic, steps, d)
                    }
                }
                b.note(pitch, start, if (i == degrees.lastIndex) b.q else step, h, scaleFinger(key, h, motion, d, oct))
            }
        }
        val motionLabel = if (hands.uppercase() == "BOTH" && motion != "parallel") ", $motion motion" else ""
        return b.build().copy(title = "${key.name} scale, ${oct} oct${motionLabel}")
    }

    /**
     * Standard fingering for scales starting on C, D, E, G or A (the "C-major group"), parallel or
     * contrary motion. Other keys return null and are left to the fingering generator.
     */
    fun scaleFinger(key: Key, hand: Hand, motion: String, degree: Int, octaves: Int): Int? {
        if (key.tonic !in intArrayOf(0, 2, 4, 7, 9) || motion == "thirds" || motion == "sixths") return null
        val up = intArrayOf(1, 2, 3, 1, 2, 3, 4)
        val lhUp = intArrayOf(5, 4, 3, 2, 1, 3, 2)
        val top = octaves * 7
        return when {
            hand == Hand.RIGHT -> if (degree == top) 5 else up[degree.mod(7)]
            motion == "contrary" -> if (degree == top) 5 else up[degree.mod(7)] // LH mirrors RH going down
            else -> if (degree == top) 1 else lhUp[degree.mod(7)]
        }
    }

    fun arpeggio(id: String, key: Key, hands: String, octaves: Int, bpm: Double, subdivision: Int): Score {
        val oct = octaves.coerceIn(1, 4)
        val b = ScoreBuilder(id, "${key.name} arpeggio", bpm = bpm, key = key)
        val step = b.q / subdivision.coerceIn(1, 4)
        val triad = if (key.mode == Mode.MAJOR) intArrayOf(0, 4, 7) else intArrayOf(0, 3, 7)
        val up = (0..oct * 3).map { 12 * (it / 3) + triad[it % 3] }
        val seq = up + up.reversed().drop(1)
        val rh = tonicAbove(key, 60)
        val lh = rh - 12 * if (oct >= 2) 2 else 1
        for (h in handsOf(hands)) seq.forEachIndexed { i, off ->
            b.note((if (h == Hand.RIGHT) rh else lh) + off, i * step, if (i == seq.lastIndex) b.q else step, h)
        }
        return b.build().copy(title = "${key.name} arpeggio, $oct oct")
    }

    fun fiveFinger(id: String, key: Key, hands: String, bpm: Double): Score {
        val b = ScoreBuilder(id, "Five-finger pattern in ${key.name}", bpm = bpm, key = key)
        val pattern = intArrayOf(0, 1, 2, 3, 4, 3, 2, 1, 0, 2, 4, 2, 0, 1, 2, 3, 4, 3, 2, 1, 0)
        val rh = tonicAbove(key, 60)
        val lh = rh - 12
        for (h in handsOf(hands)) pattern.forEachIndexed { i, d ->
            val tonic = if (h == Hand.RIGHT) rh else lh
            val finger = if (h == Hand.RIGHT) d + 1 else 5 - d
            b.note(degreePitch(tonic, key.scale, d), i * b.q, if (i == pattern.lastIndex) b.q * 3 else b.q, h, finger)
        }
        return b.build()
    }

    /**
     * Hanon-style patterns: [number] 1 = "the virtuoso pianist" no. 1 shape (up a 6th and back,
     * rising by step), 2 and 3 use the no. 2/3 cells. Played in sixteenths, ascending then descending.
     */
    fun hanon(id: String, number: Int, key: Key, hands: String, bpm: Double): Score {
        val cells = when (number) {
            2 -> intArrayOf(0, 2, 5, 4, 3, 4, 3, 2)
            3 -> intArrayOf(0, 2, 5, 4, 3, 2, 3, 4)
            else -> intArrayOf(0, 2, 3, 4, 5, 4, 3, 2)
        }
        val b = ScoreBuilder(id, "Hanon no. ${number.coerceIn(1, 3)} in ${key.name}", bpm = bpm, key = key)
        val step = b.q / 4
        val rh = tonicAbove(key, 60)
        val lh = rh - 12
        var t = 0L
        val shifts = (0..6) + (7 downTo 1)
        val descCells = mirrorDescending(cells)
        for ((si, shift) in shifts.withIndex()) {
            val cell = if (si > 6) descCells else cells
            for (c in cell) {
                for (h in handsOf(hands)) {
                    val tonic = if (h == Hand.RIGHT) rh else lh
                    b.note(degreePitch(tonic, key.scale, shift + c), t, step, h, fingerForHanon(h, c))
                }
                t += step
            }
        }
        for (h in handsOf(hands)) b.note(if (h == Hand.RIGHT) rh else lh, t, b.q * 2, h, if (h == Hand.RIGHT) 1 else 5)
        return b.build()
    }

    /** Descending Hanon cell: the ascending cell inverted, starting from the 6th above. */
    private fun mirrorDescending(cell: IntArray): IntArray = IntArray(cell.size) { 5 - cell[it] }

    private fun fingerForHanon(hand: Hand, offset: Int): Int {
        val f = (offset.coerceIn(0, 5)).let { if (it >= 5) 5 else it + 1 }
        return if (hand == Hand.RIGHT) f else 6 - f
    }

    fun inversions(id: String, key: Key, hands: String, bpm: Double): Score {
        val b = ScoreBuilder(id, "${key.shortName} chord inversions", bpm = bpm, key = key)
        val chords = listOf(0, 3, 4, 0) // I IV V I degrees
        var t = 0L
        for (deg in chords) {
            val chord = ChordIdentifier.diatonic(key, deg)
            val base = Chord(chord.root, chord.quality).voicing(60)
            val positions = listOf(base, listOf(base[1], base[2], base[0] + 12), listOf(base[2], base[0] + 12, base[1] + 12))
            val seq = positions + positions.reversed().drop(1)
            for (voicing in seq) {
                for (h in handsOf(hands)) b.chord(if (h == Hand.RIGHT) voicing else voicing.map { it - 12 }, t, b.q * 2, h)
                b.symbol(t, chord.symbol(key.preferFlats))
                t += b.q * 2
            }
        }
        return b.build()
    }

    /** Block-chord progression: right-hand close voicings with smooth voice leading, left-hand roots. */
    fun progression(id: String, key: Key, progression: String, bpm: Double): Score {
        val b = ScoreBuilder(id, "${progression.replace("-", " ")} in ${key.shortName}", bpm = bpm, key = key)
        val numerals = progression.split('-', ' ', ',').filter { it.isNotBlank() }
        var prev: List<Int>? = null
        numerals.forEachIndexed { i, rn ->
            val chord = RomanNumerals.parse(rn, key) ?: return@forEachIndexed
            val voicing = Voicing.nearest(chord, prev, around = 64)
            prev = voicing
            val t = i * b.barTicks
            b.chord(voicing, t, b.barTicks, Hand.RIGHT)
            b.note(48 + (chord.bass - 48).mod(12), t, b.barTicks, Hand.LEFT)
            b.symbol(t, chord.symbol(key.preferFlats))
        }
        return b.build()
    }

    /**
     * Endless sight-reading generator. Level 1: C major five-finger, quarters and halves, right hand.
     * Each level widens the range, adds keys, rhythms, the left hand and 3/4 time.
     */
    fun sightRead(id: String, level: Int, seed: Long, bars: Int? = null): Score {
        val lv = level.coerceIn(1, 10)
        val rnd = Random(seed)
        val keys = when {
            lv <= 2 -> listOf(Key(0, Mode.MAJOR))
            lv <= 4 -> listOf(Key(0, Mode.MAJOR), Key(7, Mode.MAJOR), Key(5, Mode.MAJOR))
            lv <= 6 -> listOf(0, 7, 5, 2, 10).map { Key(it, Mode.MAJOR) } + Key(9, Mode.MINOR)
            else -> Key.ALL.filter { kotlin.math.abs(it.fifths) <= 4 }
        }
        val key = keys[rnd.nextInt(keys.size)]
        val ts = if (lv >= 5 && rnd.nextInt(3) == 0) TimeSignature(3, 4) else TimeSignature(4, 4)
        val nBars = bars ?: if (lv <= 3) 4 else 8
        val b = ScoreBuilder(id, "Sight-reading, level $lv", timeSignature = ts, bpm = (60 + lv * 6).toDouble(), key = key)
        val q = b.q
        val beats = ts.numerator
        val rhythms: List<List<Long>> = buildList {
            add(List(beats) { q })
            add(listOf(q * 2) + List(beats - 2) { q })
            if (beats == 4) { add(listOf(q * 2, q * 2)); add(listOf(q, q, q * 2)) } else add(listOf(q * 3))
            if (lv >= 3) { add(listOf(q / 2, q / 2) + List(beats - 1) { q }); add(List(beats - 1) { q } + listOf(q / 2, q / 2)) }
            if (lv >= 5) { add(listOf(q * 3 / 2, q / 2) + List(beats - 2) { q }) }
            if (lv >= 7) { add(List(beats * 2) { q / 2 }) }
        }
        val span = when { lv <= 2 -> 4; lv <= 4 -> 7; lv <= 6 -> 9; else -> 12 } // degrees above the tonic
        val rhTonic = tonicAbove(key, 60)
        var degree = rnd.nextInt(0, minOf(5, span + 1))
        val leftHand = lv >= 2
        val scale = key.scale
        for (bar in 0 until nBars) {
            var t = bar * b.barTicks
            val pattern = if (bar == nBars - 1) listOf(b.barTicks) else rhythms[rnd.nextInt(rhythms.size)]
            for ((ni, dur) in pattern.withIndex()) {
                if (bar == nBars - 1) degree = 0 else if (bar > 0 || ni > 0) {
                    val maxLeap = when { lv <= 1 -> 1; lv <= 3 -> 2; lv <= 6 -> 4; else -> 5 }
                    var step = rnd.nextInt(-maxLeap, maxLeap + 1)
                    if (step == 0 && rnd.nextBoolean()) step = if (rnd.nextBoolean()) 1 else -1
                    degree = (degree + step).coerceIn(0, span)
                }
                var pitch = degreePitch(rhTonic, scale, degree)
                if (lv >= 8 && rnd.nextInt(8) == 0 && bar != nBars - 1) pitch += if (rnd.nextBoolean()) 1 else -1
                b.note(pitch, t, dur, Hand.RIGHT, finger = if (lv <= 2 && degree <= 4) degree + 1 else null)
                t += dur
            }
            if (leftHand) {
                val lhTonic = rhTonic - 12
                val root = if (bar == nBars - 1) 0 else listOf(0, 3, 4, 0, 5, 4)[rnd.nextInt(if (lv <= 3) 3 else 6)]
                val start = bar * b.barTicks
                if (lv <= 4) {
                    b.note(degreePitch(lhTonic, scale, root) - if (lv <= 2) 0 else 12, start, b.barTicks, Hand.LEFT)
                } else {
                    val half = b.barTicks / (if (beats == 4) 2 else 3)
                    var lt = start
                    var k = 0
                    while (lt < start + b.barTicks) {
                        b.note(degreePitch(lhTonic - 12, scale, root + if (k % 2 == 0) 0 else 4), lt, half, Hand.LEFT)
                        lt += half; k++
                    }
                }
            }
        }
        return b.build(nBars)
    }
}

/** Roman numeral parsing ("I", "ii", "V7", "bVII", "vii°", "IV/5" not supported). */
object RomanNumerals {
    private val ORDER = listOf("VII", "VI", "IV", "V", "III", "II", "I")

    fun parse(text: String, key: Key): Chord? {
        var s = text.trim()
        var shift = 0
        while (s.startsWith("b") || s.startsWith("#")) { shift += if (s[0] == 'b') -1 else 1; s = s.substring(1) }
        val upper = s.uppercase()
        val numeral = ORDER.firstOrNull { upper.startsWith(it) } ?: return null
        val isUpper = s.startsWith(numeral)
        val rest = s.substring(numeral.length)
        val degree = listOf("I", "II", "III", "IV", "V", "VI", "VII").indexOf(numeral)
        val root = (key.tonic + key.scale[degree] + shift).mod(12)
        val quality = when {
            rest.startsWith("°7") || rest.startsWith("o7") -> ChordQuality.DIMINISHED7
            rest.startsWith("ø") -> ChordQuality.HALF_DIMINISHED7
            rest.startsWith("°") || rest.startsWith("o") -> ChordQuality.DIMINISHED
            rest.startsWith("+") -> ChordQuality.AUGMENTED
            rest.startsWith("maj7") -> if (isUpper) ChordQuality.MAJOR7 else ChordQuality.MINOR_MAJOR7
            rest.startsWith("7") -> if (isUpper) ChordQuality.DOMINANT7 else ChordQuality.MINOR7
            rest.startsWith("6") -> if (isUpper) ChordQuality.MAJOR6 else ChordQuality.MINOR6
            else -> if (isUpper) ChordQuality.MAJOR else ChordQuality.MINOR
        }
        return Chord(root, quality)
    }
}

/** Voice leading: picks the inversion of a chord closest to the previous voicing. */
object Voicing {
    fun nearest(chord: Chord, previous: List<Int>?, around: Int = 64): List<Int> {
        val tones = chord.quality.intervals.map { (chord.root + it).mod(12) }.distinct().take(4)
        val candidates = ArrayList<List<Int>>()
        for (inv in tones.indices) {
            val ordered = tones.drop(inv) + tones.take(inv)
            for (base in around - 12..around + 6) {
                if (base.mod(12) != ordered[0]) continue
                val v = ArrayList<Int>(ordered.size)
                var last = base
                v += base
                for (k in 1 until ordered.size) { var p = last + (ordered[k] - last).mod(12); if (p == last) p += 12; v += p; last = p }
                candidates += v
            }
        }
        if (candidates.isEmpty()) return chord.voicing(around - 6)
        val target = previous
        return if (target == null) candidates.minBy { kotlin.math.abs(it.average() - around) }
        else candidates.minBy { c -> movement(c, target) }
    }

    private fun movement(a: List<Int>, b: List<Int>): Int {
        var total = 0
        for (p in a) total += b.minOf { kotlin.math.abs(it - p) }
        return total + kotlin.math.abs(a.size - b.size) * 2
    }
}
