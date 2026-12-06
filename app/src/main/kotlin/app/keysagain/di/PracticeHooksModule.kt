package app.keysagain.di

import app.keysagain.audio.AudioKeepAlive
import app.keysagain.learn.common.PracticeHooks
import app.keysagain.midi.service.PracticeKeepAlive
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/** Practice screens (:feature:learn) → foreground service (:core:midi) and audio stream (:core:audio). */
@Singleton
class AppPracticeHooks @Inject constructor(
    private val practice: PracticeKeepAlive,
    private val audio: AudioKeepAlive,
) : PracticeHooks {
    override fun warmUp() = audio.warmUp()

    override fun keepAlive(reason: String): AutoCloseable {
        val service = practice.acquire(reason)
        val stream = audio.acquire(reason)
        return AutoCloseable {
            runCatching { stream.close() }
            runCatching { service.close() }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PracticeHooksModule {
    @Binds abstract fun practiceHooks(impl: AppPracticeHooks): PracticeHooks
}
