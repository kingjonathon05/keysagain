package app.keysagain.update.install

import app.keysagain.update.CertificateCheck
import app.keysagain.update.InstalledApp
import app.keysagain.update.SignerInfo
import app.keysagain.update.SigningCertificates

/** What PackageManager says about a downloaded APK. */
data class ApkInfo(val packageName: String, val versionCode: Long, val versionName: String?, val signer: SignerInfo)

sealed interface Verification {
    data object Ok : Verification
    data class Failed(val reason: String) : Verification
}

/** The checks run on a downloaded APK before it is handed to PackageInstaller. Pure, so it is unit-tested. */
object ApkVerifier {
    fun verify(
        apk: ApkInfo?,
        installed: InstalledApp,
        installedSigner: SignerInfo,
        expectedVersionCode: Long,
        allowDowngrade: Boolean = false,
    ): Verification {
        if (apk == null) return Verification.Failed("The download isn't a valid APK.")
        if (apk.packageName != installed.packageName) {
            return Verification.Failed("The APK is for a different app (${apk.packageName}).")
        }
        if (apk.versionCode != expectedVersionCode) {
            return Verification.Failed("The APK's version (${apk.versionCode}) doesn't match the release ($expectedVersionCode).")
        }
        if (!allowDowngrade && apk.versionCode <= installed.versionCode) {
            return Verification.Failed("The APK isn't newer than the installed version.")
        }
        return when (val c = SigningCertificates.compare(installedSigner, apk.signer)) {
            CertificateCheck.Match -> Verification.Ok
            is CertificateCheck.Unverifiable -> Verification.Failed(c.reason)
            is CertificateCheck.Mismatch -> Verification.Failed(
                buildString {
                    append("The APK is signed with a different key, so it isn't from the same publisher as this app.")
                    if (installed.isDebuggable) append(" This is a debug build: release APKs can only be installed after uninstalling it.")
                    append("\nInstalled: ").append(c.installed.joinToString { SigningCertificates.pretty(it).take(23) + "…" })
                    append("\nDownloaded: ").append(c.candidate.joinToString { SigningCertificates.pretty(it).take(23) + "…" })
                },
            )
        }
    }
}
