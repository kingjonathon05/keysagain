package app.keysagain.content.plan

import app.keysagain.content.curriculum.ContentCurriculum
import app.keysagain.content.curriculum.ContentRef
import app.keysagain.content.curriculum.ContentRef.Companion.exercise
import app.keysagain.content.exercise.TheoryTopic
import app.keysagain.content.library.BuiltInPieces
import app.keysagain.content.theory.MusicKey
import app.keysagain.model.CoachSource
import app.keysagain.model.DailyPlan
import app.keysagain.model.LessonType
import app.keysagain.model.PlanBlock
import app.keysagain.model.PlanBlockKind
import app.keysagain.model.ReviewItem
import app.keysagain.model.SkillAxis
import app.keysagain.model.Stage
import app.keysagain.model.UserProfile
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.floor

data class PlannerInput(
    val epochDay: Long,
    val profile: UserProfile,
    /** The lesson the user is on (from the path), if any. */
    val currentLessonId: String? = null,
    /** The repertoire piece the user is working on, if any. */
    val currentPieceId: String? = null,
    /** Spaced-repetition items due today, any order. */
    val dueReviews: List<ReviewItem> = emptyList(),
    val completedLessonIds: Set<String> = emptySet(),
)

/**
 * Local-rules daily session template (the coach's offline fallback). The default 15 minutes is
 * warm-up 2, technique 3, reading 3, piece 5, review 2. Other lengths scale those blocks proportionally;
 * from 25 minutes an ear or theory block is added (alternating days), from 40 minutes both.
 *
 * Block refs are content refs: `exercise:...` specs, `theory:...` banks, plain piece ids, or review item ids.
 */
@Singleton
class DailySessionPlanner @Inject constructor(private val curriculum: ContentCurriculum) {

    fun plan(input: PlannerInput): DailyPlan {
        val total = input.profile.dailyMinutes.coerceIn(MIN_MINUTES, MAX_MINUTES)
        val day = input.epochDay
        val stage = input.profile.stage
        val kinds = blockKinds(total, day)
        val minutes = distribute(total, kinds.map { WEIGHTS.getValue(it) })
        val (techTitle, techRef, techKey) = technique(stage, day)
        val blocks = kinds.mapIndexed { i, kind ->
            val m = minutes[i]
            when (kind) {
                PlanBlockKind.WARM_UP -> warmUp(stage, techKey, m)
                PlanBlockKind.TECHNIQUE -> PlanBlock(kind, m, techTitle, techRef)
                PlanBlockKind.READING -> reading(input, m)
                PlanBlockKind.PIECE -> piece(input, m)
                PlanBlockKind.REVIEW -> review(input, m)
                PlanBlockKind.EAR -> ear(stage, day, m)
                PlanBlockKind.THEORY -> theory(stage, day, m)
                PlanBlockKind.FREE -> PlanBlock(kind, m, "Free play: anything you like")
            }
        }
        val note = "Local plan for ${stage.name.lowercase().replaceFirstChar { it.uppercase() }}: $total minutes, built offline from your path."
        return DailyPlan(day, blocks, note, CoachSource.LOCAL_RULES)
    }

    private fun blockKinds(total: Int, day: Long): List<PlanBlockKind> {
        val kinds = mutableListOf(PlanBlockKind.WARM_UP, PlanBlockKind.TECHNIQUE, PlanBlockKind.READING, PlanBlockKind.PIECE)
        when {
            total >= 40 -> { kinds += PlanBlockKind.EAR; kinds += PlanBlockKind.THEORY }
            total >= 25 -> kinds += if (day % 2 == 0L) PlanBlockKind.EAR else PlanBlockKind.THEORY
        }
        kinds += PlanBlockKind.REVIEW
        return kinds
    }

