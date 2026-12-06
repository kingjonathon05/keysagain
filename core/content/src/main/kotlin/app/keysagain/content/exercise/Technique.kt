package app.keysagain.content.exercise

import app.keysagain.content.score.ScoreBuilder
import app.keysagain.content.theory.Chord
import app.keysagain.content.theory.ChordQuality
import app.keysagain.content.theory.Fingerings
import app.keysagain.content.theory.MusicKey
import app.keysagain.content.theory.ScaleType
import app.keysagain.content.theory.spellWithLetter
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Hand
import app.keysagain.model.Score

enum class Hands(val label: String) {
    RIGHT("right hand"), LEFT("left hand"), BOTH("hands together");

    val hands: List<Hand> get() = when (this) { RIGHT -> listOf(Hand.RIGHT); LEFT -> listOf(Hand.LEFT); BOTH -> listOf(Hand.RIGHT, Hand.LEFT) }
}

enum class NoteRhythm(val perBeat: Int, val label: String) {
    QUARTER(1, "quarter notes"), EIGHTH(2, "eighth notes"), TRIPLET(3, "triplets"), SIXTEENTH(4, "sixteenth notes");

    fun ticks(q: Long): Long = q / perBeat
}

enum class ScaleMotion(val label: String) { PARALLEL("parallel motion"), CONTRARY("contrary motion"), THIRDS("a 10th apart"), SIXTHS("a 6th apart") }

/** Keyboard range an exercise must fit (defaults to the 61-key DGX-305: C2..C7). */
internal data class KeyRange(val lowest: Int, val highest: Int) {
    companion object {
        fun from(p: Params) = KeyRange(p.int("lowest", 36, 21..108), p.int("highest", 96, 21..108))
    }
}

/** A run of notes for one hand: pitches with their letters (for spelling) and fingers. */
private class HandLine(val hand: Hand, val pitches: IntArray, val letters: IntArray, val fingers: IntArray)

private fun writeLines(b: ScoreBuilder, lines: List<HandLine>, noteTicks: Long) {
    val n = lines.maxOf { it.pitches.size }
    val run = (n - 1) * noteTicks
    val m = b.measureTicks
    // The last note lasts until the next barline (at least one beat).
    var last = m - run % m
    if (last < b.q) last += m
    for (line in lines) {
        val v = b.voice(line.hand)
        for (i in line.pitches.indices) {
            val d = if (i == line.pitches.size - 1) last else noteTicks
            v.note(line.pitches[i], d, line.fingers[i], spellWithLetter(line.pitches[i], line.letters[i]))
        }
    }
}

/** Shifts everything by octaves to fit [range]; returns null when it cannot fit. */
private fun fitShift(lo: Int, hi: Int, range: KeyRange): Int? {
    if (hi - lo > range.highest - range.lowest) return null
    var shift = 0
    while (hi + shift > range.highest) shift -= 12
    while (lo + shift < range.lowest) shift += 12
    return if (hi + shift <= range.highest) shift else null
}

/** Scales: major, harmonic/natural minor and chromatic, in four motions. */
object ScaleExercises {
    fun generate(spec: ExerciseSpec): Score {
        val p = Params(spec)
        val modeText = p.string("mode", "")
        if (modeText == "chromatic" || p.string("type", "") == "chromatic") return ChromaticExercises.generate(spec)
        val key = p.key()
        val type = when {
            key.isMajor -> ScaleType.MAJOR
            modeText == "natural" || modeText == "natural-minor" -> ScaleType.NATURAL_MINOR
            else -> ScaleType.HARMONIC_MINOR
        }
        return build(
            spec.id, key, type, p.int("octaves", 2, 1..4), p.enum("hands", Hands.BOTH, Hands.entries.toTypedArray()),
            p.enum("motion", ScaleMotion.PARALLEL, ScaleMotion.entries.toTypedArray()),
            p.enum("rhythm", NoteRhythm.EIGHTH, NoteRhythm.entries.toTypedArray()), p.double("bpm", 72.0), KeyRange.from(p),
        )
    }

