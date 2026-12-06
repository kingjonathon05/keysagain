package app.keysagain.learn

import app.keysagain.content.curriculum.ContentCurriculum
import app.keysagain.content.exercise.ContentExerciseGenerator
import app.keysagain.learn.common.LearnRoutes
import app.keysagain.learn.music.ContentParams
import app.keysagain.learn.music.ExerciseParams
import app.keysagain.learn.path.LessonLauncher
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Lesson
import app.keysagain.model.LessonType
import app.keysagain.model.Stage
import app.keysagain.ui.Routes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The seams between :feature:learn and :core:content's curriculum refs and exercise params. */
class ContentSeamsTest {
    private fun lesson(ref: String, type: LessonType = LessonType.TECHNIQUE, gate: Boolean = false) =
        Lesson("l1", Stage.REAWAKEN, 1, 1, "t", type, "d", ref, gate)

    @Test fun contentExerciseRefsOpenTheStudio() {
        val route = LessonLauncher.route(lesson("exercise:scale?hands=both&key=G&octaves=1&seed=0"), pieceExists = false)
        assertTrue(route, route.startsWith("${Routes.STUDIO}?"))
        val spec = LearnRoutes.decodeExercise(java.net.URLDecoder.decode(route.substringAfter("exercise=").substringBefore("&mode"), "UTF-8"))
        assertNotNull(spec)
        assertEquals("scale", spec!!.generator)
        assertEquals("G", spec.params["key"])
    }

    @Test fun contentTheoryEarPostureAndGateRefsRoute() {
        assertEquals(LearnRoutes.theory("keys", "l1"), LessonLauncher.route(lesson("theory:key-signatures?level=1", LessonType.THEORY), false))
        assertEquals(LearnRoutes.ear("chords", "l1"), LessonLauncher.route(lesson("exercise:ear-chord?level=2&seed=1", LessonType.EAR), false))
        assertEquals(Routes.POSTURE, LessonLauncher.route(lesson("posture:relaxed-thumb", LessonType.POSTURE), false))
        val gate = LessonLauncher.route(lesson("gate:REAWAKEN", LessonType.GATE_TEST, gate = true), false)
        assertTrue(gate, gate.contains("pieceId=ode-to-joy") && gate.contains("lessonId=l1"))
    }

    @Test fun everyRealLessonRoutesSomewhereSensible() {
        for (l in ContentCurriculum().lessons()) {
            val route = LessonLauncher.route(l, pieceExists = false)
            assertFalse("${l.id} ${l.contentRef} -> $route", route.contains("pieceId=exercise") || route.contains("pieceId=theory") || route.contains("pieceId=gate"))
        }
    }

    @Test fun learnParamsAreTranslatedForTheContentGenerator() {
        val spec = ExerciseSpec("x", ExerciseParams.SCALE, mapOf(ExerciseParams.KEY to "9m", ExerciseParams.SUBDIVISION to "4", "tempo" to "90", ExerciseParams.HANDS to "LEFT"))
        val out = ContentParams.forContent(spec)
        assertEquals("Am", out.params["key"])
        assertEquals("sixteenth", out.params["rhythm"])
        assertEquals("90", out.params["bpm"])
        val score = ContentExerciseGenerator().generate(out)
        assertTrue(score.title, score.title.startsWith("A "))
        // Already in :core:content form: untouched.
        val native = ExerciseSpec("y", "scale", mapOf("key" to "D", "hands" to "both"))
        assertEquals(native, ContentParams.forContent(native))
    }
}
