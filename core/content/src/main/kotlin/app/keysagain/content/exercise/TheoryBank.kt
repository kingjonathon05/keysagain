package app.keysagain.content.exercise

import app.keysagain.content.score.ScoreBuilder
import app.keysagain.content.theory.Chord
import app.keysagain.content.theory.ChordQuality
import app.keysagain.content.theory.Interval
import app.keysagain.content.theory.MusicKey
import app.keysagain.content.theory.RomanNumerals
import app.keysagain.content.theory.ScaleType
import app.keysagain.content.theory.pitchClassName
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Hand
import app.keysagain.model.NoteEvent
import app.keysagain.model.Score
import kotlin.math.abs
import kotlin.random.Random

enum class TheoryTopic(val id: String, val title: String) {
    NOTE_NAMES("note-names", "Note names on the keyboard"),
    INTERVALS("intervals", "Intervals"),
    KEY_SIGNATURES("key-signatures", "Key signatures"),
    CIRCLE_OF_FIFTHS("circle-of-fifths", "The circle of fifths"),
    SCALES("scales", "Scale construction"),
    CHORD_BUILDING("chord-building", "Building chords"),
    CADENCES("cadences", "Cadences"),
    ROMAN_NUMERALS("roman-numerals", "Roman numerals");

    companion object {
        fun fromId(id: String): TheoryTopic = entries.firstOrNull { it.id == id || it.name.equals(id, true) }
            ?: throw IllegalArgumentException("Unknown theory topic: $id")
    }
}

/** What the player must play to answer a theory question. Answers are checked against played "moments" (notes struck together). */
sealed interface TheoryAnswer {
    fun check(played: List<IntArray>): Boolean

    /** Exactly these pitch classes, together or one after another; [bass] (pc) must be the lowest when set; [exact] pins octaves. */
    data class Notes(val pitchClasses: Set<Int>, val bass: Int? = null, val exact: List<Int>? = null) : TheoryAnswer {
        override fun check(played: List<IntArray>): Boolean {
            val all = played.flatMap { it.toList() }
            if (all.isEmpty()) return false
            if (exact != null) return all.sorted() == exact.sorted()
            if (all.map { Math.floorMod(it, 12) }.toSet() != pitchClasses) return false
            return bass == null || Math.floorMod(all.min(), 12) == bass
        }
    }

    /** Two notes, [semitones] apart, the lower on pitch class [lowPc] (melodically upwards or together). */
    data class IntervalAbove(val lowPc: Int, val semitones: Int) : TheoryAnswer {
        override fun check(played: List<IntArray>): Boolean {
            val all = played.flatMap { it.sorted() }
            if (all.size != 2) return false
            val lo = minOf(all[0], all[1]); val hi = maxOf(all[0], all[1])
            return Math.floorMod(lo, 12) == lowPc && hi - lo == semitones && (played.size == 1 || all[0] == lo)
        }
    }

    /** A single-note line whose pitch classes are [pitchClasses] in order, strictly ascending in pitch when [ascending]. */
    data class Melody(val pitchClasses: List<Int>, val ascending: Boolean = true) : TheoryAnswer {
        override fun check(played: List<IntArray>): Boolean {
            val line = played.map { it.min() }
            if (line.size != pitchClasses.size) return false
            if (line.indices.any { Math.floorMod(line[it], 12) != pitchClasses[it] }) return false
            return !ascending || line.zipWithNext().all { (a, b) -> b > a }
        }
    }

    /** A sequence of chords, each checked as [Notes] (cadences, progressions). */
    data class Sequence(val steps: List<Notes>) : TheoryAnswer {
        override fun check(played: List<IntArray>): Boolean =
            played.size == steps.size && steps.indices.all { steps[it].check(listOf(played[it])) }
    }

    companion object {
        /** Groups NoteOn events into moments: notes starting within [windowMs] of the first note of a group are one moment. */
        fun momentsFrom(events: List<NoteEvent>, windowMs: Double = 80.0): List<IntArray> {
            val ons = events.filterIsInstance<NoteEvent.NoteOn>().sortedBy { it.timeNanos }
            val out = ArrayList<IntArray>()
            var group = ArrayList<Int>()
            var groupStart = 0L
            for (e in ons) {
                if (group.isNotEmpty() && (e.timeNanos - groupStart) / 1e6 > windowMs) { out += group.toIntArray(); group = ArrayList() }
                if (group.isEmpty()) groupStart = e.timeNanos
                group += e.note
            }
            if (group.isNotEmpty()) out += group.toIntArray()
            return out
        }
    }
}

