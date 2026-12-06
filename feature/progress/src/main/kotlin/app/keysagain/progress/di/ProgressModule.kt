package app.keysagain.progress.di

import app.keysagain.data.progress.ProgressListener
import app.keysagain.data.progress.ProgressRepository
import app.keysagain.data.repo.ProgressSettingsStore
import app.keysagain.model.CoachStore
import app.keysagain.model.Synth
import app.keysagain.progress.widget.WidgetProgressListener
import dagger.Binds
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

@Module
@InstallIn(SingletonComponent::class)
abstract class ProgressModule {
    /** The on-device synth (workstream 1) is optional: recordings fall back to MIDI out or stay silent. */
    @BindsOptionalOf abstract fun optionalSynth(): Synth

    @Binds @IntoSet abstract fun widgetListener(impl: WidgetProgressListener): ProgressListener
}

/** For framework-instantiated classes (worker, widget) that can't use constructor injection. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface ProgressEntryPoint {
    fun progress(): ProgressRepository
    fun settings(): ProgressSettingsStore
    fun coachStore(): CoachStore
}
