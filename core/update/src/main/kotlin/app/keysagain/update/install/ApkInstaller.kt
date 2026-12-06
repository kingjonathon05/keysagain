package app.keysagain.update.install

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

/**
 * Outcome reported by PackageInstaller for one session. [confirmIntent] is set for
 * STATUS_PENDING_USER_ACTION: the foreground screen must start it (Android's "Do you want to update?" dialog).
 */
data class InstallerResult(val sessionId: Int, val status: Int, val message: String?, val confirmIntent: Intent? = null)

/**
 * Installs an APK through the PackageInstaller session API (no FileProvider, no ACTION_VIEW intent).
 * Android shows its own confirmation; results come back through [InstallResultReceiver].
 */
class ApkInstaller(context: Context) {
    private val app = context.applicationContext

    /** Whether the user has allowed this app to install packages ("Install unknown apps"). */
    fun canInstall(): Boolean = app.packageManager.canRequestPackageInstalls()

    /** Settings screen where the user turns on "Allow from this source" for this app. */
    fun permissionSettingsIntent(): Intent =
        Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${app.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Writes [apk] into a new session and commits it. Returns the session id. */
    suspend fun install(apk: File): Int = withContext(Dispatchers.IO) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(apk.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= 33) setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                FileInputStream(apk).use { input ->
                    session.openWrite("base.apk", 0, apk.length()).use { out ->
                        input.copyTo(out, 64 * 1024)
                        session.fsync(out)
                    }
                }
                val callback = Intent(app, InstallResultReceiver::class.java).setPackage(app.packageName)
                // Must be mutable: the system adds the status extras to this intent.
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pending = PendingIntent.getBroadcast(app, sessionId, callback, flags)
                session.commit(pending.intentSender)
            }
        } catch (t: Throwable) {
            runCatching { installer.abandonSession(sessionId) }
            throw t
        }
        sessionId
    }

    companion object {
        private val _results = MutableSharedFlow<InstallerResult>(extraBufferCapacity = 8)
        /** Process-wide stream of installer results (the receiver has no DI graph of its own). */
        val results: SharedFlow<InstallerResult> = _results.asSharedFlow()
        internal fun publish(result: InstallerResult) { _results.tryEmit(result) }
    }
}

/**
 * Receives PackageInstaller status and forwards it to [ApkInstaller.results]. It deliberately doesn't start the
 * confirmation activity itself (background activity starts are blocked on Android 14+); the Updates screen,
 * which is in the foreground, launches it.
 */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val confirm: Intent? = if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) null
        else if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
        ApkInstaller.publish(InstallerResult(sessionId, status, message, confirm))
    }
}
