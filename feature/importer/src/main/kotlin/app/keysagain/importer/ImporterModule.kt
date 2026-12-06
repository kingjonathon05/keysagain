package app.keysagain.importer

import app.keysagain.importer.scan.BackendConfig
import app.keysagain.importer.scan.HttpOmrClient
import app.keysagain.importer.scan.OmrService
import app.keysagain.importer.scan.SharedPrefsBackendConfig
import app.keysagain.importer.simplify.DefaultSimplifier
import app.keysagain.importer.simplify.Simplifier
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Importer-internal bindings. None of these are frozen contracts:
 * - [Simplifier]: rebind to ws4's :core:content simplifier at integration if it exposes one.
 * - [BackendConfig]: rebind to ws9's backend setting at integration.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ImporterModule {
    @Binds @Singleton abstract fun simplifier(impl: DefaultSimplifier): Simplifier
    @Binds @Singleton abstract fun backendConfig(impl: SharedPrefsBackendConfig): BackendConfig
    @Binds @Singleton abstract fun omr(impl: HttpOmrClient): OmrService
}
