package app.keysagain.learn.music

import app.keysagain.model.ExerciseSpec

/**
 * Translates exercise params written by the learning screens ([ExerciseParams]) and by the coach into the
 * names :core:content's generator reads (documented on ContentExerciseGenerator):
 * - key: [Key.id] ("0M", "9m") → spelled name ("C", "Am"); a bare tonic plus mode=minor stays as is
 * - tempo → bpm
 * - subdivision (notes per beat) → rhythm (quarter/eighth/triplet/sixteenth)
 * - mode=minor → harmonic (the exam-syllabus minor these screens use)
 * Params already in :core:content's form pass through unchanged.
 */
object ContentParams {
    fun forContent(spec: ExerciseSpec): ExerciseSpec {
        val p = LinkedHashMap(spec.params)
        p[ExerciseParams.KEY]?.let { k -> Key.fromId(k)?.let { key -> p[ExerciseParams.KEY] = key.shortName } }
        p.remove("tempo")?.let { t -> if (ExerciseParams.BPM !in p) p[ExerciseParams.BPM] = t }
        p.remove(ExerciseParams.SUBDIVISION)?.let { sub ->
            if ("rhythm" !in p) when (sub.toIntOrNull()) {
                1 -> "quarter"; 2 -> "eighth"; 3 -> "triplet"; 4 -> "sixteenth"; else -> null
            }?.let { p["rhythm"] = it }
        }
        if (p["mode"].equals("minor", ignoreCase = true)) p["mode"] = "harmonic"
        return if (p == spec.params) spec else spec.copy(params = p)
    }
}