    private fun warmUp(stage: Stage, key: MusicKey, m: Int): PlanBlock = if (stage == Stage.REAWAKEN || stage == Stage.REBUILD) {
        val k = if (key.isMajor) key else key.relative()
        PlanBlock(PlanBlockKind.WARM_UP, m, "Warm-up: five-finger patterns in ${k.name}", exercise("fivefinger", "key" to k.code, "pattern" to if (stage == Stage.REAWAKEN) "updown" else "thirds", "hands" to "both"))
    } else {
        PlanBlock(PlanBlockKind.WARM_UP, m, "Warm-up: ${key.name} scale, one octave, slow", exercise("scale", "key" to key.code, "octaves" to 1, "hands" to "both", "rhythm" to "quarter", "bpm" to 60))
    }

    /** Today's technique item: rotates through the stage's keys and drills. Returns (title, ref, key). */
    internal fun technique(stage: Stage, day: Long): Triple<String, String, MusicKey> {
        val d = Math.floorMod(day, 1_000_000L).toInt()
        return when (stage) {
            Stage.REAWAKEN -> {
                val keys = listOf("C", "G", "F").map { MusicKey.parse(it) }
                val k = keys[d % keys.size]
                when (d / keys.size % 3) {
                    0 -> Triple("${k.name} scale, right hand then left", exercise("scale", "key" to k.code, "octaves" to 1, "hands" to "right", "rhythm" to "quarter", "bpm" to 60), k)
                    1 -> Triple("${k.name} scale, hands together", exercise("scale", "key" to k.code, "octaves" to 1, "hands" to "both", "rhythm" to "quarter", "bpm" to 60), k)
                    else -> Triple("${k.tonicName} major triad and inversions", exercise("chord-inversions", "key" to k.code, "hands" to "right"), k)
                }
            }
            Stage.REBUILD -> {
                val keys = MusicKey.CIRCLE_MAJORS + listOf("Am", "Em", "Dm", "Gm", "Cm", "Bm", "F#m").map { MusicKey.parse(it) }
                val k = keys[d % keys.size]
                when (d / keys.size % 3) {
                    0 -> Triple("${k.name} scale, two octaves hands together", exercise("scale", "key" to k.code, "octaves" to 2, "hands" to "both", "bpm" to 72), k)
                    1 -> Triple("${k.tonicName} chord inversions", exercise("chord-inversions", "key" to k.code, "hands" to "both"), k)
                    else -> Triple("I–IV–V–I in ${k.name}", exercise("chord-progression", "key" to k.code, "progression" to if (k.isMajor) "I-IV-V-I" else "i-iv-V-i"), k)
                }
            }
            Stage.RECLAIM -> {
                val k = MusicKey.ALL24[d % 24]
                when (d / 24 % 4) {
                    0 -> Triple("${k.name} arpeggio, two octaves", exercise("arpeggio", "key" to k.code, "octaves" to 2, "hands" to "both"), k)
                    1 -> Triple("${k.name} scale a 10th apart", exercise("scale", "key" to k.code, "octaves" to 2, "hands" to "both", "motion" to "thirds", "bpm" to 76), k)
                    2 -> Triple("${k.name} scale in contrary motion", exercise("scale", "key" to k.code, "octaves" to 2, "hands" to "both", "motion" to "contrary", "bpm" to 76), k)
                    else -> Triple("Hanon No. ${1 + d % 3} in ${MusicKey.MAJORS[d % 12].name}", exercise("hanon", "number" to 1 + d % 3, "key" to MusicKey.MAJORS[d % 12].code, "hands" to "both"), MusicKey.MAJORS[d % 12])
                }
            }
            Stage.BEYOND -> {
                val k = MusicKey.ALL24[(d * 5) % 24]
                when (d % 4) {
                    0 -> Triple("${k.name} scale, three octaves in sixteenths", exercise("scale", "key" to k.code, "octaves" to 3, "hands" to "both", "rhythm" to "sixteenth", "bpm" to 80), k)
                    1 -> Triple("${k.name} arpeggio with inversions", exercise("arpeggio", "key" to k.code, "inversion" to d % 3, "octaves" to 2, "hands" to "both", "rhythm" to "sixteenth"), k)
                    2 -> Triple("Dominant 7th arpeggio in ${k.name}", exercise("arpeggio", "key" to k.code, "chord" to "dominant_7", "octaves" to 2, "hands" to "both", "rhythm" to "sixteenth"), k)
                    else -> {
                        val major = if (k.isMajor) k else k.relative()
                        Triple("ii–V–I shell voicings from ${major.name}", exercise("chord-progression", "key" to major.code, "progression" to "ii-V-I", "voicing" to "shell", "allKeys" to true, "beats" to 4), major)
                    }
                }
            }
        }
    }

