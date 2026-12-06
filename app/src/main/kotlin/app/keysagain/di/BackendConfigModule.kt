package app.keysagain.di

import app.keysagain.importer.scan.BackendConfig
import app.keysagain.remote.settings.RemoteSettingsStore
import app.keysagain.remote.settings.normalizeBackendUrl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The importer's OMR upload uses the backend the phone is paired with on the Connections screen (:core:remote),
 * so there is one backend URL and one device token in the app.
 */
@Singleton
class RemoteBackendConfig @Inject constructor(private val settings: RemoteSettingsStore) : BackendConfig {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val baseUrl: StateFlow<String?> = settings.state.map { it.backendUrl?.takeIf(String::isNotBlank) }
        .stateIn(scope, SharingStarted.Eagerly, null)
    override val authToken: StateFlow<String?> = settings.state.map { it.deviceToken?.takeIf(String::isNotBlank) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    override fun setBaseUrl(url: String?) {
        val normalized = url?.let(::normalizeBackendUrl)
        scope.launch {
            settings.update { s ->
                if (normalized == s.backendUrl) s
                else s.copy(backendUrl = normalized, deviceToken = null, deviceId = null, pullCursor = 0) // a new server needs pairing again
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class BackendConfigModule {
    @Binds abstract fun backendConfig(impl: RemoteBackendConfig): BackendConfig
}
