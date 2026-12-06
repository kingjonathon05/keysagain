package app.keysagain.remote.ui

import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.keysagain.model.remote.BackendStatus
import app.keysagain.model.remote.PairRequest
import app.keysagain.model.remote.SpotifyStatus
import app.keysagain.remote.api.BackendApi
import app.keysagain.remote.api.BackendException
import app.keysagain.remote.api.Endpoint
import app.keysagain.remote.settings.RemoteSettingsStore
import app.keysagain.remote.settings.RemoteState
import app.keysagain.remote.settings.normalizeBackendUrl
import app.keysagain.remote.sync.LedgerStore
import app.keysagain.remote.sync.SyncEngine
import app.keysagain.remote.sync.SyncScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Transient UI state for the Connections screen (persisted state lives in [RemoteState]). */
data class ConnectionsUi(
    val urlInput: String = "",
    val codeInput: String = "",
    val pairing: Boolean = false,
    val syncing: Boolean = false,
    val status: BackendStatus? = null,
    val spotify: SpotifyStatus? = null,
    val spotifyWaiting: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

data class ConnectionsState(val remote: RemoteState, val ui: ConnectionsUi)

@HiltViewModel
class ConnectionsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: BackendApi,
    private val settings: RemoteSettingsStore,
    private val ledger: LedgerStore,
    private val engine: SyncEngine,
) : ViewModel() {
    private val ui = MutableStateFlow(ConnectionsUi())
    val state: StateFlow<ConnectionsState> = combine(settings.state, ui) { r, u -> ConnectionsState(r, u) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConnectionsState(RemoteState(), ConnectionsUi()))

    private var pollJob: Job? = null

    init {
        viewModelScope.launch {
            val s = settings.current()
            ui.update { it.copy(urlInput = s.backendUrl.orEmpty()) }
            if (s.isPaired) refresh()
        }
    }

    fun onUrlChange(v: String) = ui.update { it.copy(urlInput = v, error = null) }
    fun onCodeChange(v: String) = ui.update { it.copy(codeInput = v.uppercase().take(9), error = null) }
    fun dismissMessage() = ui.update { it.copy(message = null, error = null) }

    fun pair() {
        val url = normalizeBackendUrl(ui.value.urlInput)
            ?: return ui.update { it.copy(error = "Enter the backend address, e.g. https://keys.example.com") }
        val code = ui.value.codeInput.filter { it.isLetterOrDigit() }
        if (code.length != 8) return ui.update { it.copy(error = "The pair code has 8 characters (XXXX-XXXX)") }
        viewModelScope.launch {
            ui.update { it.copy(pairing = true, error = null) }
            try {
                val res = api.pair(url, PairRequest(code, deviceName()))
                ledger.clear()
                settings.update { RemoteState(backendUrl = url, deviceId = res.deviceId, deviceToken = res.deviceToken) }
                ui.update { it.copy(urlInput = url, codeInput = "", message = "Paired. Syncing your practice now.") }
                SyncScheduler.schedulePeriodic(context)
                SyncScheduler.syncSoon(context)
                refresh()
            } catch (e: BackendException) {
                ui.update { it.copy(error = if (e.code == "invalid_pair_code") "That code is wrong or has expired. Make a new one on the admin page." else e.message) }
            } finally {
                ui.update { it.copy(pairing = false) }
            }
        }
    }

    fun unpair() = viewModelScope.launch {
        settings.update { RemoteState(backendUrl = it.backendUrl) }
        ledger.clear()
        SyncScheduler.cancelAll(context)
        pollJob?.cancel()
        ui.update { it.copy(status = null, spotify = null, spotifyWaiting = false, message = "Unpaired. Revoke the device on the admin page too.") }
    }

    fun refresh() = viewModelScope.launch {
        val ep = endpoint() ?: return@launch
        try {
            val status = api.status(ep)
            val spotify = if (status.spotifyConfigured) api.spotifyStatus(ep) else null
            ui.update { it.copy(status = status, spotify = spotify, error = null) }
        } catch (e: BackendException) {
            ui.update { it.copy(error = e.message) }
        }
    }

    fun syncNow() = viewModelScope.launch {
        ui.update { it.copy(syncing = true, error = null) }
        try {
            val r = engine.sync()
            ui.update { it.copy(message = if (r.skipped) null else "Synced: ${r.pushed} sent, ${r.pulled} received.") }
        } catch (e: BackendException) {
            ui.update { it.copy(error = e.message) }
        } finally {
            ui.update { it.copy(syncing = false) }
        }
    }

    /** Asks the backend for a one-time Spotify sign-in URL; the screen opens it in a Custom Tab. */
    fun spotifyLoginUrl(onUrl: (String) -> Unit) = viewModelScope.launch {
        val ep = endpoint() ?: return@launch
        try {
            onUrl(api.spotifyLoginUrl(ep).url)
            pollSpotify()
        } catch (e: BackendException) {
            ui.update { it.copy(error = e.message) }
        }
    }

    /** Polls until Spotify is connected (or 5 minutes pass), then pulls the imported songs. */
    private fun pollSpotify() {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            ui.update { it.copy(spotifyWaiting = true) }
            val ep = endpoint() ?: return@launch
            val before = ui.value.spotify
            try {
                repeat(100) {
                    delay(3_000)
                    val s = runCatching { api.spotifyStatus(ep) }.getOrNull() ?: return@repeat
                    ui.update { it.copy(spotify = s) }
                    val finishedImport = s.lastImportMs != null && s.lastImportMs != before?.lastImportMs
                    if (s.connected && !s.importing && finishedImport) {
                        ui.update { it.copy(message = "Spotify connected: ${s.importedSongs} songs found.") }
                        syncNow()
                        return@launch
                    }
                }
            } finally {
                ui.update { it.copy(spotifyWaiting = false) }
            }
        }
    }

    fun spotifyImport() = viewModelScope.launch {
        val ep = endpoint() ?: return@launch
        try {
            ui.update { it.copy(spotify = api.spotifyImport(ep), message = "Importing from Spotify…") }
            pollSpotify()
        } catch (e: BackendException) {
            ui.update { it.copy(error = e.message) }
        }
    }

    fun spotifyDisconnect() = viewModelScope.launch {
        val ep = endpoint() ?: return@launch
        try {
            ui.update { it.copy(spotify = api.spotifyDisconnect(ep), message = "Spotify disconnected. Songs already imported stay in your wishlist.") }
        } catch (e: BackendException) {
            ui.update { it.copy(error = e.message) }
        }
    }

    private suspend fun endpoint(): Endpoint? = settings.current().takeIf { it.isPaired }?.let { Endpoint(it.backendUrl!!, it.deviceToken) }

    private fun deviceName(): String = listOf(Build.MANUFACTURER, Build.MODEL).filterNot { it.isNullOrBlank() }.joinToString(" ")
        .replaceFirstChar { it.uppercase() }.ifBlank { "Android phone" }
}
