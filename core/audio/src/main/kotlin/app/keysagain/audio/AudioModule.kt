package app.keysagain.audio

import app.keysagain.model.Synth
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class AudioModule {
    @Binds abstract fun synth(impl: OboeSynth): Synth
    @Binds abstract fun metronomeClock(impl: OboeSynth): MetronomeClock
    @Binds abstract fun keepAlive(impl: OboeSynth): AudioKeepAlive
}
