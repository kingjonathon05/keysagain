package app.keysagain.content.placement

import app.keysagain.content.exercise.ArpeggioExercises
import app.keysagain.content.exercise.EarItem
import app.keysagain.content.exercise.EarTraining
import app.keysagain.content.exercise.ExerciseRefs
import app.keysagain.content.exercise.FiveFingerExercises
import app.keysagain.content.exercise.RhythmExercises
import app.keysagain.content.exercise.ScaleExercises
import app.keysagain.content.exercise.SightReading
import app.keysagain.content.exercise.TheoryAnswer
import app.keysagain.content.exercise.TheoryBank
import app.keysagain.content.exercise.TheoryQuestion
import app.keysagain.content.exercise.TheoryTopic
import app.keysagain.model.NoteEvent
import app.keysagain.model.Score
import app.keysagain.model.SkillAxis
import kotlin.math.abs

enum class PlacementDomain(val title: String, val axis: SkillAxis) {
    TREBLE_READING("Treble reading", SkillAxis.TREBLE_READING),
    BASS_READING("Bass reading", SkillAxis.BASS_READING),
    RHYTHM("Rhythm", SkillAxis.RHYTHM),
    SCALES("Scales", SkillAxis.TECHNIQUE),
    CHORDS("Chords", SkillAxis.HARMONY),
    EAR("Ear", SkillAxis.EAR),
}

enum class ItemMode {
    /** Read and play [PlacementItem.score] (it is shown, not played to the user first). */
    PLAY_SCORE,
    /** The app plays [PlacementItem.score]; the user plays it back. */
    LISTEN_THEN_PLAY,
    /** Read [PlacementItem.prompt] and answer on the keys; [PlacementItem.score] is the model answer, shown afterwards. */
    ANSWER_ON_KEYS,
}

/** Outcome of one item. [accuracy] and [timing] are 0..1. */
data class PlacementItemResult(val accuracy: Double, val timing: Double = 1.0, val passed: Boolean? = null) {
    fun isPass(domain: PlacementDomain): Boolean = passed ?: (accuracy >= 0.8 && (domain != PlacementDomain.RHYTHM || timing >= 0.6) && timing >= 0.4)
}

/** One placement item at a difficulty [level] 1..10. */
class PlacementItem internal constructor(
    val id: String,
    val domain: PlacementDomain,
    val level: Int,
    val prompt: String,
    val mode: ItemMode,
    val score: Score,
    val estimatedSeconds: Int,
    /** For chord items: what counts as a right answer. */
    val theory: TheoryQuestion? = null,
    /** For ear items. */
    val ear: EarItem? = null,
) {
    /**
     * Offline judge used when the scoring engine is not involved: compares played notes with the item.
     * Score items match moments (pitch sets) in order and compare inter-onset timing; chord and ear items use
     * their own answer checks.
     */
    fun judge(played: List<NoteEvent>): PlacementItemResult {
        val moments = TheoryAnswer.momentsFrom(played)
        theory?.let { return PlacementItemResult(if (it.check(moments)) 1.0 else 0.0) }
        ear?.let { return PlacementItemResult(if (it.isCorrect(moments)) 1.0 else 0.0) }
        return PlacementJudge.judgeScore(score, played)
    }
}

/** The adaptive test's item bank: deterministic items per (domain, level, variant), generated on demand. */
object PlacementItemBank {
    const val MAX_LEVEL = 10

