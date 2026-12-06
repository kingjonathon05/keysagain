package app.keysagain.content.di

import app.keysagain.content.curriculum.ContentCurriculum
import app.keysagain.content.exercise.ContentExerciseGenerator
import app.keysagain.content.library.ContentPieceLibrary
import app.keysagain.model.Curriculum
import app.keysagain.model.ExerciseGenerator
import app.keysagain.model.PieceLibrary
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Real bindings for :core:content. PieceLibrary needs a UserPieceStore binding (provided by :core:data). */
@Module
@InstallIn(SingletonComponent::class)
abstract class ContentModule {
    @Binds @Singleton abstract fun curriculum(impl: ContentCurriculum): Curriculum
    @Binds @Singleton abstract fun exerciseGenerator(impl: ContentExerciseGenerator): ExerciseGenerator
    @Binds @Singleton abstract fun pieceLibrary(impl: ContentPieceLibrary): PieceLibrary
}
