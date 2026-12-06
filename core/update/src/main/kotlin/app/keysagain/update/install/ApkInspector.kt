package app.keysagain.update.install

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import app.keysagain.update.InstalledApp
import app.keysagain.update.SignerInfo
import java.io.File

/** Reads package name, version and signing certificates from the installed app and from APK files. */
class ApkInspector(context: Context) {
    private val app = context.applicationContext
    private val pm: PackageManager = app.packageManager

    fun installedApp(): InstalledApp {
        val info = packageInfo(app.packageName, 0)
        return InstalledApp(
            packageName = app.packageName,
            versionName = info.versionName ?: "?",
            versionCode = info.longVersionCode,
            isDebuggable = (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
        )
    }

    fun installedSigner(): SignerInfo = signerOf(packageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES))

    /** Null when the file isn't a parseable APK. */
    fun inspectArchive(apk: File): ApkInfo? {
        val info = archiveInfo(apk, PackageManager.GET_SIGNING_CERTIFICATES) ?: return null
        var signer = signerOf(info)
        if (signer.current.isEmpty()) {
            // Some Android 10/11 builds return no signingInfo for archives; the legacy field still works there.
            @Suppress("DEPRECATION")
            val legacy = archiveInfo(apk, PackageManager.GET_SIGNATURES)?.signatures
            if (!legacy.isNullOrEmpty()) signer = SignerInfo.fromCertificates(legacy.map { it.toByteArray() })
        }
        return ApkInfo(info.packageName, info.longVersionCode, info.versionName, signer)
    }

    private fun signerOf(info: PackageInfo): SignerInfo {
        val si = info.signingInfo ?: return SignerInfo(emptySet())
        val current = si.apkContentsSigners.orEmpty().map { it.toByteArray() }
        return if (si.hasMultipleSigners()) {
            SignerInfo.fromCertificates(current, multipleSigners = true)
        } else {
            SignerInfo.fromCertificates(current, si.signingCertificateHistory.orEmpty().map { it.toByteArray() }, multipleSigners = false)
        }
    }

    private fun packageInfo(pkg: String, flags: Int): PackageInfo =
        if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
        else @Suppress("DEPRECATION") pm.getPackageInfo(pkg, flags)

    private fun archiveInfo(apk: File, flags: Int): PackageInfo? =
        if (Build.VERSION.SDK_INT >= 33) pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        else @Suppress("DEPRECATION") pm.getPackageArchiveInfo(apk.absolutePath, flags)
}
