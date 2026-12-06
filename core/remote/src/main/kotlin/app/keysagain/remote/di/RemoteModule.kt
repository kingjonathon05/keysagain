package app.keysagain.remote.di

import android.content.Context
import app.keysagain.model.CoachLlm
import app.keysagain.model.CoachStore
import app.keysagain.model.FindNotesRepository
import app.keysagain.data.findnotes.NotesFileStore
import app.keysagain.data.findnotes.SongFileConverter
import app.keysagain.remote.notes.FindAllListener
import app.keysagain.remote.notes.FindAllNotifier
import app.keysagain.remote.notes.FindNotesSync
import app.keysagain.remote.notes.NotesClient
import app.keysagain.remote.notes.OkHttpNotesClient
import app.keysagain.model.PieceLibrary
import app.keysagain.model.ProfileRepository
import app.keysagain.model.ReviewRepository
import app.keysagain.model.SessionRepository
import app.keysagain.model.SongRepository
import app.keysagain.remote.RemoteCoachLlm
import app.keysagain.remote.api.BackendApi
import app.keysagain.remote.api.OkHttpBackendApi
import app.keysagain.remote.settings.DataStoreRemoteSettings
import app.keysagain.remote.settings.RemoteSettingsStore
import app.keysagain.remote.sync.FileLedgerStore
import app.keysagain.remote.sync.LedgerStore
import app.keysagain.remote.sync.SessionSyncTrigger
import app.keysagain.remote.sync.SyncEngine
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

/** Qualifies this module's Json, OkHttpClient and CoroutineScope so they never clash with other modules' bindings. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class Remote

/** Real bindings for workstream 9: CoachLlm (Claude via the backend), backend client, settings and sync. */
@Module
@InstallIn(SingletonComponent::class)
object RemoteModule {
    @Provides @Singleton @Remote
    fun json(): Json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

    @Provides @Singleton @Remote
    fun scope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides @Singleton @Remote
    fun okHttp(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS) // LLM replies can take a while
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(200, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    @Provides @Singleton
    fun backendApi(@Remote http: OkHttpClient, @Remote json: Json): BackendApi = OkHttpBackendApi(http, json)

    @Provides @Singleton
    fun settings(impl: DataStoreRemoteSettings): RemoteSettingsStore = impl

    @Provides @Singleton
    fun ledger(@ApplicationContext context: Context, @Remote json: Json): LedgerStore =
        FileLedgerStore(File(context.filesDir, "remote/sync-ledger.json"), json)

    @Provides @Singleton
    fun coachLlm(api: BackendApi, settings: RemoteSettingsStore, @Remote scope: CoroutineScope): CoachLlm =
        RemoteCoachLlm(api, settings, scope)

    @Provides @Singleton
    fun syncEngine(
        api: BackendApi, settings: RemoteSettingsStore, ledger: LedgerStore,
        sessions: SessionRepository, profiles: ProfileRepository, reviews: ReviewRepository,
        songs: SongRepository, coach: CoachStore, pieces: PieceLibrary, @Remote json: Json, findNotes: FindNotesSync,
    ): SyncEngine = SyncEngine(api, settings, ledger, sessions, profiles, reviews, songs, coach, pieces, json, findNotes = findNotes)

    /** Find Notes: search/download/Spotify picks client (streams NDJSON, so no call timeout beyond the read timeout). */
    @Provides @Singleton
    fun notesClient(@Remote http: OkHttpClient, @Remote json: Json, settings: RemoteSettingsStore): NotesClient =
        OkHttpNotesClient(http.newBuilder().callTimeout(0, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build(), json, settings)

    @Provides @Singleton
    fun findAllListener(@ApplicationContext context: Context): FindAllListener = FindAllNotifier(context)

    @Provides @Singleton
    fun findNotesSync(
        repo: FindNotesRepository, store: NotesFileStore, client: NotesClient, @Remote json: Json,
        converter: SongFileConverter, listener: FindAllListener,
    ): FindNotesSync = FindNotesSync(repo, store, client, json, converter, listener)

    @Provides @Singleton
    fun syncTrigger(
        @ApplicationContext context: Context, sessions: SessionRepository, settings: RemoteSettingsStore, @Remote scope: CoroutineScope,
    ): SessionSyncTrigger = SessionSyncTrigger(context, sessions, settings, scope)
}
