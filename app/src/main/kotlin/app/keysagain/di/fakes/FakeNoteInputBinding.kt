package app.keysagain.di.fakes

import app.keysagain.model.NoteInput
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Step-zero fake binding for [NoteInput]. DELETE this file in the same change that adds the real
 * binding in the owner module, or Hilt reports a duplicate binding.
 */
@Module
@InstallIn(SingletonComponent::class)
object FakeNoteInputBinding {
    @Provides @Singleton fun provide(): NoteInput = app.keysagain.testing.FakeKeyboard()
}
