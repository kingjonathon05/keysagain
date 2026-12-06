package app.keysagain.update.di

import android.content.Context
import app.keysagain.update.GitHubRepo
import app.keysagain.update.InstalledApp
import app.keysagain.update.data.DataStoreUpdateStore
import app.keysagain.update.data.GitHubReleaseSource
import app.keysagain.update.data.ReleaseSource
import app.keysagain.update.data.UpdateRepository
import app.keysagain.update.data.UpdateStore
import app.keysagain.update.install.ApkDownloader
import app.keysagain.update.install.ApkInspector
import app.keysagain.update.install.ApkInstaller
import app.keysagain.update.install.RollbackHelper
import app.keysagain.update.install.UpdateInstallManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

/** Qualifies the updater's own OkHttpClient and scope so they never clash with other modules' bindings. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ForUpdates

@Module
@InstallIn(SingletonComponent::class)
object UpdateModule {

    @Provides @Singleton @ForUpdates
    fun scope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides @Singleton @ForUpdates
    fun okHttp(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .build()

    @Provides @Singleton
    fun inspector(@ApplicationContext context: Context): ApkInspector = ApkInspector(context)

    @Provides @Singleton
    fun installedApp(inspector: ApkInspector): InstalledApp = inspector.installedApp()

    @Provides @Singleton
    fun releaseSource(@ForUpdates client: OkHttpClient, installed: InstalledApp): ReleaseSource =
        GitHubReleaseSource(client, GitHubRepo.KEYS_AGAIN, userAgent = "KeysAgain-Android/${installed.versionName}")

    @Provides @Singleton
    fun updateStore(@ApplicationContext context: Context): UpdateStore = DataStoreUpdateStore(context)

    @Provides @Singleton
    fun updateRepository(source: ReleaseSource, store: UpdateStore, installed: InstalledApp, @ForUpdates scope: CoroutineScope): UpdateRepository =
        UpdateRepository(source, store, installed, scope)

    @Provides @Singleton
    fun installManager(
        @ApplicationContext context: Context,
        @ForUpdates client: OkHttpClient,
        inspector: ApkInspector,
        installed: InstalledApp,
        @ForUpdates scope: CoroutineScope,
    ): UpdateInstallManager = UpdateInstallManager(
        context,
        ApkDownloader(client.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()),
        inspector,
        ApkInstaller(context),
        installed,
        scope,
    )

    @Provides @Singleton
    fun rollbackHelper(@ApplicationContext context: Context): RollbackHelper = RollbackHelper(context)
}
