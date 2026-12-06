package app.keysagain.update

/**
 * A release version as written in git tags: `v1.4.0`, `v1.4.0-beta.2`, `v2.0.0-rc.1`.
 *
 * The Android versionCode is derived from it so the app, the Gradle build (`app/version.gradle.kts`) and the
 * release workflow all agree without a separate counter:
 *
 * ```
 * versionCode = major * 1_000_000 + minor * 10_000 + patch * 100 + suffix
 * suffix      = alpha.N -> 1 + N,  beta.N -> 33 + N,  rc.N -> 65 + N,  final release -> 99      (N in 0..31)
 * ```
 *
 * So every pre-release sorts below its final release, and `1.4.0-rc.3` < `1.4.0` < `1.4.1-alpha.0`.
 * Keep this in sync with `app/version.gradle.kts` (tests pin known values).
 */
data class AppVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: PreRelease? = null,
) : Comparable<AppVersion> {

    enum class Kind(val id: String, val base: Int) { ALPHA("alpha", 1), BETA("beta", 33), RC("rc", 65) }

    data class PreRelease(val kind: Kind, val number: Int)

    init {
        require(major in 0..MAX_MAJOR) { "major $major out of range 0..$MAX_MAJOR" }
        require(minor in 0..MAX_MINOR) { "minor $minor out of range 0..$MAX_MINOR" }
        require(patch in 0..MAX_PATCH) { "patch $patch out of range 0..$MAX_PATCH" }
        if (preRelease != null) require(preRelease.number in 0..MAX_PRE_NUMBER) { "pre-release number ${preRelease.number} out of range 0..$MAX_PRE_NUMBER" }
    }

    val isPreRelease: Boolean get() = preRelease != null

    val versionCode: Long
        get() = major * 1_000_000L + minor * 10_000L + patch * 100L + (preRelease?.let { it.kind.base + it.number } ?: FINAL_SUFFIX)

    override fun compareTo(other: AppVersion): Int = versionCode.compareTo(other.versionCode)

    override fun toString(): String = buildString {
        append(major).append('.').append(minor).append('.').append(patch)
        preRelease?.let { append('-').append(it.kind.id).append('.').append(it.number) }
    }

    companion object {
        const val MAX_MAJOR = 2099
        const val MAX_MINOR = 99
        const val MAX_PATCH = 99
        const val MAX_PRE_NUMBER = 31
        private const val FINAL_SUFFIX = 99

        private val PATTERN = Regex("""^[vV]?(\d{1,4})\.(\d{1,2})(?:\.(\d{1,2}))?(?:-(alpha|beta|rc)(?:\.?(\d{1,2}))?)?$""", RegexOption.IGNORE_CASE)

        /** Parses a tag or version name; returns null for anything outside the scheme above. */
        fun parse(text: String): AppVersion? {
            val m = PATTERN.matchEntire(text.trim()) ?: return null
            val (maj, min, pat, kind, num) = m.destructured
            val major = maj.toInt()
            val minor = min.toInt()
            val patch = pat.ifEmpty { "0" }.toInt()
            if (major > MAX_MAJOR || minor > MAX_MINOR || patch > MAX_PATCH) return null
            val pre = if (kind.isEmpty()) null else {
                val n = num.ifEmpty { "0" }.toInt()
                if (n > MAX_PRE_NUMBER) return null
                PreRelease(Kind.entries.first { it.id.equals(kind, ignoreCase = true) }, n)
            }
            return AppVersion(major, minor, patch, pre)
        }

        /** Inverse of [versionCode]; null when [code] could not have been produced by the scheme. */
        fun fromVersionCode(code: Long): AppVersion? {
            if (code < 0) return null
            val suffix = (code % 100).toInt()
            val patch = ((code / 100) % 100).toInt()
            val minor = ((code / 10_000) % 100).toInt()
            val major = (code / 1_000_000).toInt()
            if (major > MAX_MAJOR) return null
            val pre = when (suffix) {
                FINAL_SUFFIX -> null
                in Kind.RC.base..Kind.RC.base + MAX_PRE_NUMBER -> PreRelease(Kind.RC, suffix - Kind.RC.base)
                in Kind.BETA.base..Kind.BETA.base + MAX_PRE_NUMBER -> PreRelease(Kind.BETA, suffix - Kind.BETA.base)
                in Kind.ALPHA.base..Kind.ALPHA.base + MAX_PRE_NUMBER -> PreRelease(Kind.ALPHA, suffix - Kind.ALPHA.base)
                else -> return null
            }
            return AppVersion(major, minor, patch, pre)
        }
    }
}
