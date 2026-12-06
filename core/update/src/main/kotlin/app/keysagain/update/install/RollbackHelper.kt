package app.keysagain.update.install

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import app.keysagain.update.Release

/**
 * The downgrade-safe rollback path. Android refuses to install a lower versionCode over a newer one (only
 * `adb install -d` on debuggable builds can), so rolling back means: save the older APK somewhere that survives an
 * uninstall (public Downloads, via DownloadManager), uninstall Keys Again, then open the saved APK.
 */
class RollbackHelper(context: Context) {
    private val app = context.applicationContext

    /** Queues the older APK into Downloads. Returns the DownloadManager id, or null if the release has no APK. */
    fun downloadToDownloads(release: Release): Long? {
        val apk = release.apk ?: return null
        val dm = app.getSystemService(DownloadManager::class.java) ?: return null
        val request = DownloadManager.Request(Uri.parse(apk.downloadUrl))
            .setTitle("Keys Again ${release.version}")
            .setDescription("Older version, saved for rollback")
            .setMimeType(APK_MIME)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, apk.name)
        return dm.enqueue(request)
    }

    /** Opens the system Downloads list, where the saved APK can be tapped after uninstalling. */
    fun viewDownloadsIntent(): Intent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** App info screen, which has the Uninstall button. */
    fun appSettingsIntent(): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    companion object {
        const val APK_MIME = "application/vnd.android.package-archive"
    }
}
