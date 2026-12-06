package app.keysagain.content.exercise

import app.keysagain.content.score.ScoreBuilder
import app.keysagain.content.theory.Chord
import app.keysagain.content.theory.ChordQuality
import app.keysagain.content.theory.Interval
import app.keysagain.content.theory.MusicKey
import app.keysagain.content.theory.RomanNumerals
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Hand
import app.keysagain.model.Mode
import app.keysagain.model.Score
import kotlin.random.Random

enum class EarKind { INTERVAL, CHORD, PROGRESSION, MELODY }

/**
 * One ear-training item: the app plays [prompt], the player answers on the keys.
 * [answer] is what the player should play back: for intervals and melodies the exact notes (any octave
 * when [anyOctave]), for chords the chord tones (any voicing), for progressions the bass line.
 * [label] names the correct choice among [choices] for multiple-choice display.
 */
data class EarItem(
    val id: String,
    val kind: EarKind,
    val level: Int,
    val prompt: Score,
    val answer: List<IntArray>,
    val label: String,
    val choices: List<String>,
    val instruction: String,
    val anyOctave: Boolean = true,
) {
    /**
     * Checks a played answer, given as moments (each moment = notes struck together; single notes are size-1 arrays).
     * Melodic answers compare the sequence (transposition by octaves allowed when [anyOctave]); chord answers compare
     * pitch-class sets; progressions compare the bass of each moment.
     */
    fun isCorrect(played: List<IntArray>): Boolean = when (kind) {
        EarKind.CHORD -> {
            val all = played.flatMap { it.toList() }
            all.map { Math.floorMod(it, 12) }.toSet() == answer[0].map { Math.floorMod(it, 12) }.toSet()
        }
        EarKind.PROGRESSION -> played.size == answer.size && played.indices.all { i ->
            played[i].isNotEmpty() && Math.floorMod(played[i].min(), 12) == Math.floorMod(answer[i][0], 12)
        }
        else -> {
            val flat = played.flatMap { it.sorted() }
            val expected = answer.flatMap { it.sorted() }
            if (flat.size != expected.size) false
            else if (!anyOctave) flat == expected
            else {
                val shift = flat[0] - expected[0]
                shift % 12 == 0 && flat.indices.all { flat[it] - expected[it] == shift }
            }
        }
    }
}

/** Ear-training item generators, deterministic by seed. */
object EarTraining {
    private val INTERVAL_POOLS: List<List<Interval>> = listOf(
        listOf(Interval.MAJOR_2ND, Interval.MAJOR_3RD, Interval.PERFECT_5TH, Interval.OCTAVE),
        listOf(Interval.MAJOR_2ND, Interval.MINOR_3RD, Interval.MAJOR_3RD, Interval.PERFECT_4TH, Interval.PERFECT_5TH, Interval.OCTAVE),
        listOf(Interval.MINOR_2ND, Interval.MAJOR_2ND, Interval.MINOR_3RD, Interval.MAJOR_3RD, Interval.PERFECT_4TH, Interval.PERFECT_5TH, Interval.MAJOR_6TH, Interval.OCTAVE),
        Interval.entries.filter { it != Interval.UNISON && it != Interval.TRITONE },
        Interval.entries.filter { it != Interval.UNISON },
    )

    private val CHORD_POOLS: List<List<ChordQuality>> = listOf(
        listOf(ChordQuality.MAJOR, ChordQuality.MINOR),
        listOf(ChordQuality.MAJOR, ChordQuality.MINOR, ChordQuality.DIMINISHED, ChordQuality.AUGMENTED),
        listOf(ChordQuality.MAJOR, ChordQuality.MINOR, ChordQuality.DOMINANT_7, ChordQuality.MAJOR_7, ChordQuality.MINOR_7),
        listOf(ChordQuality.DOMINANT_7, ChordQuality.MAJOR_7, ChordQuality.MINOR_7, ChordQuality.HALF_DIMINISHED_7, ChordQuality.DIMINISHED_7, ChordQuality.SUS4),
        listOf(ChordQuality.MAJOR, ChordQuality.MINOR, ChordQuality.DIMINISHED, ChordQuality.AUGMENTED, ChordQuality.DOMINANT_7, ChordQuality.MAJOR_7, ChordQuality.MINOR_7),
    )