    internal fun build(
        id: String, key: MusicKey, type: ScaleType, octavesWanted: Int, hands: Hands, motion: ScaleMotion,
        rhythm: NoteRhythm, bpm: Double, range: KeyRange = KeyRange(36, 96),
    ): Score {
        val pc = key.tonic
        val base = if (pc < 7) 48 + pc else 36 + pc
        var octaves = octavesWanted
        while (true) {
            val lines = lines(key, type, octaves, hands, motion, pc, base)
            val lo = lines.minOf { it.pitches.min() }
            val hi = lines.maxOf { it.pitches.max() }
            val shift = fitShift(lo, hi, range)
            if (shift != null || octaves == 1) {
                val s = shift ?: 0
                val shifted = lines.map { l -> HandLine(l.hand, IntArray(l.pitches.size) { l.pitches[it] + s }, l.letters, l.fingers) }
                val title = "${key.tonicName} ${type.label} scale, $octaves octave${if (octaves > 1) "s" else ""}, ${hands.label}" +
                    if (hands == Hands.BOTH && motion != ScaleMotion.PARALLEL) " (${motion.label})" else ""
                val b = ScoreBuilder(id, title, key = key, bpm = bpm)
                writeLines(b, shifted, rhythm.ticks(b.q))
                return b.build()
            }
            octaves--
        }
    }

    private fun lines(key: MusicKey, type: ScaleType, octaves: Int, hands: Hands, motion: ScaleMotion, pc: Int, base: Int): List<HandLine> {
        val top = 7 * octaves
        val updown = IntArray(2 * top + 1) { if (it <= top) it else 2 * top - it }
        val out = ArrayList<HandLine>()
        for (hand in hands.hands) {
            val (tonicMidi, degrees) = when (motion) {
                ScaleMotion.PARALLEL -> (if (hand == Hand.RIGHT) base + 12 else base) to updown
                ScaleMotion.CONTRARY -> {
                    val start = if (pc <= 6) 60 + pc else 48 + pc
                    start to if (hand == Hand.RIGHT || hands != Hands.BOTH) updown else IntArray(updown.size) { -updown[it] }
                }
                ScaleMotion.THIRDS -> (if (hand == Hand.RIGHT) base + 12 else base) to
                    (if (hand == Hand.RIGHT && hands == Hands.BOTH) IntArray(updown.size) { updown[it] + 2 } else updown)
                ScaleMotion.SIXTHS -> (if (hand == Hand.RIGHT) base + 12 else base) to
                    (if (hand == Hand.LEFT && hands == Hands.BOTH) IntArray(updown.size) { updown[it] + 2 } else updown)
            }
            val pitches = IntArray(degrees.size) { tonicMidi + type.offset(degrees[it]) }
            val letters = IntArray(degrees.size) { key.letterOfDegree(degrees[it]) }
            out += HandLine(hand, pitches, letters, Fingerings.scale(pitches, degrees, key, hand, type))
        }
        return out
    }
}

