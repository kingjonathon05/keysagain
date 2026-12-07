package app.keysagain.learn.di

import app.keysagain.learn.common.FileRecordingWriter
import app.keysagain.learn.common.LearnClock
import app.keysagain.learn.common.OnboardingFlags
import app.keysagain.learn.common.PracticeHooks
import app.keysagain.learn.common.PrefsOnboardingFlags
import app.keysagain.learn.common.RecordingWriter
import app.keysagain.learn.common.SystemLearnClock
import app.keysagain.model.Curriculum
import app.keysagain.model.ExerciseGenerator
import app.keysagain.model.FingeringGenerator
import app.keysagain.model.ScoringEngine
import app.keysagain.model.Synth
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Bindings owned by :feature:learn.
 *
 * Synth, ScoringEngine, FingeringGenerator, Curriculum and ExerciseGenerator are provided by other
 * workstreams. They are injected as `Optional<T>` so the learning screens work (with local fallbacks)
 * before and after those bindings are merged; once an owner adds its `@Binds`/`@Provides`, the
 * Optional becomes present automatically with no change here.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class LearnModule {
    @BindsOptionalOf abstract fun optionalSynth(): Synth
    @BindsOptionalOf abstract fun optionalScoringEngine(): ScoringEngine
    @BindsOptionalOf abstract fun optionalFingering(): FingeringGenerator
    @BindsOptionalOf abstract fun optionalCurriculum(): Curriculum
    @BindsOptionalOf abstract fun optionalExerciseGenerator(): ExerciseGenerator
    @BindsOptionalOf abstract fun optionalPracticeHooks(): PracticeHooks

    @Binds abstract fun clock(impl: SystemLearnClock): LearnClock
    @Binds abstract fun onboardingFlags(impl: PrefsOnboardingFlags): OnboardingFlags
    @Binds abstract fun recordingWriter(impl: FileRecordingWriter): RecordingWriter
}