    fun item(domain: PlacementDomain, level: Int, variant: Int = 0): PlacementItem {
        val lv = level.coerceIn(1, MAX_LEVEL)
        val seed = 50_000L + lv * 100 + variant
        val id = "placement-${domain.name.lowercase()}-$lv-$variant"
        return when (domain) {
            PlacementDomain.TREBLE_READING, PlacementDomain.BASS_READING -> {
                val srLevel = intArrayOf(1, 1, 2, 3, 4, 5, 6, 7, 8, 8)[lv - 1]
                val bars = if (lv <= 2) 2 else 4
                val hand = if (domain == PlacementDomain.TREBLE_READING) "right" else "left"
                val bpm = if (lv == 10) "112" else null
                val spec = ExerciseRefs.spec("sightread", listOfNotNull("level" to srLevel.toString(), "bars" to bars.toString(), "hands" to hand).toMap() + (bpm?.let { mapOf("bpm" to it) } ?: emptyMap()), seed)
                val score = SightReading.generate(spec)
                scoreItem(id, domain, lv, "Play this ${if (hand == "right") "treble" else "bass"}-clef passage at sight.", score, prep = 10)
            }
            PlacementDomain.RHYTHM -> {
                val rl = intArrayOf(1, 2, 3, 4, 5, 5, 6, 7, 8, 8)[lv - 1]
                val spec = ExerciseRefs.spec("rhythm", mapOf("level" to "$rl", "bars" to "2", "hands" to if (lv >= 9) "both" else "right"), seed)
                scoreItem(id, domain, lv, "Play this rhythm on the notes shown, with the count-in.", RhythmExercises.generate(spec), prep = 6)
            }
            PlacementDomain.SCALES -> {
                val (prompt, spec) = when (lv) {
                    1 -> "C five-finger position, right hand" to ExerciseRefs.spec("fivefinger", mapOf("key" to "C", "hands" to "right", "repeats" to "1", "bpm" to "72"))
                    2 -> "C major scale, right hand, one octave" to ExerciseRefs.spec("scale", mapOf("key" to "C", "octaves" to "1", "hands" to "right", "rhythm" to "quarter", "bpm" to "66"))
                    3 -> "G major scale, hands together, one octave" to ExerciseRefs.spec("scale", mapOf("key" to "G", "octaves" to "1", "hands" to "both", "rhythm" to "quarter", "bpm" to "66"))
                    4 -> "D major scale, hands together, two octaves" to ExerciseRefs.spec("scale", mapOf("key" to "D", "octaves" to "2", "hands" to "both", "rhythm" to "eighth", "bpm" to "66"))
                    5 -> "A harmonic minor, hands together, two octaves" to ExerciseRefs.spec("scale", mapOf("key" to "Am", "octaves" to "2", "hands" to "both", "rhythm" to "eighth", "bpm" to "72"))
                    6 -> "E flat major, hands together, two octaves" to ExerciseRefs.spec("scale", mapOf("key" to "Eb", "octaves" to "2", "hands" to "both", "rhythm" to "eighth", "bpm" to "84"))
                    7 -> "G major arpeggio, hands together, two octaves" to ExerciseRefs.spec("arpeggio", mapOf("key" to "G", "octaves" to "2", "hands" to "both", "bpm" to "66"))
                    8 -> "B major scale, hands together, sixteenths" to ExerciseRefs.spec("scale", mapOf("key" to "B", "octaves" to "2", "hands" to "both", "rhythm" to "sixteenth", "bpm" to "72"))
                    9 -> "F sharp harmonic minor, contrary motion, sixteenths" to ExerciseRefs.spec("scale", mapOf("key" to "F#m", "octaves" to "2", "hands" to "both", "motion" to "contrary", "rhythm" to "sixteenth", "bpm" to "84"))
                    else -> "D flat major a 10th apart, sixteenths" to ExerciseRefs.spec("scale", mapOf("key" to "Db", "octaves" to "2", "hands" to "both", "motion" to "thirds", "rhythm" to "sixteenth", "bpm" to "96"))
                }
                val score = when (spec.generator) {
                    "fivefinger" -> FiveFingerExercises.generate(spec)
                    "arpeggio" -> ArpeggioExercises.generate(spec)
                    else -> ScaleExercises.generate(spec)
                }.copy(id = id)
                scoreItem(id, domain, lv, "Play: $prompt.", score, prep = 5)
            }
            PlacementDomain.CHORDS -> {
                val (topic, tl) = when (lv) {
                    1, 2 -> TheoryTopic.CHORD_BUILDING to 1
                    3 -> TheoryTopic.CHORD_BUILDING to 2
                    4 -> TheoryTopic.ROMAN_NUMERALS to 1
                    5 -> TheoryTopic.CADENCES to 1
                    6 -> TheoryTopic.CHORD_BUILDING to 3
                    7 -> TheoryTopic.ROMAN_NUMERALS to 2
                    8 -> TheoryTopic.CADENCES to 2
                    9 -> TheoryTopic.CHORD_BUILDING to 4
                    else -> TheoryTopic.ROMAN_NUMERALS to 3
                }
                // Level 1 favours the white-key keys so it is a genuine first step.
                var q = TheoryBank.question(topic, tl, seed)
                if (lv == 1) { var s = seed; while (q.prompt.contains('#') || q.prompt.contains("b ") || q.prompt.contains("b (")) q = TheoryBank.question(topic, tl, ++s * 7) }
                PlacementItem(id, domain, lv, q.prompt, ItemMode.ANSWER_ON_KEYS, q.modelAnswer().copy(id = id), 15 + lv, theory = q)
            }
            PlacementDomain.EAR -> {
                val e = when (lv) {
                    1 -> EarTraining.interval(1, seed)
                    2 -> EarTraining.chord(1, seed)
                    3 -> EarTraining.melody(1, seed)
                    4 -> EarTraining.interval(2, seed)
                    5 -> EarTraining.melody(2, seed)
                    6 -> EarTraining.chord(2, seed)
                    7 -> EarTraining.interval(4, seed)
                    8 -> EarTraining.progression(1, seed)
                    9 -> EarTraining.melody(4, seed)
                    else -> EarTraining.chord(4, seed)
                }
                val seconds = (e.prompt.tempoMap.tickToMs(e.prompt.endTick) / 1000.0 * 2 + 8).toInt()
                PlacementItem(id, domain, lv, e.instruction, ItemMode.LISTEN_THEN_PLAY, e.prompt.copy(id = id), seconds, ear = e)
            }
        }
    }

