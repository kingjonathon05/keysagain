package app.keysagain.content.curriculum

import app.keysagain.content.curriculum.ContentRef.Companion.exercise
import app.keysagain.content.curriculum.ContentRef.Companion.piece
import app.keysagain.content.curriculum.ContentRef.Companion.theory
import app.keysagain.content.exercise.TheoryTopic
import app.keysagain.model.Curriculum
import app.keysagain.model.Lesson
import app.keysagain.model.LessonType
import app.keysagain.model.SkillAxis
import app.keysagain.model.Stage
import javax.inject.Inject
import javax.inject.Singleton

enum class GateItemKind { PIECE, TECHNIQUE, SIGHT_READING, THEORY, EAR }

/** One requirement of a gate test: play [ref] and score at least [minScore] (0..100). */
data class GateRequirement(val kind: GateItemKind, val ref: String, val minScore: Double, val description: String)

data class GateSpec(val stage: Stage, val title: String, val requirements: List<GateRequirement>) {
    /** [scores] maps requirement refs to the best score achieved (0..100). Missing refs count as not attempted. */
    fun evaluate(scores: Map<String, Double>): GateOutcome {
        val failing = requirements.filter { (scores[it.ref] ?: -1.0) < it.minScore }
        return GateOutcome(failing.isEmpty(), failing, requirements.size - failing.size)
    }
}

data class GateOutcome(val passed: Boolean, val failing: List<GateRequirement>, val passedCount: Int)

/** The gate tests at the end of each stage. */
object GateSpecs {
    val all: Map<Stage, GateSpec> = mapOf(
        Stage.REAWAKEN to GateSpec(
            Stage.REAWAKEN, "Reawaken gate",
            listOf(
                GateRequirement(GateItemKind.PIECE, piece("ode-to-joy"), 80.0, "Ode to Joy, hands together, at 100 bpm"),
                GateRequirement(GateItemKind.TECHNIQUE, exercise("scale", "key" to "C", "octaves" to 1, "hands" to "both", "rhythm" to "quarter", "bpm" to 72), 80.0, "C major scale, one octave, hands together"),
                GateRequirement(GateItemKind.SIGHT_READING, exercise("sightread", "level" to 2, "seed" to 1001), 70.0, "Unseen sight-reading, level 2"),
                GateRequirement(GateItemKind.THEORY, theory(TheoryTopic.KEY_SIGNATURES, 1), 80.0, "Key signatures (one sharp / one flat)"),
                GateRequirement(GateItemKind.EAR, exercise("ear-interval", "level" to 1, "seed" to 1001), 70.0, "Interval echoes, level 1"),
            ),
        ),
        Stage.REBUILD to GateSpec(
            Stage.REBUILD, "Rebuild gate",
            listOf(
                GateRequirement(GateItemKind.PIECE, piece("minuet-in-g"), 80.0, "Minuet in G at 100 bpm or faster"),
                GateRequirement(GateItemKind.TECHNIQUE, exercise("scale", "key" to "Am", "mode" to "harmonic", "octaves" to 2, "hands" to "both", "bpm" to 80), 80.0, "A harmonic minor, two octaves, hands together"),
                GateRequirement(GateItemKind.TECHNIQUE, exercise("chord-progression", "key" to "C", "progression" to "I-IV-V-I", "allKeys" to true), 80.0, "I–IV–V–I round the circle of fifths"),
                GateRequirement(GateItemKind.SIGHT_READING, exercise("sightread", "level" to 4, "seed" to 2001), 70.0, "Unseen sight-reading, level 4"),
                GateRequirement(GateItemKind.THEORY, theory(TheoryTopic.CADENCES, 1), 80.0, "Perfect and plagal cadences"),
                GateRequirement(GateItemKind.EAR, exercise("ear-chord", "level" to 2, "seed" to 2001), 70.0, "Chord qualities by ear"),
            ),
        ),
        Stage.RECLAIM to GateSpec(
            Stage.RECLAIM, "Reclaim gate",
            listOf(
                GateRequirement(GateItemKind.PIECE, piece("fur-elise"), 85.0, "Für Elise (opening)"),
                GateRequirement(GateItemKind.TECHNIQUE, exercise("arpeggio", "key" to "G", "octaves" to 2, "hands" to "both", "bpm" to 72), 80.0, "G major arpeggio, two octaves, hands together"),
                GateRequirement(GateItemKind.SIGHT_READING, exercise("sightread", "level" to 6, "seed" to 3001), 70.0, "Unseen sight-reading, level 6"),
                GateRequirement(GateItemKind.THEORY, theory(TheoryTopic.ROMAN_NUMERALS, 2), 80.0, "Roman numerals with inversions"),
                GateRequirement(GateItemKind.EAR, exercise("ear-progression", "level" to 2, "seed" to 3001), 70.0, "Progressions by ear"),
            ),
        ),
        Stage.BEYOND to GateSpec(
            Stage.BEYOND, "Beyond checkpoint",
            listOf(
                GateRequirement(GateItemKind.PIECE, piece("prelude-in-c"), 85.0, "Prelude in C (BWV 846)"),
                GateRequirement(GateItemKind.TECHNIQUE, exercise("scale", "key" to "E", "octaves" to 3, "hands" to "both", "rhythm" to "sixteenth", "bpm" to 80), 85.0, "E major, three octaves, sixteenths"),
                GateRequirement(GateItemKind.SIGHT_READING, exercise("sightread", "level" to 8, "seed" to 4001), 70.0, "Unseen sight-reading, level 8"),
                GateRequirement(GateItemKind.EAR, exercise("ear-chord", "level" to 5, "seed" to 4001), 70.0, "Chord colours and inversions by ear"),
            ),
        ),
    )

