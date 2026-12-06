package app.keysagain.update.install

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import app.keysagain.update.InstalledApp
import app.keysagain.update.Release
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Where the one-tap install is. Drives the button and progress on the Updates screen. */
sealed interface InstallState {
    data object Idle : InstallState
    data class Downloading(val release: Release, val read: Long, val total: Long) : InstallState {
        val fraction: Float get() = if (total > 0) (read.toFloat() / total).coerceIn(0f, 1f) else -1f
    }
    data class Verifying(val release: Release) : InstallState
    /** Verified and ready, but Android needs "Install unknown apps" allowed for this app first. */
    data class NeedsPermission(val release: Release) : InstallState
    data class Installing(val release: Release) : InstallState
    /** Android's confirmation must be shown by the foreground screen; see [UpdateInstallManager.confirmationShown]. */
    data class AwaitingConfirmation(val release: Release, val intent: Intent) : InstallState
    data class Installed(val release: Release) : InstallState
    data class Failed(val release: Release?, val message: String, val canRetry: Boolean = true) : InstallState
}

/**
 * Download → verify (size, SHA-256, package, versionCode, signing certificate) → PackageInstaller.
 * Runs in an app-wide scope so leaving the Updates screen doesn't cancel a download.
 */
class UpdateInstallManager(
    context: Context,
    private val downloader: ApkDownloader,
    private val inspector: ApkInspector,
    private val installer: ApkInstaller,
    private val installed: InstalledApp,
    private val scope: CoroutineScope,
) {
    private val dir = File(context.applicationContext.cacheDir, "updates")
    private val _state = MutableStateFlow<InstallState>(InstallState.Idle)
    val state: StateFlow<InstallState> = _state.asStateFlow()

    @Volatile private var job: Job? = null
    @Volatile private var verified: Pair<Release, File>? = null
    @Volatile private var sessionId: Int = -1

    init {
        scope.launch { ApkInstaller.results.collect(::onInstallerResult) }
        scope.launch(Dispatchers.IO) { cleanStaleDownloads() }
    }

    val canInstallPackages: Boolean get() = installer.canInstall()
    fun permissionSettingsIntent(): Intent = installer.permissionSettingsIntent()

    /** Starts (or resumes) installing [release]. No-op while another install is in flight. */
    fun install(release: Release) {
        if (job?.isActive == true) return
        val asset = release.apk ?: run { _state.value = InstallState.Failed(release, "This release has no APK attached.", canRetry = false); return }
        job = scope.launch {
            try {
                val ready = verified?.takeIf { it.first.versionCode == release.versionCode && it.second.isFile }?.second
                    ?: downloadAndVerify(release, asset.downloadUrl, asset.sizeBytes, asset.sha256)
                    ?: return@launch
                verified = release to ready
                proceed(release, ready)
            } catch (e: CancellationException) {
                _state.value = InstallState.Idle
                throw e
            } catch (e: Exception) {
                _state.value = InstallState.Failed(release, e.message ?: "Something went wrong while updating.")
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        if (_state.value !is InstallState.Installing) _state.value = InstallState.Idle
    }

    /** Call when the app returns to the foreground: continues after the user allowed installs in Settings. */
    fun onResume() {
        val s = _state.value
        if (s is InstallState.NeedsPermission && installer.canInstall()) install(s.release)
    }

    /** The screen launched Android's confirmation dialog; the result arrives through the receiver. */
    fun confirmationShown() {
        val s = _state.value
        if (s is InstallState.AwaitingConfirmation) _state.value = InstallState.Installing(s.release)
    }

    fun dismissError() {
        if (_state.value is InstallState.Failed) _state.value = InstallState.Idle
    }

    private suspend fun downloadAndVerify(release: Release, url: String, size: Long, sha256: String?): File? {
        val file = File(dir, "keysagain-${release.versionCode}.apk")
        _state.value = InstallState.Downloading(release, 0, size)
        downloader.download(url, file, size, sha256) { read, total ->
            // Called at most ~200 times per download; StateFlow conflates for the UI.
            _state.value = InstallState.Downloading(release, read, total)
        }
        _state.value = InstallState.Verifying(release)
        val result = withContext(Dispatchers.IO) {
            ApkVerifier.verify(inspector.inspectArchive(file), installed, inspector.installedSigner(), release.versionCode)
        }
        return when (result) {
            Verification.Ok -> file
            is Verification.Failed -> {
                file.delete()
                _state.value = InstallState.Failed(release, result.reason, canRetry = false)
                null
            }
        }
    }

    private suspend fun proceed(release: Release, apk: File) {
        if (!installer.canInstall()) {
            _state.value = InstallState.NeedsPermission(release)
            return
        }
        _state.value = InstallState.Installing(release)
        sessionId = installer.install(apk)
    }

    private fun onInstallerResult(r: InstallerResult) {
        if (r.sessionId != sessionId && sessionId != -1) return
        val release = when (val s = _state.value) {
            is InstallState.Installing -> s.release
            is InstallState.AwaitingConfirmation -> s.release
            else -> verified?.first
        } ?: return
        _state.value = when (r.status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                r.confirmIntent?.let { InstallState.AwaitingConfirmation(release, it) } ?: InstallState.Installing(release)
            PackageInstaller.STATUS_SUCCESS -> InstallState.Installed(release)
            PackageInstaller.STATUS_FAILURE_ABORTED -> InstallState.Idle // user tapped Cancel; the verified APK is kept for a retry
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                InstallState.Failed(release, "Android refused the update: ${r.message ?: "it conflicts with the installed app"}.", canRetry = false)
            PackageInstaller.STATUS_FAILURE_STORAGE -> InstallState.Failed(release, "Not enough storage to install the update.")
            PackageInstaller.STATUS_FAILURE_BLOCKED -> InstallState.Failed(release, "Installation was blocked by the device (${r.message ?: "policy"}).")
            else -> InstallState.Failed(release, "Install failed: ${r.message ?: "unknown error (${r.status})"}")
        }
    }

    /** Removes downloaded APKs that are no newer than the running app (left over after a successful update). */
    private fun cleanStaleDownloads() {
        dir.listFiles()?.forEach { f ->
            val code = f.name.removePrefix("keysagain-").substringBefore('.').toLongOrNull()
            if (code == null || code <= installed.versionCode || f.name.endsWith(".part")) f.delete()
        }
    }
}
