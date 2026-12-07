package app.keysagain.learn.common

import app.keysagain.model.ExerciseSpec
import app.keysagain.ui.Routes
import kotlinx.serialization.json.Json

/**
 * Route patterns registered by :feature:learn. They extend the frozen [Routes] constants with optional
 * query arguments, so the plain constants (and [Routes.studio]) still navigate correctly.
 */
object LearnRoutes {
    const val ARG_PIECE = "pieceId"
    const val ARG_EXERCISE = "exercise"
    const val ARG_MODE = "mode"
    const val ARG_LESSON = "lessonId"
    const val ARG_TOPIC = "topic"
    const val ARG_LEVEL = "level"
    const val ARG_CATEGORY = "category"

    const val STUDIO_PATTERN = "${Routes.STUDIO}?$ARG_PIECE={$ARG_PIECE}&$ARG_EXERCISE={$ARG_EXERCISE}&$ARG_MODE={$ARG_MODE}&$ARG_LESSON={$ARG_LESSON}"
    const val THEORY_PATTERN = "${Routes.THEORY}?$ARG_TOPIC={$ARG_TOPIC}&$ARG_LESSON={$ARG_LESSON}"
    const val EAR_PATTERN = "${Routes.EAR}?$ARG_TOPIC={$ARG_TOPIC}&$ARG_LESSON={$ARG_LESSON}"
    const val SIGHT_PATTERN = "${Routes.SIGHT_READING}?$ARG_LEVEL={$ARG_LEVEL}&$ARG_LESSON={$ARG_LESSON}"
    const val GYM_PATTERN = "${Routes.GYM}?$ARG_CATEGORY={$ARG_CATEGORY}&$ARG_LESSON={$ARG_LESSON}"
    const val GAMES_PATTERN = "${Routes.GAMES}?$ARG_TOPIC={$ARG_TOPIC}"

    /** Studio modes passed in the `mode` argument. */
    const val MODE_WAIT = "wait"
    const val MODE_FLOW = "flow"
    const val MODE_DUET = "duet"
    const val MODE_PLAYBACK = "playback" // followed by ":<sessionId>"
    /** Opens the studio playing the piece back (Listen) before practising. */
    const val MODE_LISTEN = "listen"

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun studio(pieceId: String? = null, exercise: ExerciseSpec? = null, mode: String? = null, lessonId: String? = null): String =
        build(Routes.STUDIO, ARG_PIECE to pieceId, ARG_EXERCISE to exercise?.let { json.encodeToString(ExerciseSpec.serializer(), it) }, ARG_MODE to mode, ARG_LESSON to lessonId)

    fun playback(sessionId: String) = studio(mode = "$MODE_PLAYBACK:$sessionId")
    fun listen(pieceId: String) = studio(pieceId = pieceId, mode = MODE_LISTEN)
    fun theory(topic: String? = null, lessonId: String? = null) = build(Routes.THEORY, ARG_TOPIC to topic, ARG_LESSON to lessonId)
    fun ear(topic: String? = null, lessonId: String? = null) = build(Routes.EAR, ARG_TOPIC to topic, ARG_LESSON to lessonId)
    fun sightReading(level: Int? = null, lessonId: String? = null) = build(Routes.SIGHT_READING, ARG_LEVEL to level?.toString(), ARG_LESSON to lessonId)
    fun gym(category: String? = null, lessonId: String? = null) = build(Routes.GYM, ARG_CATEGORY to category, ARG_LESSON to lessonId)
    fun games(topic: String? = null) = build(Routes.GAMES, ARG_TOPIC to topic)

    private fun build(base: String, vararg args: Pair<String, String?>): String {
        val q = args.filter { it.second != null }.joinToString("&") { "${it.first}=${encode(it.second!!)}" }
        return if (q.isEmpty()) base else "$base?$q"
    }

    /** Percent-encodes (spaces as %20, which navigation decodes; pure JVM so it is unit-testable). */
    fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** Decodes an exercise argument written by either [studio] or the frozen [Routes.studio] (URLEncoder). */
    fun decodeExercise(raw: String?): ExerciseSpec? {
        if (raw.isNullOrBlank()) return null
        val candidates = listOf(raw, raw.replace('+', ' '), runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw))
        for (c in candidates) runCatching { return json.decodeFromString(ExerciseSpec.serializer(), c) }
        return null
    }
}