    private fun readingLevel(profile: UserProfile): Int {
        val t = profile.skills[SkillAxis.TREBLE_READING]
        val b = profile.skills[SkillAxis.BASS_READING]
        if (t != null || b != null) {
            val s = minOf(t ?: b!!, b ?: t!!)
            return (1 + floor(s / 100.0 * 8)).toInt().coerceIn(1, 8)
        }
        return when (profile.stage) { Stage.REAWAKEN -> 1; Stage.REBUILD -> 3; Stage.RECLAIM -> 5; Stage.BEYOND -> 7 }
    }

    private fun reading(input: PlannerInput, m: Int): PlanBlock {
        val level = readingLevel(input.profile)
        // Every third day is a note-reading speed drill; otherwise a fresh sight-reading exercise (seeded by the day).
        return if (input.epochDay % 3 == 2L) {
            PlanBlock(PlanBlockKind.READING, m, "Note-reading speed drill (both clefs)", exercise("notereading", "clef" to "grand", "level" to ((level + 1) / 2).coerceIn(1, 5), "count" to 32, "seed" to input.epochDay))
        } else {
            PlanBlock(PlanBlockKind.READING, m, "Fresh sight-reading, level $level", exercise("sightread", "level" to level, "seed" to input.epochDay))
        }
    }

    private fun piece(input: PlannerInput, m: Int): PlanBlock {
        val stage = input.profile.stage
        val fromLesson = input.currentLessonId?.let { curriculum.lesson(it) }?.let { l ->
            (curriculum.contentRef(l) as? ContentRef.PieceRef)?.pieceId
        }
        val nextPieceLesson = curriculum.lessonsOfType(stage, LessonType.PIECE).firstOrNull { it.id !in input.completedLessonIds }
        val pieceId = input.currentPieceId ?: fromLesson
            ?: (nextPieceLesson?.let { curriculum.contentRef(it) } as? ContentRef.PieceRef)?.pieceId
            ?: BuiltInPieces.forStage(stage).first().id
        val title = BuiltInPieces.get(pieceId)?.piece?.title ?: "your current piece"
        return PlanBlock(PlanBlockKind.PIECE, m, "Piece: $title — loop the weakest bars", pieceId)
    }

    private fun review(input: PlannerInput, m: Int): PlanBlock {
        val due = input.dueReviews.minByOrNull { it.dueEpochDay }
        if (due != null) return PlanBlock(PlanBlockKind.REVIEW, m, "Review: ${due.title}", due.id)
        // Nothing due: keep an earlier piece fresh, rotating by day.
        val earlier = BuiltInPieces.all.filter { it.stage.ordinal < input.profile.stage.ordinal }
        if (earlier.isNotEmpty()) {
            val p = earlier[Math.floorMod(input.epochDay, earlier.size.toLong()).toInt()]
            return PlanBlock(PlanBlockKind.REVIEW, m, "Review: ${p.piece.title} (keep it fresh)", p.id)
        }
        return PlanBlock(PlanBlockKind.REVIEW, m, "Review: interval echoes", exercise("ear-interval", "level" to 1, "seed" to input.epochDay))
    }