    fun forStage(stage: Stage): GateSpec = all.getValue(stage)
}

/**
 * The production [Curriculum]: the Relearn Path. Lessons are ordered by stage, unit, then order; each stage's
 * last lesson is its gate. Extra queries (details, style tracks, next lesson, skill focus) are exposed here
 * for the learning UI and the coach.
 */
@Singleton
class ContentCurriculum @Inject constructor() : Curriculum {
    private val entries = RelearnPath.entries
    private val byId = entries.associateBy { it.lesson.id }
    private val ordered = entries.map { it.lesson }

    override fun lessons(): List<Lesson> = ordered
    override fun lessonsFor(stage: Stage): List<Lesson> = ordered.filter { it.stage == stage }
    override fun lesson(id: String): Lesson? = byId[id]?.lesson
    override fun gateFor(stage: Stage): Lesson = ordered.first { it.stage == stage && it.isGate }

    fun details(id: String): LessonDetails? = byId[id]?.details
    fun stageInfo(stage: Stage): StageInfo = RelearnPath.stages.first { it.stage == stage }
    fun gateSpec(stage: Stage): GateSpec = GateSpecs.forStage(stage)
    fun contentRef(lesson: Lesson): ContentRef = ContentRef.parse(lesson.contentRef)

    /** The lesson after [id] in path order (crossing into the next stage after a gate), or null at the very end. */
    fun next(id: String): Lesson? {
        val i = ordered.indexOfFirst { it.id == id }
        return if (i < 0 || i == ordered.size - 1) null else ordered[i + 1]
    }

    fun lessonsFor(track: StyleTrack): List<Lesson> = entries.filter { it.details.styleTrack == track }.map { it.lesson }

    /** The first lesson in [stage] (before its gate) that trains [axis], or null. */
    fun firstLessonFor(stage: Stage, axis: SkillAxis): Lesson? =
        entries.firstOrNull { it.lesson.stage == stage && !it.lesson.isGate && axis in it.details.focus }?.lesson

    /** Lessons of [type] in [stage]. */
    fun lessonsOfType(stage: Stage, type: LessonType): List<Lesson> = lessonsFor(stage).filter { it.type == type }

    /**
     * The next lesson to take: the first lesson in path order, from the user's [stage], that is not in [completed].
     * Returns the stage's gate when everything else in it is done.
     */
    fun nextUnfinished(stage: Stage, completed: Set<String>): Lesson? =
        lessonsFor(stage).firstOrNull { it.id !in completed } ?: ordered.firstOrNull { it.stage.ordinal > stage.ordinal && it.id !in completed }
}
