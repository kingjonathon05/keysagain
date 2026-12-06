package app.keysagain.remote.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

private val Context.remoteDataStore by preferencesDataStore(name = "keysagain_remote")

/** DataStore-backed [RemoteSettingsStore]; the device token is AES-GCM encrypted with an Android Keystore key. */
@Singleton
class DataStoreRemoteSettings @Inject constructor(@ApplicationContext private val context: Context) : RemoteSettingsStore {
    private val store get() = context.remoteDataStore

    override val state: Flow<RemoteState> = store.data.map(::read)

    override suspend fun current(): RemoteState = state.first()

    override suspend fun update(transform: (RemoteState) -> RemoteState) {
        store.edit { prefs ->
            val next = transform(read(prefs))
            prefs.putOrRemove(URL, next.backendUrl)
            prefs.putOrRemove(DEVICE_ID, next.deviceId)
            prefs.putOrRemove(TOKEN, next.deviceToken?.let(TokenCipher::encrypt))
            prefs.putOrRemove(ERROR, next.lastSyncError)
            if (next.lastSyncMs != null) prefs[LAST_SYNC] = next.lastSyncMs else prefs.remove(LAST_SYNC)
            prefs[CURSOR] = next.pullCursor
        }
    }

    private fun read(p: Preferences) = RemoteState(
        backendUrl = p[URL],
        deviceId = p[DEVICE_ID],
        deviceToken = p[TOKEN]?.let(TokenCipher::decrypt),
        lastSyncMs = p[LAST_SYNC],
        lastSyncError = p[ERROR],
        pullCursor = p[CURSOR] ?: 0,
    )

    private fun androidx.datastore.preferences.core.MutablePreferences.putOrRemove(key: Preferences.Key<String>, v: String?) {
        if (v == null) remove(key) else this[key] = v
    }

    private companion object {
        val URL = stringPreferencesKey("backend_url")
        val DEVICE_ID = stringPreferencesKey("device_id")
        val TOKEN = stringPreferencesKey("device_token_enc")
        val ERROR = stringPreferencesKey("last_sync_error")
        val LAST_SYNC = longPreferencesKey("last_sync_ms")
        val CURSOR = longPreferencesKey("pull_cursor")
    }
}

/** Encrypts small secrets with a non-exportable AES key in the Android Keystore. */
internal object TokenCipher {
    private const val ALIAS = "keysagain_remote_token"
    private const val TRANSFORM = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    /** Null when the key is gone (e.g. restored backup on a new phone): the user simply pairs again. */
    fun decrypt(enc: String): String? = try {
        val bytes = Base64.decode(enc, Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12)) }
        String(c.doFinal(bytes, 12, bytes.size - 12))
    } catch (e: Exception) {
        Log.w("KeysAgainRemote", "Could not decrypt device token; pairing again is required", e)
        null
    }
}
