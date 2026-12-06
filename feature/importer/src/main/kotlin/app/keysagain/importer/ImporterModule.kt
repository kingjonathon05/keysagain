package app.keysagain.importer

import app.keysagain.importer.scan.HttpOmrClient
import app.keysagain.importer.scan.OmrService
import app.keysagain.importer.simplify.ContentSimplifier
import app.keysagain.importer.simplify.Simplifier
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Importer-internal bindings. None of these are frozen contracts:
 * - [Simplifier]: adapter over :core:content's ArrangementSimplifier (the one production simplifier).
 * - BackendConfig is bound in :app to the Connections screen's backend pairing (:core:remote).
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ImporterModule {
    @Binds @Singleton abstract fun simplifier(impl: ContentSimplifier): Simplifier
    @Binds @Singleton abstract fun omr(impl: HttpOmrClient): OmrService
}
