package app.keysagain.importer

import app.keysagain.data.findnotes.SongFileConverter
import app.keysagain.importer.findnotes.MidiSongFileConverter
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
 * - [SongFileConverter] (interface in :core:data): Find Notes conversion, also used by :core:remote's sync.
 * - [Simplifier]: adapter over :core:content's ArrangementSimplifier (the one production simplifier).
 * - BackendConfig is bound in :app to the Connections screen's backend pairing (:core:remote).
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ImporterModule {
    @Binds @Singleton abstract fun simplifier(impl: ContentSimplifier): Simplifier
    @Binds @Singleton abstract fun omr(impl: HttpOmrClient): OmrService
    /** Find Notes: SongFile + bytes -> practice piece (used by the screens and by :core:remote's sync). */
    @Binds @Singleton abstract fun songFileConverter(impl: MidiSongFileConverter): SongFileConverter
}
