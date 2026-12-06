package app.keysagain.coach.plan

import app.keysagain.model.ExerciseSpec
import kotlinx.serialization.json.Json

/**
 * [app.keysagain.model.PlanBlock.ref] conventions used by the coach:
 *  - lesson id, piece id or review item id: the raw id;
 *  - a generated exercise: the [ExerciseSpec] as JSON (always starts with `{`), ready for
 *    `Routes.studio(exerciseJson = ref)`.
 */
object PlanRefs {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    fun exercise(spec: ExerciseSpec): String = json.encodeToString(ExerciseSpec.serializer(), spec)

    fun isExercise(ref: String?): Boolean = ref != null && ref.trimStart().startsWith("{")

    fun exerciseOrNull(ref: String?): ExerciseSpec? =
        if (!isExercise(ref)) null else runCatching { json.decodeFromString(ExerciseSpec.serializer(), ref!!) }.getOrNull()
}
