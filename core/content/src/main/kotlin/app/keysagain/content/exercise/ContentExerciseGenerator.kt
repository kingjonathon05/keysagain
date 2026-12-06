package app.keysagain.content.exercise

import app.keysagain.content.score.ScoreBuilder
import app.keysagain.content.theory.MusicKey
import app.keysagain.content.theory.RomanNumerals
import app.keysagain.model.ExerciseGenerator
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Hand
import app.keysagain.model.Score
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Backing tracks for improvisation and lead-sheet practice: chord symbols plus a left-hand accompaniment
 * (played by the app); the right hand is left free.
 */
object BackingTracks {
    enum class Style(val numerals: List<String>, val label: String, val scaleHint: String) {
        BLUES(listOf("I7", "I7", "I7", "I7", "IV7", "IV7", "I7", "I7", "V7", "IV7", "I7", "V7"), "12-bar blues", "blues scale"),
        BALLAD(listOf("I", "vi", "IV", "V"), "ballad", "major pentatonic"),
        POP(listOf("I", "V", "vi", "IV"), "pop", "major pentatonic"),
        JAZZ(listOf("ii7", "V7", "Imaj7", "VI7"), "jazz ii–V–I", "major scale with chord tones"),
    }

    fun generate(spec: ExerciseSpec): Score {
        val p = Params(spec)
        val style = p.enum("style", Style.BLUES, Style.entries.toTypedArray())
        val key = p.key()
        val choruses = p.int("choruses", 2, 1..8)
        val b = ScoreBuilder(spec.id, "${style.label.replaceFirstChar { it.uppercase() }} in ${key.name} — backing (improvise with the ${key.tonicName} ${style.scaleHint})",
            key = key, bpm = p.double("bpm", if (style == Style.BALLAD) 72.0 else 96.0))
        val lh = b.voice(Hand.LEFT)
        val q = b.q
        var previous: IntArray? = null
        repeat(choruses) {
            for (numeral in style.numerals) {
                val chord = RomanNumerals.chord(numeral, key)
                val root = 36 + Math.floorMod(chord.root - 36, 12)
                b.chordSymbol(lh.tick, chord.symbol(key))
                when (style) {
                    Style.BLUES -> {
                        val fifth = root + 7; val sixth = root + 9; val seventh = root + 10
                        for (upper in intArrayOf(fifth, fifth, sixth, sixth, seventh, seventh, sixth, sixth)) lh.chord(intArrayOf(root, upper), q / 2)
                    }
                    Style.BALLAD -> {
                        val tones = intArrayOf(root, root + 7, root + 12 + Math.floorMod(chord.tones[1] - chord.root, 12), root + 7)
                        for (i in 0 until 8) lh.note(tones[i % 4], q / 2)
                    }
                    Style.POP -> {
                        lh.note(root, q); lh.note(root + 7, q); lh.note(root + 12, q); lh.note(root + 7, q)
                    }
                    Style.JAZZ -> {
                        val shell = intArrayOf(chord.tones[1], chord.tones.getOrElse(3) { chord.tones[2] })
                        val voiced = VoiceLeading.nearest(shell, previous ?: intArrayOf(53, 58), 50, 62)
                        previous = voiced
                        lh.chord(intArrayOf(root) + voiced, q + q / 2)
                        lh.chord(voiced, q / 2)
                        lh.rest(q * 2)
                    }
                }
            }
        }
        lh.note(36 + Math.floorMod(key.tonic - 36, 12), b.measureTicks)
        b.chordSymbol(lh.tick - b.measureTicks, RomanNumerals.chord(if (style == Style.BLUES) "I7" else if (key.isMajor) "I" else "i", key).symbol(key))
        return b.build()
    }
}

/**
 * The production [ExerciseGenerator]. Every generator is deterministic for a given spec (params + seed).
 *
 * | generator | params (defaults) |
 * | --- | --- |
 * | scale | key (C; "Am" or key=A&mode=minor for minor), mode (major/harmonic/natural/chromatic), octaves (2), hands (both), motion (parallel/contrary/thirds/sixths), rhythm (eighth), bpm (72), lowest/highest (36/96) |
 * | arpeggio | key, chord (triad/dominant_7/diminished_7), inversion (0), octaves (2), hands, rhythm (triplet), bpm (60) |
 * | chromatic | start (C), octaves (1), hands, motion (parallel/contrary), rhythm, bpm |
 * | fivefinger | key, pattern (updown/thirds/broken/repeated/legato_staccato), hands, repeats (2), circle (false), rhythm, bpm |
 * | hanon | number (1..3), key (C), octaves (2), hands, rhythm (sixteenth), bpm (60) |
 * | chord-inversions | key, quality (major/minor/dominant_7/...), hands, beats (2), bpm |
 * | chord-progression | key, progression (I-IV-V-I, I-vi-IV-V, I-V-vi-IV, ii-V-I, cadential, 12-bar-blues, any numerals), allKeys (false), voicing (close/shell/rootless), style (block/broken/alberti), beats (2), bpm |
 * | sightread | level (1..8), hands (auto/right/left/both), bars, key, time; seed picks the exercise |
 * | notereading | clef (treble/bass/grand), level (1..5), count (16); seed |
 * | rhythm | level (1..8), bars, hands (right/both), time; seed |
 * | ear-interval / ear-chord / ear-progression / ear-melody | level; seed (Score = the prompt) |
 * | theory | topic (see TheoryTopic ids), level (1..4); seed (Score = model answer) |
 * | backing | style (blues/ballad/pop/jazz), key, choruses (2), bpm |
 */
@Singleton
class ContentExerciseGenerator @Inject constructor() : ExerciseGenerator {
    override val generators: Set<String> = setOf(
        "scale", "arpeggio", "chromatic", "fivefinger", "hanon", "chord-inversions", "chord-progression",
        "sightread", "notereading", "rhythm", "ear-interval", "ear-chord", "ear-progression", "ear-melody", "theory", "backing",
    )

    override fun generate(spec: ExerciseSpec): Score = when (spec.generator) {
        "scale" -> ScaleExercises.generate(spec)
        "arpeggio" -> ArpeggioExercises.generate(spec)
        "chromatic" -> ChromaticExercises.generate(spec)
        "fivefinger" -> FiveFingerExercises.generate(spec)
        "hanon" -> HanonExercises.generate(spec)
        "chord-inversions" -> ChordDrills.inversions(spec)
        "chord-progression" -> ChordDrills.progression(spec)
        "sightread" -> SightReading.generate(spec)
        "notereading" -> NoteReading.generate(spec)
        "rhythm" -> RhythmExercises.generate(spec)
        "ear-interval", "ear-chord", "ear-progression", "ear-melody" -> EarTraining.generate(spec)
        "theory" -> TheoryBank.generate(spec)
        "backing" -> BackingTracks.generate(spec)
        else -> throw IllegalArgumentException("Unknown exercise generator '${spec.generator}'. Supported: $generators")
    }

    /** Convenience for content refs ("exercise:scale?key=D&seed=0"). */
    fun generate(ref: String): Score = generate(ExerciseRefs.parse(ref))

    companion object {
        /** All 24 keys, for "every key" drills. */
        val ALL_KEYS: List<MusicKey> get() = MusicKey.ALL24
    }
}
