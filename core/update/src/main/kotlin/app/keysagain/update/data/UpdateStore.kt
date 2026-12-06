package app.keysagain.update.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.keysagain.update.ReleaseChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Small persisted state for the updater. */
data class UpdatePrefs(
    val channel: ReleaseChannel = ReleaseChannel.STABLE,
    /** ETag of the cached releases JSON. */
    val etag: String? = null,
    /** Last time GitHub answered (200 or 304). */
    val lastSuccessEpochMs: Long = 0,
    /** Last attempt, successful or not (used to throttle automatic checks). */
    val lastAttemptEpochMs: Long = 0,
    val rateLimitedUntilEpochMs: Long = 0,
    /** The user dismissed the home banner for this versionCode (and anything older). */
    val dismissedVersionCode: Long = 0,
    /** A notification was already posted for this versionCode. */
    val notifiedVersionCode: Long = 0,
)

interface UpdateStore {
    val prefs: Flow<UpdatePrefs>
    suspend fun update(transform: (UpdatePrefs) -> UpdatePrefs)
    suspend fun readReleasesJson(): String?
    suspend fun writeReleasesJson(json: String)
}

private val Context.updateDataStore: DataStore<Preferences> by preferencesDataStore(name = "keysagain_updates")

/** DataStore for the small values; the (possibly large) releases JSON lives in a plain file next to it. */
class DataStoreUpdateStore(context: Context) : UpdateStore {
    private val app = context.applicationContext
    private val store = app.updateDataStore
    private val jsonFile = File(app.filesDir, "updates/releases.json")

    private object Keys {
        val channel = stringPreferencesKey("channel")
        val etag = stringPreferencesKey("etag")
        val lastSuccess = longPreferencesKey("last_success")
        val lastAttempt = longPreferencesKey("last_attempt")
        val rateLimitedUntil = longPreferencesKey("rate_limited_until")
        val dismissed = longPreferencesKey("dismissed_version_code")
        val notified = longPreferencesKey("notified_version_code")
    }

    override val prefs: Flow<UpdatePrefs> = store.data.map(::read)

    private fun read(p: Preferences) = UpdatePrefs(
        channel = p[Keys.channel]?.let { runCatching { ReleaseChannel.valueOf(it) }.getOrNull() } ?: ReleaseChannel.STABLE,
        etag = p[Keys.etag],
        lastSuccessEpochMs = p[Keys.lastSuccess] ?: 0,
        lastAttemptEpochMs = p[Keys.lastAttempt] ?: 0,
        rateLimitedUntilEpochMs = p[Keys.rateLimitedUntil] ?: 0,
        dismissedVersionCode = p[Keys.dismissed] ?: 0,
        notifiedVersionCode = p[Keys.notified] ?: 0,
    )

    override suspend fun update(transform: (UpdatePrefs) -> UpdatePrefs) {
        store.edit { p ->
            val next = transform(read(p))
            p[Keys.channel] = next.channel.name
            if (next.etag != null) p[Keys.etag] = next.etag else p.remove(Keys.etag)
            p[Keys.lastSuccess] = next.lastSuccessEpochMs
            p[Keys.lastAttempt] = next.lastAttemptEpochMs
            p[Keys.rateLimitedUntil] = next.rateLimitedUntilEpochMs
            p[Keys.dismissed] = next.dismissedVersionCode
            p[Keys.notified] = next.notifiedVersionCode
        }
    }

    override suspend fun readReleasesJson(): String? = withContext(Dispatchers.IO) {
        try {
            jsonFile.takeIf { it.isFile }?.readText()
        } catch (_: IOException) {
            null
        }
    }

    override suspend fun writeReleasesJson(json: String) = withContext(Dispatchers.IO) {
        jsonFile.parentFile?.mkdirs()
        val tmp = File(jsonFile.parentFile, jsonFile.name + ".tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(jsonFile)) {
            jsonFile.delete()
            tmp.renameTo(jsonFile)
        }
        Unit
    }
}