    private fun scoreItem(id: String, domain: PlacementDomain, level: Int, prompt: String, score: Score, prep: Int): PlacementItem {
        val seconds = (score.tempoMap.tickToMs(score.endTick) / 1000.0 + prep).toInt()
        return PlacementItem(id, domain, level, prompt, ItemMode.PLAY_SCORE, score.copy(id = id), seconds)
    }
}

/** Score-free fallback judge: in-order moment matching plus tempo-normalised timing. */
object PlacementJudge {
    fun judgeScore(score: Score, played: List<NoteEvent>, windowMs: Double = 60.0): PlacementItemResult {
        val expected = score.notes.filter { !it.tiedFromPrevious }.groupBy { it.startTick }.toSortedMap()
        val expTicks = expected.keys.toLongArray()
        val expSets = expected.values.map { notes -> notes.map { it.pitch }.toSet() }
        val moments = TheoryAnswer.momentsFrom(played, windowMs)
        val ons = played.filterIsInstance<NoteEvent.NoteOn>().sortedBy { it.timeNanos }
        if (expSets.isEmpty()) return PlacementItemResult(1.0)
        if (moments.isEmpty()) return PlacementItemResult(0.0, 0.0)
        // Moment start times, aligned with [moments].
        val times = ArrayList<Long>()
        run {
            var groupStart = Long.MIN_VALUE
            for (e in ons) if (groupStart == Long.MIN_VALUE || (e.timeNanos - groupStart) / 1e6 > windowMs) { groupStart = e.timeNanos; times += e.timeNanos }
        }
        // LCS between expected sets and played moments (a moment matches when it has the same pitches).
        val n = expSets.size
        val m = moments.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in 1..n) for (j in 1..m) {
            dp[i][j] = if (moments[j - 1].toSet() == expSets[i - 1]) dp[i - 1][j - 1] + 1 else maxOf(dp[i - 1][j], dp[i][j - 1])
        }
        val pairs = ArrayList<Pair<Int, Int>>()
        var i = n; var j = m
        while (i > 0 && j > 0) {
            when {
                moments[j - 1].toSet() == expSets[i - 1] && dp[i][j] == dp[i - 1][j - 1] + 1 -> { pairs += (i - 1) to (j - 1); i--; j-- }
                dp[i - 1][j] >= dp[i][j - 1] -> i--
                else -> j--
            }
        }
        pairs.reverse()
        val extra = (m - pairs.size).coerceAtLeast(0)
        val accuracy = ((pairs.size - 0.5 * extra) / n).coerceIn(0.0, 1.0)
        if (pairs.size < 3) return PlacementItemResult(accuracy, if (pairs.size == n) 1.0 else 0.5)
        // Timing: fit the player's tempo (median ratio of inter-onset intervals), then measure relative deviations.
        val map = score.tempoMap
        val ratios = ArrayList<Double>()
        val expIoi = ArrayList<Double>()
        val playIoi = ArrayList<Double>()
        for (k in 1 until pairs.size) {
            val e = map.tickToMs(expTicks[pairs[k].first]) - map.tickToMs(expTicks[pairs[k - 1].first])
            val p = (times.getOrElse(pairs[k].second) { 0L } - times.getOrElse(pairs[k - 1].second) { 0L }) / 1e6
            if (e > 0 && p > 0) { ratios += p / e; expIoi += e; playIoi += p }
        }
        if (ratios.isEmpty()) return PlacementItemResult(accuracy)
        val r = ratios.sorted()[ratios.size / 2]
        val dev = expIoi.indices.map { abs(playIoi[it] - expIoi[it] * r) / (expIoi[it] * r) }.average()
        val tempoPenalty = if (r > 1.6) 0.2 else 0.0 // much slower than asked
        val timing = (1.0 - dev * 2 - tempoPenalty).coerceIn(0.0, 1.0)
        return PlacementItemResult(accuracy, timing)
    }
}