    private fun ear(stage: Stage, day: Long, m: Int): PlanBlock {
        val (gen, level) = when (stage) {
            Stage.REAWAKEN -> (if (day % 4 < 2) "ear-interval" else "ear-chord") to 1
            Stage.REBUILD -> listOf("ear-interval" to 2, "ear-chord" to 2, "ear-progression" to 1)[Math.floorMod(day, 3L).toInt()]
            Stage.RECLAIM -> listOf("ear-interval" to 3, "ear-melody" to 3, "ear-progression" to 2)[Math.floorMod(day, 3L).toInt()]
            Stage.BEYOND -> listOf("ear-chord" to 4, "ear-melody" to 4, "ear-progression" to 3)[Math.floorMod(day, 3L).toInt()]
        }
        val label = mapOf("ear-interval" to "intervals", "ear-chord" to "chord qualities", "ear-progression" to "progressions", "ear-melody" to "melodic dictation").getValue(gen)
        return PlanBlock(PlanBlockKind.EAR, m, "Ear training: $label", exercise(gen, "level" to level, "seed" to day))
    }

    private fun theory(stage: Stage, day: Long, m: Int): PlanBlock {
        val topics = when (stage) {
            Stage.REAWAKEN -> listOf(TheoryTopic.NOTE_NAMES to 1, TheoryTopic.KEY_SIGNATURES to 1, TheoryTopic.INTERVALS to 1)
            Stage.REBUILD -> listOf(TheoryTopic.CIRCLE_OF_FIFTHS to 1, TheoryTopic.CHORD_BUILDING to 1, TheoryTopic.ROMAN_NUMERALS to 1, TheoryTopic.CADENCES to 1, TheoryTopic.SCALES to 2)
            Stage.RECLAIM -> listOf(TheoryTopic.CHORD_BUILDING to 3, TheoryTopic.ROMAN_NUMERALS to 2, TheoryTopic.CADENCES to 2, TheoryTopic.KEY_SIGNATURES to 3, TheoryTopic.INTERVALS to 3)
            Stage.BEYOND -> listOf(TheoryTopic.ROMAN_NUMERALS to 3, TheoryTopic.CHORD_BUILDING to 4, TheoryTopic.INTERVALS to 4, TheoryTopic.KEY_SIGNATURES to 4)
        }
        val (topic, level) = topics[Math.floorMod(day, topics.size.toLong()).toInt()]
        return PlanBlock(PlanBlockKind.THEORY, m, "Theory on the keys: ${topic.title.lowercase()}", ContentRef.theory(topic, level))
    }

    companion object {
        const val MIN_MINUTES = 5
        const val MAX_MINUTES = 180
        private val WEIGHTS = mapOf(
            PlanBlockKind.WARM_UP to 2.0, PlanBlockKind.TECHNIQUE to 3.0, PlanBlockKind.READING to 3.0, PlanBlockKind.PIECE to 5.0,
            PlanBlockKind.REVIEW to 2.0, PlanBlockKind.EAR to 2.0, PlanBlockKind.THEORY to 2.0, PlanBlockKind.FREE to 2.0,
        )

        /** Splits [total] minutes over [weights] proportionally (largest remainder); every block gets at least 1 minute. */
        fun distribute(total: Int, weights: List<Double>): IntArray {
            val n = weights.size
            require(total >= n) { "Need at least one minute per block" }
            val sum = weights.sum()
            val exact = weights.map { it / sum * total }
            val out = IntArray(n) { maxOf(1, floor(exact[it] + 1e-9).toInt()) }
            var diff = total - out.sum()
            val byRemainder = exact.indices.sortedByDescending { exact[it] - floor(exact[it] + 1e-9) }
            var i = 0
            while (diff > 0) { out[byRemainder[i % n]]++; diff--; i++ }
            while (diff < 0) {
                val j = out.indices.filter { out[it] > 1 }.maxBy { out[it] }
                out[j]--; diff++
            }
            return out
        }
    }
}