    private val PROGRESSION_POOLS: List<List<String>> = listOf(
        listOf("I-IV-V-I", "I-V-I-V", "I-IV-I-V"),
        listOf("I-IV-V-I", "I-vi-IV-V", "I-V-vi-IV", "I-ii-V-I"),
        listOf("I-vi-ii-V", "I-V-vi-IV", "I-IV-I64-V", "ii-V-I-vi", "I-iii-IV-V"),
        listOf("i-iv-V-i", "i-VI-III-VII", "i-VI-iv-V", "i-iv-VII-III"),
    )

    fun interval(level: Int, seed: Long, direction: String = "any"): EarItem {
        val lv = level.coerceIn(1, 5)
        val rnd = Random(seed * 17 + lv)
        val pool = INTERVAL_POOLS[lv - 1]
        val iv = pool[rnd.nextInt(pool.size)]
        val dir = when (direction) { "up", "down", "harmonic" -> direction; else -> listOf("up", "down", "harmonic")[rnd.nextInt(if (lv >= 3) 3 else 2)] }
        val low = 55 + rnd.nextInt(12)
        val (first, second) = when (dir) { "down" -> (low + iv.semitones) to low; else -> low to (low + iv.semitones) }
        val id = "ear-interval-$lv-$seed"
        val b = ScoreBuilder(id, "Interval", bpm = 80.0)
        val v = b.voice(Hand.RIGHT)
        if (dir == "harmonic") v.chord(intArrayOf(first, second), b.q * 2) else { v.note(first, b.q); v.note(second, b.q) }
        val label = "${iv.label.replaceFirstChar { it.uppercase() }}${if (dir == "harmonic") " (together)" else if (dir == "down") " down" else " up"}"
        return EarItem(
            id, EarKind.INTERVAL, lv, b.build(), if (dir == "harmonic") listOf(intArrayOf(first, second)) else listOf(intArrayOf(first), intArrayOf(second)),
            label, pool.map { it.label.replaceFirstChar { c -> c.uppercase() } }, "Listen, then play the two notes back and name the interval.",
            anyOctave = true,
        )
    }

    fun chord(level: Int, seed: Long): EarItem {
        val lv = level.coerceIn(1, 5)
        val rnd = Random(seed * 23 + lv)
        val pool = CHORD_POOLS[lv - 1]
        val q = pool[rnd.nextInt(pool.size)]
        val root = rnd.nextInt(12)
        val inversion = if (lv >= 5) rnd.nextInt(q.size.coerceAtMost(3)) else 0
        val chord = Chord(root, q).inverted(inversion)
        val voiced = chord.closeVoicing(55 + Math.floorMod(chord.bass - 55, 12))
        val id = "ear-chord-$lv-$seed"
        val b = ScoreBuilder(id, "Chord quality", bpm = 72.0)
        val v = b.voice(Hand.RIGHT)
        v.chord(voiced, b.q * 2)
        for (p in voiced) v.note(p, b.q / 2)
        val label = q.label.replaceFirstChar { it.uppercase() } + if (inversion > 0) listOf("", ", 1st inversion", ", 2nd inversion")[inversion] else ""
        return EarItem(id, EarKind.CHORD, lv, b.build(), listOf(voiced), label, pool.map { it.label.replaceFirstChar { c -> c.uppercase() } },
            "Listen, then play the chord back (any voicing) and name its quality.")
    }

