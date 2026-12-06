package app.keysagain.learn.path

import app.keysagain.learn.common.LearnRoutes
import app.keysagain.learn.music.ExerciseParams
import app.keysagain.model.Curriculum
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.Lesson
import app.keysagain.model.LessonType
import app.keysagain.model.Stage
import app.keysagain.ui.Routes

/**
 * Built-in Relearn Path used until :core:content's [Curriculum] is bound (it is injected as Optional).
 * Follows the plan's four stages; content refs use the formats understood by [LessonLauncher].
 */
object LocalCurriculum : Curriculum {
    private fun ex(generator: String, vararg params: Pair<String, String>, seed: Long = 0) =
        "exercise:" + LearnRoutes.json.encodeToString(ExerciseSpec.serializer(), ExerciseSpec("$generator-${params.joinToString("-") { it.second }}", generator, params.toMap(), seed))

    private val all: List<Lesson> = buildList {
        var order = 0
        fun add(stage: Stage, unit: Int, title: String, type: LessonType, desc: String, ref: String, gate: Boolean = false) {
            add(Lesson("${stage.name.lowercase()}-$unit-${order++}", stage, unit, order, title, type, desc, ref, gate))
        }
        val K = ExerciseParams.KEY; val H = ExerciseParams.HANDS
        // Reawaken
        add(Stage.REAWAKEN, 1, "Posture and hand shape", LessonType.POSTURE, "Sit tall, curved fingers, loose wrists.", "posture")
        add(Stage.REAWAKEN, 1, "Finding middle C again", LessonType.THEORY, "Name and find notes around middle C.", "theory:notes")
        add(Stage.REAWAKEN, 1, "Five fingers in C", LessonType.TECHNIQUE, "Right then left hand five-finger pattern.", ex(ExerciseParams.FIVE_FINGER, K to "0M", H to "BOTH"))
        add(Stage.REAWAKEN, 2, "Treble reading refresh", LessonType.READING, "Flashcards in the treble clef.", "sight:1")
        add(Stage.REAWAKEN, 2, "Bass reading refresh", LessonType.READING, "Flashcards in the bass clef.", "sight:2")
        add(Stage.REAWAKEN, 2, "C, G and F major scales", LessonType.TECHNIQUE, "One octave, hands separately.", ex(ExerciseParams.SCALE, K to "0M", H to "RIGHT", ExerciseParams.OCTAVES to "1"))
        add(Stage.REAWAKEN, 3, "First hands-together piece", LessonType.PIECE, "A short melody with a simple bass.", ex(ExerciseParams.SIGHT_READ, ExerciseParams.LEVEL to "2", seed = 11))
        add(Stage.REAWAKEN, 3, "Intervals by ear", LessonType.EAR, "Hear seconds and thirds, play them back.", "ear:intervals")
        add(Stage.REAWAKEN, 3, "Reawaken gate", LessonType.GATE_TEST, "Scale, reading and a short piece.", ex(ExerciseParams.SIGHT_READ, ExerciseParams.LEVEL to "3", seed = 101), gate = true)
        // Rebuild
        add(Stage.REBUILD, 1, "Major scales round the circle", LessonType.TECHNIQUE, "Two octaves, hands together.", ex(ExerciseParams.SCALE, K to "7M", H to "BOTH", ExerciseParams.OCTAVES to "2"))
        add(Stage.REBUILD, 1, "Harmonic minor scales", LessonType.TECHNIQUE, "A, E and D harmonic minor.", ex(ExerciseParams.SCALE, K to "9m", H to "BOTH", ExerciseParams.OCTAVES to "2"))
        add(Stage.REBUILD, 2, "Primary chords", LessonType.THEORY, "Build I, IV and V in any key.", "theory:chords")
        add(Stage.REBUILD, 2, "Inversions", LessonType.TECHNIQUE, "Root, first and second inversion.", ex(ExerciseParams.CHORD_INVERSIONS, K to "0M", H to "RIGHT"))
        add(Stage.REBUILD, 3, "Alberti bass and steady hands", LessonType.PIECE, "Melody over a moving left hand.", ex(ExerciseParams.SIGHT_READ, ExerciseParams.LEVEL to "5", seed = 23))
        add(Stage.REBUILD, 3, "Chord qualities by ear", LessonType.EAR, "Major, minor, diminished.", "ear:chords")
        add(Stage.REBUILD, 3, "Rebuild gate", LessonType.GATE_TEST, "Grade 2–3 reading and technique.", ex(ExerciseParams.SIGHT_READ, ExerciseParams.LEVEL to "5", seed = 202), gate = true)
        // Reclaim
        add(Stage.RECLAIM, 1, "Arpeggios", LessonType.TECHNIQUE, "Two-octave major arpeggios.", ex(ExerciseParams.ARPEGGIO, K to "0M", H to "BOTH", ExerciseParams.OCTAVES to "2"))
        add(Stage.RECLAIM, 1, "Hanon no. 1", LessonType.TECHNIQUE, "Evenness and independence.", ex(ExerciseParams.HANON, ExerciseParams.NUMBER to "1", H to "BOTH"))
        add(Stage.RECLAIM, 2, "Cadences and Roman numerals", LessonType.THEORY, "Perfect, plagal and imperfect cadences.", "theory:cadences")
        add(Stage.RECLAIM, 2, "Sight-reading at Grade 3", LessonType.SIGHT_READING, "Eight-bar pieces with both hands.", "sight:6")
        add(Stage.RECLAIM, 3, "Progressions by ear", LessonType.EAR, "I–IV–V–I and friends.", "ear:progressions")
        add(Stage.RECLAIM, 3, "Reclaim gate", LessonType.GATE_TEST, "Grade 4–5 piece and sight-reading.", ex(ExerciseParams.SIGHT_READ, ExerciseParams.LEVEL to "7", seed = 303), gate = true)
        // Beyond
        add(Stage.BEYOND, 1, "Jazz voicings", LessonType.TECHNIQUE, "ii–V–I with sevenths.", ex(ExerciseParams.CHORD_PROGRESSION, K to "0M", ExerciseParams.PROGRESSION to "ii7-V7-Imaj7"))
        add(Stage.BEYOND, 1, "Improvise over the blues", LessonType.PIECE, "Twelve-bar blues backing track.", "improv:blues")
        add(Stage.BEYOND, 2, "Melodic dictation", LessonType.EAR, "Hear a phrase, play it back.", "ear:dictation")
        add(Stage.BEYOND, 2, "Advanced sight-reading", LessonType.SIGHT_READING, "Accidentals and wider leaps.", "sight:9")
        add(Stage.BEYOND, 2, "Beyond check-in", LessonType.GATE_TEST, "A long sight-reading piece.", ex(ExerciseParams.SIGHT_READ, ExerciseParams.LEVEL to "9", seed = 404), gate = true)
    }

