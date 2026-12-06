package app.keysagain.di.fakes

import app.keysagain.model.ProfileRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Step-zero fake binding for [ProfileRepository]. DELETE this file in the same change that adds the real
 * binding in the owner module, or Hilt reports a duplicate binding.
 */
@Module
@InstallIn(SingletonComponent::class)
object FakeProfileRepositoryBinding {
    @Provides @Singleton fun provide(): ProfileRepository = app.keysagain.testing.FakeProfileRepository()
}
