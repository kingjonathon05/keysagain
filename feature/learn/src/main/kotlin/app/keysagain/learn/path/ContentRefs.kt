package app.keysagain.learn.path

import app.keysagain.content.curriculum.GateItemKind
import app.keysagain.content.curriculum.GateSpecs
import app.keysagain.content.exercise.ExerciseRefs
import app.keysagain.learn.common.LearnRoutes
import app.keysagain.model.Stage
import app.keysagain.ui.Routes

/**
 * Routes for :core:content's lesson ref formats (see app.keysagain.content.curriculum.ContentRef):
 * `exercise:<generator>?k=v&...&seed=n`, `theory:<topic-id>?level=n`, `posture:<topic>`, `gate:<STAGE>`.
 * Returns null for anything else so [LessonLauncher] can try this module's own formats.
 */
internal object ContentRefs {
    /** :core:content theory topic ids → the theory screen's topics. */
    private val THEORY_TOPICS = mapOf(
        "note-names" to "notes", "intervals" to "intervals", "key-signatures" to "keys", "circle-of-fifths" to "circle",
        "scales" to "keys", "chord-building" to "chords", "cadences" to "cadences", "roman-numerals" to "roman",
    )

    /** :core:content ear generators → the ear screen's topics. */
    private val EAR_TOPICS = mapOf(
        "ear-interval" to "intervals", "ear-chord" to "chords", "ear-progression" to "progressions", "ear-melody" to "dictation",
    )

    fun route(ref: String, lessonId: String): String? = when {
        ref.startsWith(ExerciseRefs.PREFIX) && !ref.contains('{') -> exercise(ref, lessonId)
        ref.startsWith("theory:") && ref.substringAfter("theory:").substringBefore('?') in THEORY_TOPICS ->
            LearnRoutes.theory(THEORY_TOPICS[ref.substringAfter("theory:").substringBefore('?')], lessonId)
        ref.startsWith("posture:") -> Routes.POSTURE
        ref.startsWith("gate:") -> gate(ref.removePrefix("gate:"), lessonId)
        else -> null
    }

    private fun exercise(ref: String, lessonId: String): String? {
        val spec = runCatching { ExerciseRefs.parse(ref) }.getOrNull() ?: return null
        val level = spec.params["level"]?.toIntOrNull()
        return when (spec.generator) {
            in EAR_TOPICS -> LearnRoutes.ear(EAR_TOPICS[spec.generator], lessonId)
            "theory" -> LearnRoutes.theory(spec.params["topic"]?.let { THEORY_TOPICS[it] }, lessonId)
            "notereading" -> LearnRoutes.sightReading(level, lessonId)
            "backing" -> Routes.IMPROV
            else -> LearnRoutes.studio(exercise = spec, mode = LearnRoutes.MODE_WAIT, lessonId = lessonId)
        }
    }

    /**
     * A gate test is a set of requirements; the studio plays its piece requirement under the gate lesson's id,
     * so the path's gate rule (best score on the gate lesson >= 80) applies to that take.
     */
    private fun gate(stageName: String, lessonId: String): String? {
        val stage = runCatching { Stage.valueOf(stageName) }.getOrNull() ?: return null
        val spec = GateSpecs.all[stage] ?: return null
        val req = spec.requirements.firstOrNull { it.kind == GateItemKind.PIECE } ?: spec.requirements.firstOrNull() ?: return null
        return if (req.ref.startsWith("piece:")) LearnRoutes.studio(pieceId = req.ref.removePrefix("piece:"), mode = LearnRoutes.MODE_FLOW, lessonId = lessonId)
        else route(req.ref, lessonId)
    }
}