/** Chromatic scales from any note, parallel (an octave apart) or contrary (from a unison). */
object ChromaticExercises {
    fun generate(spec: ExerciseSpec): Score {
        val p = Params(spec)
        val startPc = runCatching { p.key("start", p.key()).tonic }.getOrDefault(0)
        val octaves = p.int("octaves", 1, 1..3)
        val hands = p.enum("hands", Hands.BOTH, Hands.entries.toTypedArray())
        val contrary = p.string("motion", "parallel") == "contrary"
        val rhythm = p.enum("rhythm", NoteRhythm.EIGHTH, NoteRhythm.entries.toTypedArray())
        val n = 12 * octaves
        val up = IntArray(2 * n + 1) { if (it <= n) it else 2 * n - it }
        val lines = hands.hands.map { hand ->
            val start = when {
                contrary -> 60 + (if (startPc <= 6) startPc else startPc - 12)
                hand == Hand.RIGHT -> 60 + startPc
                else -> 48 + startPc
            }
            val down = contrary && hand == Hand.LEFT && hands == Hands.BOTH
            val pitches = IntArray(up.size) { start + if (down) -up[it] else up[it] }
            val ascending = BooleanArray(up.size) { i -> if (i == 0) true else pitches[i] > pitches[i - 1] }
            // Sharps going up, flats coming down.
            val letters = IntArray(up.size) { i -> chromaticLetter(pitches[i], ascending[i]) }
            HandLine(hand, pitches, letters, Fingerings.chromatic(pitches, hand))
        }
        val title = "Chromatic scale from ${NAMES[startPc]}, $octaves octave${if (octaves > 1) "s" else ""}, ${hands.label}${if (contrary) " (contrary motion)" else ""}"
        val b = ScoreBuilder(spec.id, title, bpm = p.double("bpm", 72.0))
        writeLines(b, lines, rhythm.ticks(b.q))
        return b.build()
    }

    private val NAMES = arrayOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    private val NATURAL_LETTER = intArrayOf(0, -1, 1, -1, 2, 3, -1, 4, -1, 5, -1, 6)

    private fun chromaticLetter(pitch: Int, ascending: Boolean): Int {
        val pc = Math.floorMod(pitch, 12)
        NATURAL_LETTER[pc].takeIf { it >= 0 }?.let { return it }
        return if (ascending) NATURAL_LETTER[pc - 1] else NATURAL_LETTER[(pc + 1) % 12]
    }
}

enum class ArpeggioChord(val label: String) { TRIAD("arpeggio"), DOMINANT_7("dominant 7th arpeggio"), DIMINISHED_7("diminished 7th arpeggio") }

/** Arpeggios: tonic triads (root position and inversions), dominant 7ths and diminished 7ths. */
object ArpeggioExercises {
    fun generate(spec: ExerciseSpec): Score {
        val p = Params(spec)
        return build(
            spec.id, p.key(), p.enum("chord", ArpeggioChord.TRIAD, ArpeggioChord.entries.toTypedArray()),
            p.int("inversion", 0, 0..3), p.int("octaves", 2, 1..4), p.enum("hands", Hands.BOTH, Hands.entries.toTypedArray()),
            p.enum("rhythm", NoteRhythm.TRIPLET, NoteRhythm.entries.toTypedArray()), p.double("bpm", 60.0), KeyRange.from(p),
        )
    }

