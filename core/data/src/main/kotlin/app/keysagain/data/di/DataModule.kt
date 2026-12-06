package app.keysagain.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import app.keysagain.data.DataPrefs
import app.keysagain.data.DataScope
import app.keysagain.data.SystemTimeSource
import app.keysagain.data.TimeSource
import app.keysagain.data.db.KeysAgainDatabase
import app.keysagain.data.findnotes.NotesFileStore
import app.keysagain.data.findnotes.RoomFindNotesRepository
import app.keysagain.model.FindNotesRepository
import app.keysagain.data.progress.ProgressListener
import app.keysagain.data.repo.DataProfileRepository
import app.keysagain.data.repo.RoomCoachStore
import app.keysagain.data.repo.RoomReviewRepository
import app.keysagain.data.repo.RoomSessionRepository
import app.keysagain.data.repo.RoomSongRepository
import app.keysagain.data.repo.RoomUserPieceStore
import app.keysagain.data.wear.WearProgressPublisher
import app.keysagain.model.CoachStore
import app.keysagain.model.ProfileRepository
import app.keysagain.model.ReviewRepository
import app.keysagain.model.SessionRepository
import app.keysagain.model.SongRepository
import app.keysagain.model.UserPieceStore
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import dagger.multibindings.Multibinds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

/** Real storage bindings (replace the step-zero fakes in :app). */
@Module
@InstallIn(SingletonComponent::class)
abstract class DataBindings {
    @Binds abstract fun sessions(impl: RoomSessionRepository): SessionRepository
    @Binds abstract fun profiles(impl: DataProfileRepository): ProfileRepository
    @Binds abstract fun reviews(impl: RoomReviewRepository): ReviewRepository
    @Binds abstract fun songs(impl: RoomSongRepository): SongRepository
    @Binds abstract fun coachStore(impl: RoomCoachStore): CoachStore
    @Binds abstract fun userPieces(impl: RoomUserPieceStore): UserPieceStore
    @Binds abstract fun time(impl: SystemTimeSource): TimeSource
    @Binds abstract fun findNotes(impl: RoomFindNotesRepository): FindNotesRepository

    /** Other modules contribute listeners with @IntoSet (e.g. the home-screen widget in :feature:progress). */
    @Multibinds abstract fun progressListeners(): Set<ProgressListener>
    @Binds @IntoSet abstract fun wearListener(impl: WearProgressPublisher): ProgressListener
}

@Module
@InstallIn(SingletonComponent::class)
object DataProviders {
    @Provides @Singleton
    fun database(@ApplicationContext context: Context): KeysAgainDatabase =
        Room.databaseBuilder(context, KeysAgainDatabase::class.java, KeysAgainDatabase.NAME)
            .addMigrations(*KeysAgainDatabase.MIGRATIONS)
            .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
            .build()

    @Provides @Singleton @DataPrefs
    fun preferences(@ApplicationContext context: Context): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(produceFile = { context.preferencesDataStoreFile("keysagain_data") })

    /** Find Notes file bytes: filesDir/notes/<fileHash>.mid. */
    @Provides @Singleton
    fun notesFiles(@ApplicationContext context: Context): NotesFileStore = NotesFileStore(java.io.File(context.filesDir, "notes"))

    @Provides @Singleton @DataScope
    fun scope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}