    fun progression(level: Int, seed: Long, key: MusicKey? = null): EarItem {
        val lv = level.coerceIn(1, 4)
        val rnd = Random(seed * 29 + lv)
        val pool = PROGRESSION_POOLS[lv - 1]
        val name = pool[rnd.nextInt(pool.size)]
        val k = key ?: if (lv == 4) MusicKey.MINORS[rnd.nextInt(MusicKey.MINORS.size)].let { if (kotlin.math.abs(it.fifths) > 3) MusicKey.A_MINOR else it }
        else MusicKey.MAJORS.filter { kotlin.math.abs(it.fifths) <= 3 }.let { it[rnd.nextInt(it.size)] }
        val numerals = name.split('-')
        val id = "ear-progression-$lv-$seed"
        val b = ScoreBuilder(id, "Progression in ${k.name}", key = k, bpm = 72.0)
        val rh = b.voice(Hand.RIGHT)
        val lh = b.voice(Hand.LEFT)
        var prev: IntArray? = null
        val basses = ArrayList<IntArray>()
        for (n in numerals) {
            val chord = RomanNumerals.chord(n, k)
            val voiced = prev?.let { VoiceLeading.nearest(chord.tones, it) } ?: VoiceLeading.firstVoicing(chord.tones, 60)
            prev = voiced
            val bass = 43 + Math.floorMod(chord.bass - 43, 12)
            rh.chord(voiced, b.q * 2, null, ChordDrills.spellings(voiced, chord, k))
            lh.note(bass, b.q * 2)
            basses += intArrayOf(bass)
        }
        return EarItem(id, EarKind.PROGRESSION, lv, b.build(), basses, name, pool,
            "Listen to the progression, then play its bass line (one note per chord) and pick the numerals.")
    }

    fun melody(level: Int, seed: Long): EarItem {
        val lv = level.coerceIn(1, 5)
        val rnd = Random(seed * 37 + lv)
        val length = intArrayOf(3, 4, 5, 6, 8)[lv - 1]
        val key = if (lv <= 2) listOf(MusicKey.C_MAJOR, MusicKey(1, Mode.MAJOR), MusicKey(-1, Mode.MAJOR))[rnd.nextInt(3)]
        else MusicKey.ALL24.filter { kotlin.math.abs(it.fifths) <= 3 }.let { it[rnd.nextInt(it.size)] }
        val tonic = key.tonicAtOrAbove(60).let { if (it > 65) it - 12 else it }
        val maxLeap = intArrayOf(1, 2, 2, 4, 5)[lv - 1]
        val range = if (lv <= 2) 0..4 else -2..7
        val degrees = IntArray(length)
        degrees[0] = if (lv <= 2) 0 else listOf(0, 2, 4)[rnd.nextInt(3)]
        for (i in 1 until length) {
            var d: Int
            do {
                val step = 1 + rnd.nextInt(maxLeap)
                d = degrees[i - 1] + if (rnd.nextBoolean()) step else -step
            } while (d !in range)
            degrees[i] = d
        }
        val pitches = IntArray(length) { key.degreePitch(tonic, degrees[it]) }
        if (lv == 5 && length > 3) {
            val i = 1 + rnd.nextInt(length - 2)
            if (pitches[i + 1] - pitches[i] == 2) pitches[i] += 1
        }
        val id = "ear-melody-$lv-$seed"
        val b = ScoreBuilder(id, "Melodic dictation", key = key, bpm = 80.0)
        val v = b.voice(Hand.RIGHT)
        val rhythmic = lv >= 3
        for ((i, p) in pitches.withIndex()) {
            val d = if (rhythmic && i < length - 1 && rnd.nextInt(3) == 0) b.q / 2 else b.q
            v.note(p, if (i == length - 1) b.q * 2 else d)
        }
        return EarItem(id, EarKind.MELODY, lv, b.build(), pitches.map { intArrayOf(it) }, "Melody (${length} notes)", emptyList(),
            "Listen, then play the melody back. It starts on ${key.spell(pitches[0]).dropLast(1)}.", anyOctave = true)
    }

    /** ExerciseGenerator entry points: the Score is the prompt. */
    fun generate(spec: ExerciseSpec): Score {
        val p = Params(spec)
        return when (spec.generator) {
            "ear-interval" -> interval(p.int("level", 1, 1..5), spec.seed, p.string("direction", "any"))
            "ear-chord" -> chord(p.int("level", 1, 1..5), spec.seed)
            "ear-progression" -> progression(p.int("level", 1, 1..4), spec.seed, spec.params["key"]?.let { p.key() })
            else -> melody(p.int("level", 1, 1..5), spec.seed)
        }.prompt.copy(id = spec.id)
    }
}