    internal fun build(
        id: String, key: MusicKey, chordType: ArpeggioChord, inversionWanted: Int, octavesWanted: Int, hands: Hands,
        rhythm: NoteRhythm, bpm: Double, range: KeyRange = KeyRange(36, 96),
    ): Score {
        val (chord, rootLetter) = when (chordType) {
            ArpeggioChord.TRIAD -> Chord(key.tonic, if (key.isMajor) ChordQuality.MAJOR else ChordQuality.MINOR) to key.tonicLetter
            ArpeggioChord.DOMINANT_7 -> Chord((key.tonic + 7) % 12, ChordQuality.DOMINANT_7) to (key.tonicLetter + 4) % 7
            ArpeggioChord.DIMINISHED_7 -> Chord(key.tonic, ChordQuality.DIMINISHED_7) to key.tonicLetter
        }
        val tones = chord.tones
        val n = tones.size
        val inversion = inversionWanted.coerceIn(0, n - 1)
        val cycle = IntArray(n) { tones[(it + inversion) % n] }
        val cycleLetters = IntArray(n) { (rootLetter + 2 * ((it + inversion) % n)) % 7 }
        var octaves = octavesWanted
        while (true) {
            val lines = hands.hands.map { hand ->
                val start = (if (cycle[0] < 7) 48 else 36) + cycle[0] + if (hand == Hand.RIGHT) 12 else 0
                val count = n * octaves + 1
                val asc = IntArray(count)
                asc[0] = start
                for (i in 1 until count) {
                    val pc = cycle[i % n]
                    asc[i] = asc[i - 1] + 1 + Math.floorMod(pc - asc[i - 1] - 1, 12)
                }
                val pitches = IntArray(2 * count - 1) { if (it < count) asc[it] else asc[2 * count - 2 - it] }
                val letters = IntArray(pitches.size) { i -> cycleLetters[(if (i < count) i else 2 * count - 2 - i) % n] }
                HandLine(hand, pitches, letters, Fingerings.arpeggio(pitches, cycle, hand))
            }
            val lo = lines.minOf { it.pitches.min() }
            val hi = lines.maxOf { it.pitches.max() }
            val shift = fitShift(lo, hi, range)
            if (shift != null || octaves == 1) {
                val s = shift ?: 0
                val shifted = lines.map { l -> HandLine(l.hand, IntArray(l.pitches.size) { l.pitches[it] + s }, l.letters, l.fingers) }
                val what = when (chordType) {
                    ArpeggioChord.TRIAD -> "${key.name} ${chordType.label}"
                    ArpeggioChord.DOMINANT_7 -> "Dominant 7th arpeggio in ${key.name}"
                    ArpeggioChord.DIMINISHED_7 -> "Diminished 7th arpeggio on ${key.tonicName}"
                }
                val inv = listOf("", ", 1st inversion", ", 2nd inversion", ", 3rd inversion")[inversion]
                val b = ScoreBuilder(id, "$what$inv, $octaves octave${if (octaves > 1) "s" else ""}, ${hands.label}", key = key, bpm = bpm)
                writeLines(b, shifted, rhythm.ticks(b.q))
                return b.build()
            }
            octaves--
        }
    }
}

enum class FiveFingerPattern(val label: String, internal val degrees: IntArray) {
    UPDOWN("up and down", intArrayOf(0, 1, 2, 3, 4, 3, 2, 1)),
    THIRDS("broken thirds", intArrayOf(0, 2, 1, 3, 2, 4, 3, 1, 2, 0, 1, 3)),
    BROKEN("broken chord", intArrayOf(0, 2, 4, 2, 0, 2, 4, 2)),
    REPEATED("repeated notes", intArrayOf(0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 3, 3, 2, 2, 1, 1)),
    LEGATO_STACCATO("legato pairs", intArrayOf(0, 1, 1, 2, 2, 3, 3, 4, 4, 3, 3, 2, 2, 1, 1, 0)),
}

/** Five-finger positions in any key, optionally travelling round the circle of fifths. */
object FiveFingerExercises {
    fun generate(spec: ExerciseSpec): Score {
        val p = Params(spec)
        val key = p.key()
        val pattern = p.enum("pattern", FiveFingerPattern.UPDOWN, FiveFingerPattern.entries.toTypedArray())
        val hands = p.enum("hands", Hands.BOTH, Hands.entries.toTypedArray())
        val rhythm = p.enum("rhythm", if (pattern == FiveFingerPattern.REPEATED) NoteRhythm.EIGHTH else NoteRhythm.QUARTER, NoteRhythm.entries.toTypedArray())
        val repeats = p.int("repeats", 2, 1..8)
        val circle = p.bool("circle", false)
        val keys = if (circle) (if (key.isMajor) MusicKey.CIRCLE_MAJORS else MusicKey.CIRCLE_MINORS) else listOf(key)
        val title = if (circle) "Five-finger ${pattern.label} round the circle of fifths, ${hands.label}"
        else "Five-finger ${pattern.label} in ${key.name}, ${hands.label}"
        val b = ScoreBuilder(spec.id, title, key = if (circle) MusicKey(0, key.mode) else key, bpm = p.double("bpm", 84.0))
        val d = rhythm.ticks(b.q)
        val cursors = hands.hands.associateWith { b.voice(it) }
        for (k in keys) {
            val rhBase = k.tonicAtOrAbove(if (k.tonic <= 7) 60 else 48)
            val seq = IntArray(pattern.degrees.size * repeats + 1) { if (it < pattern.degrees.size * repeats) pattern.degrees[it % pattern.degrees.size] else 0 }
            for (hand in hands.hands) {
                val tonic = if (hand == Hand.RIGHT) rhBase else rhBase - 12
                val v = cursors.getValue(hand)
                for ((i, deg) in seq.withIndex()) {
                    val pitch = k.degreePitch(tonic, deg)
                    val isLast = i == seq.size - 1
                    val dur = if (isLast) b.measureTicks - (v.tick + 0) % b.measureTicks else d
                    v.note(pitch, if (dur <= 0) b.measureTicks else dur, Fingerings.fiveFinger(deg, hand), spellWithLetter(pitch, k.letterOfDegree(deg)))
                }
            }
        }
        return b.build()
    }
}