data class TheoryQuestion(
    val id: String,
    val topic: TheoryTopic,
    val level: Int,
    val prompt: String,
    val explanation: String,
    val answer: TheoryAnswer,
) {
    fun check(played: List<IntArray>): Boolean = answer.check(played)

    /** A model answer the app can play or show. */
    fun modelAnswer(): Score {
        val b = ScoreBuilder(id, prompt.take(60), bpm = 72.0)
        val rh = b.voice(Hand.RIGHT)
        val lh = b.voice(Hand.LEFT)
        when (val a = answer) {
            is TheoryAnswer.Notes -> {
                val pitches = a.exact ?: voice(a.pitchClasses, a.bass)
                rh.chord(pitches.toIntArray(), b.q * 4)
            }
            is TheoryAnswer.IntervalAbove -> {
                val low = 60 + a.lowPc.let { if (it > 7) it - 12 else it }
                rh.note(low, b.q * 2); rh.note(low + a.semitones, b.q * 2)
            }
            is TheoryAnswer.Melody -> {
                var prev = 59
                for (pc in a.pitchClasses) { val p = prev + 1 + Math.floorMod(pc - prev - 1, 12); rh.note(p, b.q); prev = p }
            }
            is TheoryAnswer.Sequence -> for (step in a.steps) {
                val pcs = step.pitchClasses.toList()
                val bassPc = step.bass ?: pcs.first()
                val upper = voice(step.pitchClasses, null)
                rh.chord(upper.toIntArray(), b.q * 2)
                lh.note(43 + Math.floorMod(bassPc - 43, 12), b.q * 2)
            }
        }
        return b.build()
    }

    private fun voice(pcs: Set<Int>, bass: Int?): List<Int> {
        val start = bass ?: pcs.minBy { Math.floorMod(it - 0, 12) }
        val ordered = listOf(start) + pcs.filter { it != start }.sortedBy { Math.floorMod(it - start, 12) }
        var prev = 59
        return ordered.map { pc -> (prev + 1 + Math.floorMod(pc - prev - 1, 12)).also { prev = it } }
    }
}

/**
 * Theory question banks answered by playing: deterministic per (topic, level, seed).
 * Levels 1..4 widen the keys and add inversions, minor keys and sevenths.
 */
object TheoryBank {
    private fun keysUpTo(n: Int, minor: Boolean): List<MusicKey> =
        MusicKey.ALL24.filter { abs(it.fifths) <= n && (minor || it.isMajor) }

    private fun pcName(pc: Int, key: MusicKey) = pitchClassName(key.spell(60 + pc))

