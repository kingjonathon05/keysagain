package app.keysagain.coach.di

import app.keysagain.coach.CoachClock
import app.keysagain.coach.CoachServiceImpl
import app.keysagain.coach.SystemCoachClock
import app.keysagain.model.CoachService
import app.keysagain.model.Curriculum
import app.keysagain.model.ExerciseGenerator
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Real [CoachService] binding. Curriculum and ExerciseGenerator are optional so the coach works before
 * :core:content binds them (it then plans without lessons and with the standard generator set).
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class CoachModule {
    @Binds abstract fun coachService(impl: CoachServiceImpl): CoachService
    @Binds abstract fun coachClock(impl: SystemCoachClock): CoachClock
    @BindsOptionalOf abstract fun optionalCurriculum(): Curriculum
    @BindsOptionalOf abstract fun optionalExerciseGenerator(): ExerciseGenerator
}