/** Hanon-style exercises (The Virtuoso Pianist Nos. 1–3), diatonic in any key, ascending then descending. */
object HanonExercises {
    private class Pattern(val up: IntArray, val rhUp: IntArray, val lhUp: IntArray)

    private val PATTERNS = mapOf(
        1 to Pattern(intArrayOf(0, 2, 3, 4, 5, 4, 3, 2), intArrayOf(1, 2, 3, 4, 5, 4, 3, 2), intArrayOf(5, 4, 3, 2, 1, 2, 3, 4)),
        2 to Pattern(intArrayOf(0, 2, 5, 4, 3, 4, 3, 2), intArrayOf(1, 2, 5, 4, 3, 4, 3, 2), intArrayOf(5, 3, 1, 2, 3, 2, 3, 4)),
        3 to Pattern(intArrayOf(0, 2, 5, 4, 3, 2, 3, 4), intArrayOf(1, 2, 5, 4, 3, 2, 3, 4), intArrayOf(5, 3, 1, 2, 3, 4, 3, 2)),
    )

    fun generate(spec: ExerciseSpec): Score {
        val p = Params(spec)
        val number = p.int("number", 1, 1..3)
        val key = p.key()
        val octaves = p.int("octaves", 2, 1..3)
        val hands = p.enum("hands", Hands.BOTH, Hands.entries.toTypedArray())
        val rhythm = p.enum("rhythm", NoteRhythm.SIXTEENTH, NoteRhythm.entries.toTypedArray())
        val range = KeyRange.from(p)
        val pat = PATTERNS.getValue(number)
        val groups = 7 * octaves
        val top = groups + 4
        val degrees = ArrayList<Int>()
        val rhF = ArrayList<Int>()
        val lhF = ArrayList<Int>()
        for (s in 0 until groups) for (i in 0 until 8) { degrees += s + pat.up[i]; rhF += pat.rhUp[i]; lhF += pat.lhUp[i] }
        // Descending mirrors the shape; each hand uses the other hand's ascending fingering.
        for (s in top downTo top - groups + 1) for (i in 0 until 8) { degrees += s - pat.up[i]; rhF += pat.lhUp[i]; lhF += pat.rhUp[i] }
        degrees += 0; rhF += 1; lhF += 5

        val lhTonic = 36 + key.tonic
        val span = key.degreePitch(0, top)
        val rhTonic = if (lhTonic + 24 + span <= range.highest) lhTonic + 24 else lhTonic + 12
        val b = ScoreBuilder(spec.id, "Hanon No. $number in ${key.name}, ${hands.label}", key = key, bpm = p.double("bpm", 60.0))
        val lines = hands.hands.map { hand ->
            val tonic = if (hand == Hand.RIGHT) rhTonic else lhTonic
            val pitches = IntArray(degrees.size) { key.degreePitch(tonic, degrees[it]) }
            val letters = IntArray(degrees.size) { key.letterOfDegree(degrees[it]) }
            HandLine(hand, pitches, letters, (if (hand == Hand.RIGHT) rhF else lhF).toIntArray())
        }
        writeLines(b, lines, rhythm.ticks(b.q))
        return b.build()
    }
}

