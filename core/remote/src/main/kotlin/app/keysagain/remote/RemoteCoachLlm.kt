package app.keysagain.remote

import app.keysagain.model.CoachLlm
import app.keysagain.model.LlmMessage
import app.keysagain.model.remote.LlmCompleteRequest
import app.keysagain.remote.api.BackendApi
import app.keysagain.remote.api.BackendException
import app.keysagain.remote.api.Endpoint
import app.keysagain.remote.settings.RemoteSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * [CoachLlm] backed by the backend's Claude proxy. Not configured until the phone is paired. Errors surface as
 * [BackendException] so CoachService can fall back to its local rules.
 */
class RemoteCoachLlm(
    private val api: BackendApi,
    private val settings: RemoteSettingsStore,
    scope: CoroutineScope,
) : CoachLlm {
    override val isConfigured: StateFlow<Boolean> =
        settings.state.map { it.isPaired }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, false)

    override suspend fun complete(system: String, messages: List<LlmMessage>, maxTokens: Int): String {
        val s = settings.current()
        if (!s.isPaired) throw BackendException(0, "not_paired", "Pair this phone with your Keys Again server in Connections to use the AI coach.")
        val res = api.complete(Endpoint(s.backendUrl!!, s.deviceToken), LlmCompleteRequest(system, messages, maxTokens))
        return res.text
    }
}
