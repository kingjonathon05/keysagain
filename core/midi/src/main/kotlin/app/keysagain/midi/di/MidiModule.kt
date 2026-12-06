package app.keysagain.midi.di

import app.keysagain.midi.connection.ConnectionManager
import app.keysagain.model.NoteInput
import app.keysagain.model.NoteOutput
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Real input/output bindings: one ConnectionManager serves both. */
@Module
@InstallIn(SingletonComponent::class)
abstract class MidiModule {
    @Binds abstract fun noteInput(impl: ConnectionManager): NoteInput
    @Binds abstract fun noteOutput(impl: ConnectionManager): NoteOutput
}