    override fun lessons() = all
    override fun lessonsFor(stage: Stage) = all.filter { it.stage == stage }
    override fun lesson(id: String) = all.find { it.id == id }
    override fun gateFor(stage: Stage) = all.last { it.stage == stage && it.isGate }
}

/** Turns a lesson's content ref into a route. Understands this module's ref formats and plain piece ids / ExerciseSpec JSON. */
object LessonLauncher {
    fun route(lesson: Lesson, pieceExists: Boolean): String {
        val ref = lesson.contentRef.trim()
        val id = lesson.id
        LearnRoutes.decodeExercise(ref.removePrefix("exercise:"))?.let { return LearnRoutes.studio(exercise = it, mode = LearnRoutes.MODE_WAIT, lessonId = id) }
        // :core:content's formats: exercise:<gen>?k=v&seed=n, theory:<topic>?level=n, posture:<topic>, gate:<STAGE>.
        ContentRefs.route(ref, id)?.let { return it }
        val (kind, arg) = ref.substringBefore(':') to ref.substringAfter(':', "")
        return when {
            kind == "piece" -> LearnRoutes.studio(pieceId = arg, mode = LearnRoutes.MODE_WAIT, lessonId = id)
            pieceExists -> LearnRoutes.studio(pieceId = ref, mode = LearnRoutes.MODE_WAIT, lessonId = id)
            kind == "theory" -> LearnRoutes.theory(arg.ifBlank { null }, id)
            kind == "ear" -> LearnRoutes.ear(arg.ifBlank { null }, id)
            kind == "sight" -> LearnRoutes.sightReading(arg.toIntOrNull(), id)
            kind == "gym" -> LearnRoutes.gym(arg.ifBlank { null }, id)
            kind == "improv" -> Routes.IMPROV
            kind == "posture" -> Routes.POSTURE
            else -> when (lesson.type) {
                LessonType.THEORY -> LearnRoutes.theory(ref.ifBlank { null }, id)
                LessonType.EAR -> LearnRoutes.ear(ref.ifBlank { null }, id)
                LessonType.SIGHT_READING, LessonType.READING -> LearnRoutes.sightReading(null, id)
                LessonType.TECHNIQUE -> LearnRoutes.gym(null, id)
                LessonType.POSTURE -> Routes.POSTURE
                LessonType.PIECE, LessonType.GATE_TEST -> LearnRoutes.studio(pieceId = ref, mode = LearnRoutes.MODE_WAIT, lessonId = id)
            }
        }
    }

    /** The piece id a lesson refers to, if its ref looks like one (used to check the library). */
    fun candidatePieceId(lesson: Lesson): String? {
        val ref = lesson.contentRef.trim()
        if (ref.startsWith("{") || ref.contains(':')) return if (ref.startsWith("piece:")) ref.removePrefix("piece:") else null
        return ref.ifBlank { null }
    }
}
