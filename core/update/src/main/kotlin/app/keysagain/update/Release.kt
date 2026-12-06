package app.keysagain.update

/** The GitHub repository releases are published to. The repo is public, so no token is ever needed. */
data class GitHubRepo(val owner: String, val name: String) {
    val releasesPage: String get() = "https://github.com/$owner/$name/releases"

    companion object {
        val KEYS_AGAIN = GitHubRepo("kingjonathon05", "keysagain")
    }
}

/** Which releases the user wants: only final releases, or pre-releases too (the beta channel). */
enum class ReleaseChannel { STABLE, BETA }

/** The APK attached to a release. [sha256] is lower-case hex when GitHub or the release body publishes one. */
data class ApkAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256: String?,
)

/** One GitHub release, already mapped onto the app's version scheme. */
data class Release(
    val tag: String,
    val version: AppVersion,
    val versionCode: Long,
    val title: String,
    /** Release notes as Markdown, with the machine-readable `<!-- keysagain:... -->` markers removed. */
    val notes: String,
    val isPreRelease: Boolean,
    val isDraft: Boolean,
    val publishedAtEpochMs: Long?,
    val pageUrl: String,
    val apk: ApkAsset?,
)

/** The running app, as reported by PackageManager. */
data class InstalledApp(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    /** Debug builds are signed with the debug key, so release APKs can never install over them. */
    val isDebuggable: Boolean = false,
)
