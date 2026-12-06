package app.keysagain.remote.notes

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import app.keysagain.model.remote.FindAllStatus

/**
 * Watches find-all status (from sync pulls and the Spotify tab's polling) and fires once per finished run,
 * on the running -> done transition.
 */
interface FindAllListener {
    fun onStatus(status: FindAllStatus)
}

/** Pure transition logic, persisted through [load]/[save] so a run seen running before a restart still notifies. */
class FindAllTransitions(
    private val load: () -> Pair<Boolean, Long?>,
    private val save: (running: Boolean, lastNotifiedFinish: Long?) -> Unit,
) {
    /** Returns true when [status] completes a run this device saw running and hasn't announced yet. */
    @Synchronized
    fun shouldNotify(status: FindAllStatus): Boolean {
        val (wasRunning, lastNotified) = load()
        val finish = status.finishedAtMs ?: (if (!status.running) status.startedAtMs else null)
        val fire = wasRunning && !status.running && status.total > 0 && finish != lastNotified
        save(status.running, if (fire) finish else lastNotified)
        return fire
    }
}

fun findAllMessage(s: FindAllStatus): Pair<String, String> {
    val title = "Found notes for ${s.saved} song${if (s.saved == 1) "" else "s"}"
    val parts = buildList {
        if (s.review > 0) add("${s.review} need${if (s.review == 1) "s" else ""} a look")
        if (s.notFound > 0) add("${s.notFound} not found")
    }
    return title to (parts.joinToString(", ").ifEmpty { "Your Spotify songs are ready to practise." })
}

/** Posts the "Found notes for N songs" notification (needs POST_NOTIFICATIONS on Android 13+; silently skipped otherwise). */
class FindAllNotifier(private val context: Context) : FindAllListener {
    private val prefs = context.getSharedPreferences("find_notes_find_all", Context.MODE_PRIVATE)
    private val transitions = FindAllTransitions(
        load = { prefs.getBoolean(KEY_RUNNING, false) to prefs.getLong(KEY_NOTIFIED, -1L).takeIf { it >= 0 } },
        save = { running, notified -> prefs.edit().putBoolean(KEY_RUNNING, running).putLong(KEY_NOTIFIED, notified ?: -1L).apply() },
    )

    override fun onStatus(status: FindAllStatus) {
        if (!transitions.shouldNotify(status)) return
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Find Notes", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "When \"Find all\" finishes searching your Spotify songs"
            })
        }
        val (title, text) = findAllMessage(status)
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply { putExtra(EXTRA_OPEN, "find-notes/spotify") }
        val pending = launch?.let { PendingIntent.getActivity(context, 7101, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .apply { pending?.let(::setContentIntent) }
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    companion object {
        const val CHANNEL = "find_notes"
        const val NOTIFICATION_ID = 7101
        const val EXTRA_OPEN = "keysagain.open"
        private const val KEY_RUNNING = "running"
        private const val KEY_NOTIFIED = "notified_finish"
    }
}
