package app.keysagain.content.curriculum

import app.keysagain.content.exercise.ExerciseRefs
import app.keysagain.content.exercise.TheoryTopic
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Stage

/**
 * What a [app.keysagain.model.Lesson.contentRef] points at. String forms:
 * - `piece:<pieceId>` — a library piece
 * - `exercise:<generator>?k=v&...&seed=n` — a generated exercise ([ExerciseRefs])
 * - `theory:<topic-id>?level=n` — a theory question bank ([app.keysagain.content.exercise.TheoryBank])
 * - `posture:<topic>` — a posture/technique guide ([PostureGuides])
 * - `gate:<STAGE>` — the stage's gate test ([GateSpecs])
 */
sealed interface ContentRef {
    data class PieceRef(val pieceId: String) : ContentRef
    data class ExerciseRef(val spec: ExerciseSpec) : ContentRef
    data class TheoryRef(val topic: TheoryTopic, val level: Int) : ContentRef
    data class PostureRef(val topic: String) : ContentRef
    data class GateRef(val stage: Stage) : ContentRef

    companion object {
        fun parse(ref: String): ContentRef = when {
            ref.startsWith("piece:") -> PieceRef(ref.removePrefix("piece:"))
            ref.startsWith(ExerciseRefs.PREFIX) -> ExerciseRef(ExerciseRefs.parse(ref))
            ref.startsWith("theory:") -> {
                val body = ref.removePrefix("theory:")
                val topic = body.substringBefore('?')
                val level = Regex("level=(\\d+)").find(body)?.groupValues?.get(1)?.toInt() ?: 1
                TheoryRef(TheoryTopic.fromId(topic), level)
            }
            ref.startsWith("posture:") -> PostureRef(ref.removePrefix("posture:"))
            ref.startsWith("gate:") -> GateRef(Stage.valueOf(ref.removePrefix("gate:")))
            else -> throw IllegalArgumentException("Unknown content ref: $ref")
        }

        fun format(ref: ContentRef): String = when (ref) {
            is PieceRef -> "piece:${ref.pieceId}"
            is ExerciseRef -> ExerciseRefs.format(ref.spec)
            is TheoryRef -> "theory:${ref.topic.id}?level=${ref.level}"
            is PostureRef -> "posture:${ref.topic}"
            is GateRef -> "gate:${ref.stage.name}"
        }

        fun piece(id: String) = "piece:$id"
        fun exercise(generator: String, vararg params: Pair<String, Any>, seed: Long = 0): String {
            val map = params.associate { it.first to it.second.toString() }
            return ExerciseRefs.format(ExerciseRefs.spec(generator, map - "seed", map["seed"]?.toLong() ?: seed))
        }
        fun theory(topic: TheoryTopic, level: Int) = "theory:${topic.id}?level=$level"
        fun posture(topic: String) = "posture:$topic"
        fun gate(stage: Stage) = "gate:${stage.name}"
    }
}

/** Short guides for POSTURE lessons: what to check, step by step. */
object PostureGuides {
    data class Guide(val id: String, val title: String, val steps: List<String>)

    val all: List<Guide> = listOf(
        Guide(
            "bench-and-hand-shape", "Bench, distance and hand shape",
            listOf(
                "Sit on the front half of the bench, feet flat, centred on middle C (on a 61-key DGX-305 it is the fourth C from the left).",
                "Adjust height so your forearms are level with the keys and your elbows hang just in front of your body.",
                "Sit far enough back that your elbows can move freely past your sides; leaning in means you are too close.",
                "Let your hands hang loosely, then bring them up to the keys keeping that natural curve — as if holding a ball.",
                "Play on the fingertips (the thumb on its side corner); the knuckles stay higher than the fingertips, never collapsed.",
                "Shoulders down, breathe out, and check for tension between every exercise.",
            ),
        ),
        Guide(
            "relaxed-thumb", "Thumb under, wrist level",
            listOf(
                "Rest the thumb on the key along its side; it should move from the base joint near the wrist, not just the tip.",
                "Play C D E slowly with 1-2-3, then pass the thumb under to F while fingers 2 and 3 stay on their keys.",
                "Keep the wrist level and moving sideways smoothly — no twisting or elbow flapping as the thumb passes.",
                "Prepare the thumb early: it starts travelling under as soon as it leaves its key.",
            ),
        ),
        Guide(
            "pedalling", "Legato (syncopated) pedalling",
            listOf(
                "Rest your heel on the floor and the ball of your right foot on the sustain pedal; the heel never lifts.",
                "Play the first chord, then press the pedal just after it sounds.",
                "On each chord change: play the new chord, lift the pedal at the same moment, then press it straight down again.",
                "Listen for a clean change with no gap and no blur of the old harmony. The app can see pedal on USB-MIDI (CC64).",
                "Practise on the Pedal Chorale, changing on every bar line, then on every half bar.",
            ),
        ),
        Guide(
            "arm-weight", "Arm weight and tone",
            listOf(
                "Let the arm's weight drop into the key from a relaxed shoulder instead of pushing with the fingers.",
                "For a singing melody, lean slightly towards the melody fingers (often 4 and 5) and keep the accompaniment lighter.",
                "Play pp by staying close to the keys and slowing the key speed, not by holding back weight with tension.",
                "Shape phrases like breaths: grow towards the high point, then relax into the cadence.",
            ),
        ),
        Guide(
            "wrist-rotation", "Rotation for broken chords",
            listOf(
                "In Alberti and broken-chord patterns, rotate the forearm slightly from thumb side to little-finger side.",
                "Keep the fingers close to the keys; the rotation does the work, the fingers just guide.",
                "Practise slowly at first with the metronome, checking evenness on the app's evenness graph.",
            ),
        ),
    )

    fun get(id: String): Guide? = all.firstOrNull { it.id == id }
}
