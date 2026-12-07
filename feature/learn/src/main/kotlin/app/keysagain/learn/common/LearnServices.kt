package app.keysagain.learn.common

import app.keysagain.learn.music.ContentParams
import app.keysagain.learn.music.LocalExercises
import app.keysagain.learn.path.LocalCurriculum
import app.keysagain.learn.practice.BasicScoringEngine
import app.keysagain.model.CoachService
import app.keysagain.model.Curriculum
import app.keysagain.model.ExerciseGenerator
import app.keysagain.model.ExerciseSpec
import app.keysagain.model.FingeringGenerator
import app.keysagain.model.NoteInput
import app.keysagain.model.NoteOutput
import app.keysagain.model.PieceLibrary
import app.keysagain.model.ProfileRepository
import app.keysagain.model.ReviewRepository
import app.keysagain.model.Score
import app.keysagain.model.ScoringEngine
import app.keysagain.model.SessionRepository
import app.keysagain.model.Synth
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.util.Optional
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Everything the learning screens use, with local fallbacks for the contracts that other workstreams
 * bind later. ViewModels depend on this one class so tests can build it from fakes.
 */
@Singleton
class LearnServices(
    val input: NoteInput,
    val output: NoteOutput,
    val synth: Synth?,
    scoring: ScoringEngine?,
    private val fingering: FingeringGenerator?,
    curriculum: Curriculum?,
    private val exerciseGenerator: ExerciseGenerator?,
    val pieces: PieceLibrary,
    val sessions: SessionRepository,
    val profiles: ProfileRepository,
    val reviews: ReviewRepository,
    val coach: CoachService,
    val clock: LearnClock,
    val recordings: RecordingWriter,
    /** Dispatcher the live note stream is collected on (tests substitute a test dispatcher). */
    val inputDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** Foreground service and audio warm-up (bound in :app); no-op in tests. */
    val hooks: PracticeHooks = PracticeHooks.None,
    /** Whether first-run onboarding was already offered (persisted in the app; in memory in tests). */
    val onboarding: OnboardingFlags = OnboardingFlags.InMemory(),
) {
    @Inject constructor(
        input: NoteInput,
        output: NoteOutput,
        synth: Optional<Synth>,
        scoring: Optional<ScoringEngine>,
        fingering: Optional<FingeringGenerator>,
        curriculum: Optional<Curriculum>,
        exerciseGenerator: Optional<ExerciseGenerator>,
        pieces: PieceLibrary,
        sessions: SessionRepository,
        profiles: ProfileRepository,
        reviews: ReviewRepository,
        coach: CoachService,
        clock: LearnClock,
        recordings: RecordingWriter,
        hooks: Optional<PracticeHooks>,
        onboarding: OnboardingFlags,
    ) : this(
        input, output, synth.orElse(null), scoring.orElse(null), fingering.orElse(null), curriculum.orElse(null),
        exerciseGenerator.orElse(null), pieces, sessions, profiles, reviews, coach, clock, recordings,
        hooks = hooks.orElse(PracticeHooks.None), onboarding = onboarding,
    )

    val scoring: ScoringEngine = scoring ?: BasicScoringEngine()
    val usingFallbackScoring: Boolean = scoring == null
    val curriculum: Curriculum = curriculum ?: LocalCurriculum
    val sound = Sound(output, synth, clock::nanoTime)

    /** Generates an exercise, preferring :core:content's generator, falling back to the local ones. */
    fun generate(spec: ExerciseSpec): Score {
        val gen = exerciseGenerator
        if (gen != null && spec.generator in gen.generators) {
            runCatching { return gen.generate(ContentParams.forContent(spec)) }
        }
        return LocalExercises.generate(spec)
    }

    fun canGenerate(generator: String) = LocalExercises.supports(generator) || exerciseGenerator?.generators?.contains(generator) == true

    /** Fills missing fingering when a generator is bound; otherwise returns [score] unchanged. */
    fun withFingering(score: Score): Score {
        val gen = fingering ?: return score
        if (score.notes.all { it.finger != null }) return score
        return runCatching { gen.assign(score) }.getOrDefault(score)
    }

    fun newId(prefix: String): String = "$prefix-${clock.epochMs()}-${(clock.nanoTime() and 0xFFFF).toString(16)}"
}