    fun question(topic: TheoryTopic, level: Int, seed: Long): TheoryQuestion {
        val lv = level.coerceIn(1, 4)
        val rnd = Random(seed * 101 + topic.ordinal * 7 + lv)
        val id = "theory-${topic.id}-$lv-$seed"
        return when (topic) {
            TheoryTopic.NOTE_NAMES -> {
                val range = listOf(53..72, 48..79, 41..84, 36..88)[lv - 1]
                val white = lv < 3
                val candidates = range.filter { !white || app.keysagain.model.Pitch.isBlack(it).not() }
                val p = candidates[rnd.nextInt(candidates.size)]
                val name = MusicKey.C_MAJOR.spell(p)
                val where = when {
                    p == 60 -> "middle C"
                    p > 60 -> "${(p - 60)} semitones above middle C"
                    else -> "${60 - p} semitones below middle C"
                }
                TheoryQuestion(id, topic, lv, "Play $name.", "$name is $where.", TheoryAnswer.Notes(setOf(p % 12), exact = listOf(p)))
            }
            TheoryTopic.INTERVALS -> {
                val pool = listOf(
                    listOf(Interval.MAJOR_2ND, Interval.MAJOR_3RD, Interval.PERFECT_4TH, Interval.PERFECT_5TH, Interval.OCTAVE),
                    listOf(Interval.MINOR_3RD, Interval.MAJOR_3RD, Interval.PERFECT_4TH, Interval.PERFECT_5TH, Interval.MAJOR_6TH, Interval.MINOR_2ND),
                    Interval.entries.filter { it != Interval.UNISON },
                    Interval.entries.filter { it != Interval.UNISON },
                )[lv - 1]
                val iv = pool[rnd.nextInt(pool.size)]
                val key = keysUpTo(listOf(0, 2, 4, 6)[lv - 1], false).let { it[rnd.nextInt(it.size)] }
                val low = key.tonic
                val lowName = key.tonicName
                val upperName = pcName((low + iv.semitones) % 12, key)
                TheoryQuestion(
                    id, topic, lv, "Play a ${iv.label} above $lowName.",
                    "A ${iv.label} is ${iv.semitones} semitone${if (iv.semitones == 1) "" else "s"}: $lowName up to $upperName.",
                    TheoryAnswer.IntervalAbove(low, iv.semitones),
                )
            }
            TheoryTopic.KEY_SIGNATURES -> {
                val minor = lv >= 3
                val key = keysUpTo(listOf(2, 4, 6, 7)[lv - 1], minor).filter { it.fifths != 0 }.let { it[rnd.nextInt(it.size)] }
                val count = abs(key.fifths)
                val kind = if (key.fifths > 0) "sharp" else "flat"
                val accidentals = (if (key.fifths > 0) listOf(6, 1, 8, 3, 10, 5, 0) else listOf(10, 3, 8, 1, 6, 11, 4)).take(count)
                val accNames = accidentals.map { pcName(it, key) }
                if (lv % 2 == 0) {
                    TheoryQuestion(
                        id, topic, lv, "Play the ${kind}s in the key signature of ${key.name}.",
                        "${key.name} has $count $kind${if (count > 1) "s" else ""}: ${accNames.joinToString(", ")}.",
                        TheoryAnswer.Notes(accidentals.toSet()),
                    )
                } else {
                    val triad = RomanNumerals.diatonicTriad(key, 0)
                    TheoryQuestion(
                        id, topic, lv, "Which ${if (key.isMajor) "major" else "minor"} key has $count $kind${if (count > 1) "s" else ""}? Play its tonic triad.",
                        "$count $kind${if (count > 1) "s" else ""} (${accNames.joinToString(", ")}) is ${key.name}.",
                        TheoryAnswer.Notes(triad.pitchClasses),
                    )
                }
            }
            TheoryTopic.CIRCLE_OF_FIFTHS -> {
                val key = keysUpTo(listOf(3, 5, 6, 6)[lv - 1], false).let { it[rnd.nextInt(it.size)] }
                when (rnd.nextInt(if (lv >= 2) 4 else 2)) {
                    0 -> { val n = key.neighbour(1); TheoryQuestion(id, topic, lv, "Going clockwise round the circle of fifths, which key comes after ${key.name}? Play its tonic.", "A fifth above ${key.tonicName} is ${n.tonicName}: ${n.name} (${describe(n)}).", TheoryAnswer.Notes(setOf(n.tonic))) }
                    1 -> { val n = key.neighbour(-1); TheoryQuestion(id, topic, lv, "Going anticlockwise round the circle of fifths, which key comes after ${key.name}? Play its tonic.", "A fifth below ${key.tonicName} is ${n.tonicName}: ${n.name} (${describe(n)}).", TheoryAnswer.Notes(setOf(n.tonic))) }
                    2 -> { val r = key.relative(); TheoryQuestion(id, topic, lv, "What is the relative minor of ${key.name}? Play its tonic triad.", "The relative minor shares the key signature and starts a minor 3rd below: ${r.name}.", TheoryAnswer.Notes(RomanNumerals.diatonicTriad(r, 0).pitchClasses)) }
                    else -> { val d = RomanNumerals.chord("V", key); TheoryQuestion(id, topic, lv, "Play the dominant chord of ${key.name}.", "The dominant is built on the 5th degree: ${d.symbol(key)}.", TheoryAnswer.Notes(d.pitchClasses)) }
                }
            }
            TheoryTopic.SCALES -> {
                val key = keysUpTo(listOf(1, 3, 5, 6)[lv - 1], lv >= 2).let { it[rnd.nextInt(it.size)] }
                val type = if (key.isMajor) ScaleType.MAJOR else if (lv >= 3 && rnd.nextBoolean()) ScaleType.NATURAL_MINOR else ScaleType.HARMONIC_MINOR
                val pcs = key.scalePitchClasses(type).toList() + key.tonic
                val names = pcs.map { pcName(it, key) }
                TheoryQuestion(id, topic, lv, "Play the ${key.tonicName} ${type.label} scale, one octave ascending.",
                    "${key.tonicName} ${type.label}: ${names.joinToString(" ")}.", TheoryAnswer.Melody(pcs, ascending = true))
            }
            TheoryTopic.CHORD_BUILDING -> {
                val qualities = listOf(
                    listOf(ChordQuality.MAJOR, ChordQuality.MINOR),
                    listOf(ChordQuality.MAJOR, ChordQuality.MINOR, ChordQuality.DIMINISHED, ChordQuality.AUGMENTED),
                    listOf(ChordQuality.DOMINANT_7, ChordQuality.MAJOR_7, ChordQuality.MINOR_7),
                    listOf(ChordQuality.HALF_DIMINISHED_7, ChordQuality.DIMINISHED_7, ChordQuality.DOMINANT_7, ChordQuality.MINOR_7, ChordQuality.SUS4),
                )[lv - 1]
                val q = qualities[rnd.nextInt(qualities.size)]
                val key = keysUpTo(listOf(2, 4, 6, 6)[lv - 1], false).let { it[rnd.nextInt(it.size)] }
                val inversion = if (lv >= 2 && q.size == 3 && rnd.nextBoolean()) 1 + rnd.nextInt(2) else 0
                val chord = Chord(key.tonic, q).inverted(inversion)
                val invText = listOf("", " in first inversion", " in second inversion")[inversion]
                TheoryQuestion(
                    id, topic, lv, "Play ${key.tonicName}${q.suffix} (${key.tonicName} ${q.label})$invText.",
                    "${chord.symbol(key)} = ${chord.tones.joinToString(" ") { pcName(it, key) }}${if (inversion > 0) ", with ${pcName(chord.bass, key)} in the bass" else ""}.",
                    TheoryAnswer.Notes(chord.pitchClasses, if (inversion > 0) chord.bass else null),
                )
            }
            TheoryTopic.CADENCES -> {
                val minor = lv >= 3 && rnd.nextBoolean()
                val key = keysUpTo(listOf(1, 3, 4, 5)[lv - 1], minor).filter { it.isMajor != minor }.let { it[rnd.nextInt(it.size)] }
                val types = if (lv == 1) listOf("perfect", "plagal") else listOf("perfect", "plagal", "imperfect", "interrupted")
                val type = types[rnd.nextInt(types.size)]
                val i = if (key.isMajor) "I" else "i"
                val numerals = when (type) {
                    "perfect" -> listOf("V", i)
                    "plagal" -> listOf(if (key.isMajor) "IV" else "iv", i)
                    "imperfect" -> listOf(i, "V")
                    else -> listOf("V", if (key.isMajor) "vi" else "VI")
                }
                val chords = numerals.map { RomanNumerals.chord(it, key) }
                TheoryQuestion(
                    id, topic, lv, "Play a $type cadence in ${key.name} (${numerals.joinToString("–")}), with the root in the bass.",
                    "${type.replaceFirstChar { it.uppercase() }} cadence: ${chords.joinToString(" to ") { it.symbol(key) }}.",
                    TheoryAnswer.Sequence(chords.map { TheoryAnswer.Notes(it.pitchClasses, it.root) }),
                )
            }
            TheoryTopic.ROMAN_NUMERALS -> {
                val minor = lv >= 3 && rnd.nextBoolean()
                val key = keysUpTo(listOf(2, 4, 5, 6)[lv - 1], minor).filter { it.isMajor != minor }.let { it[rnd.nextInt(it.size)] }
                val numeral = when (lv) {
                    1 -> listOf("I", "IV", "V")[rnd.nextInt(3)].let { if (key.isMajor) it else if (it == "V") it else it.lowercase() }
                    2 -> (0..6).map { RomanNumerals.diatonicNumeral(key, it) }.let { it[rnd.nextInt(it.size)] } + listOf("", "6", "64")[rnd.nextInt(3)]
                    else -> listOf("V7", "ii7", "IV", "vi", "V65", "V43", "V42").let { if (key.isMajor) it else listOf("V7", "iv", "VI", "V65", "vii°7", "III") }.let { it[rnd.nextInt(it.size)] }
                }
                val chord = RomanNumerals.chord(numeral, key)
                TheoryQuestion(
                    id, topic, lv, "In ${key.name}, play the $numeral chord.",
                    "$numeral in ${key.name} is ${chord.symbol(key)}: ${chord.tones.joinToString(" ") { pcName(it, key) }}.",
                    TheoryAnswer.Notes(chord.pitchClasses, if (chord.inversion > 0) chord.bass else null),
                )
            }
        }
    }

    /** [count] distinct questions (by prompt) for a lesson or quiz. */
    fun questions(topic: TheoryTopic, level: Int, seed: Long, count: Int = 10): List<TheoryQuestion> {
        val out = LinkedHashMap<String, TheoryQuestion>()
        var s = seed * 1000
        var guard = 0
        while (out.size < count && guard++ < count * 20) {
            val q = question(topic, level, s++)
            out.putIfAbsent(q.prompt, q)
        }
        return out.values.toList()
    }

    fun generate(spec: ExerciseSpec): Score {
        val p = Params(spec)
        val topic = TheoryTopic.fromId(p.string("topic", TheoryTopic.INTERVALS.id))
        return question(topic, p.int("level", 1, 1..4), spec.seed).modelAnswer().copy(id = spec.id)
    }

    private fun describe(k: MusicKey): String = when {
        k.fifths == 0 -> "no sharps or flats"
        k.fifths > 0 -> "${k.fifths} sharp${if (k.fifths > 1) "s" else ""}"
        else -> "${-k.fifths} flat${if (k.fifths < -1) "s" else ""}"
    }
}

