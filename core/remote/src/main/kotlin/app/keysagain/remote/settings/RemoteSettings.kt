package app.keysagain.remote.settings

import kotlinx.coroutines.flow.Flow

/** Connection state for the backend, persisted on the phone. The device token is stored encrypted. */
data class RemoteState(
    val backendUrl: String? = null,
    val deviceId: String? = null,
    val deviceToken: String? = null,
    val lastSyncMs: Long? = null,
    val lastSyncError: String? = null,
    /** Server pull cursor (records `seq`). */
    val pullCursor: Long = 0,
) {
    val isPaired get() = !backendUrl.isNullOrBlank() && !deviceToken.isNullOrBlank()
}

interface RemoteSettingsStore {
    val state: Flow<RemoteState>
    suspend fun current(): RemoteState
    suspend fun update(transform: (RemoteState) -> RemoteState)
}

/** Normalises what the user typed into a backend origin: adds https://, drops trailing slashes and /mcp or /admin. */
fun normalizeBackendUrl(input: String): String? {
    var s = input.trim()
    if (s.isEmpty()) return null
    if (!s.contains("://")) s = "https://$s"
    s = s.trimEnd('/')
    for (suffix in listOf("/mcp", "/admin")) if (s.endsWith(suffix)) s = s.removeSuffix(suffix)
    val scheme = s.substringBefore("://").lowercase()
    if (scheme != "https" && scheme != "http") return null
    val host = s.substringAfter("://").substringBefore('/').substringBefore(':')
    if (host.isEmpty() || host.contains(' ')) return null
    return s
}
