package app.keysagain.di.fakes

import app.keysagain.model.SessionRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Step-zero fake binding for [SessionRepository]. DELETE this file in the same change that adds the real
 * binding in the owner module, or Hilt reports a duplicate binding.
 */
@Module
@InstallIn(SingletonComponent::class)
object FakeSessionRepositoryBinding {
    @Provides @Singleton fun provide(): SessionRepository = app.keysagain.testing.FakeSessionRepository()
}
