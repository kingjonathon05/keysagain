package app.keysagain.midi.service

import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps MIDI, the mic and audio running while the user practises, even with the screen off or the app in the
 * background, by holding [PracticeService] in the foreground. Practice screens call [acquire] when a session
 * starts and close the handle when it ends. Reference counted, safe to call from any thread.
 */
@Singleton
class PracticeKeepAlive @Inject constructor(@ApplicationContext private val context: Context) {
    private val holders = LinkedHashMap<Int, String>()
    private var nextId = 0
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    /** [reason] shows in the notification, e.g. "Practising Ode to Joy". */
    fun acquire(reason: String): AutoCloseable {
        val id: Int
        synchronized(holders) {
            id = nextId++
            holders[id] = reason
            _active.value = true
        }
        startService(reason)
        var closed = false
        return AutoCloseable {
            synchronized(holders) {
                if (closed) return@AutoCloseable
                closed = true
                holders.remove(id)
                if (holders.isEmpty()) {
                    _active.value = false
                    context.stopService(Intent(context, PracticeService::class.java))
                } else {
                    startService(holders.values.last())
                }
            }
        }
    }

    private fun startService(reason: String) {
        val intent = Intent(context, PracticeService::class.java).putExtra(PracticeService.EXTRA_REASON, reason)
        try {
            context.startForegroundService(intent)
        } catch (e: Exception) {
            // Background start restrictions (app not visible): practice still works while the app is open.
            android.util.Log.w("KeysPractice", "Could not start the practice service: ${e.message}")
        }
    }
}
