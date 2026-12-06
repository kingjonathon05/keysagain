package app.keysagain.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Parses the GitHub "list releases" JSON (`GET /repos/{owner}/{repo}/releases`) into [Release]s.
 *
 * The release workflow writes two hidden markers into each release body:
 * `<!-- keysagain:versionCode=1040033 -->` and `<!-- keysagain:sha256=<hex> -->`, and names the APK
 * `keysagain-<version>-vc<versionCode>.apk`. The versionCode is taken from the body marker first, then the
 * asset name, then computed from the tag. The APK checksum comes from GitHub's own asset `digest` field when
 * present, else from the body marker.
 */
object ReleaseParser {

    @Serializable
    internal data class GhRelease(
        @SerialName("tag_name") val tagName: String,
        val name: String? = null,
        val body: String? = null,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        @SerialName("published_at") val publishedAt: String? = null,
        @SerialName("html_url") val htmlUrl: String = "",
        val assets: List<GhAsset> = emptyList(),
    )

    @Serializable
    internal data class GhAsset(
        val name: String,
        @SerialName("browser_download_url") val downloadUrl: String,
        val size: Long = 0,
        @SerialName("content_type") val contentType: String? = null,
        val state: String? = null,
        val digest: String? = null,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
    }

    private val VERSION_CODE_MARKER = Regex("""<!--\s*keysagain:versionCode\s*=\s*(\d+)\s*-->""")
    private val SHA256_MARKER = Regex("""<!--\s*keysagain:sha256\s*=\s*([0-9a-fA-F]{64})\s*-->""")
    private val ASSET_VERSION_CODE = Regex("""-vc(\d+)\.apk$""", RegexOption.IGNORE_CASE)
    private val HTML_COMMENT = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
    private val SHA256_DIGEST = Regex("""^sha256:([0-9a-fA-F]{64})$""")

    /**
     * Parses a releases array. Releases whose tag isn't a valid app version, and drafts, are skipped.
     * Result is sorted newest (highest versionCode) first.
     * @throws kotlinx.serialization.SerializationException / IllegalArgumentException on malformed JSON.
     */
    fun parse(raw: String): List<Release> =
        json.decodeFromString<List<GhRelease>>(raw)
            .mapNotNull(::toRelease)
            .sortedByDescending { it.versionCode }

    internal fun toRelease(gh: GhRelease): Release? {
        if (gh.draft) return null
        val version = AppVersion.parse(gh.tagName) ?: return null
        val body = gh.body.orEmpty()
        val apkAsset = pickApk(gh.assets)
        val versionCode = VERSION_CODE_MARKER.find(body)?.groupValues?.get(1)?.toLongOrNull()
            ?: apkAsset?.let { ASSET_VERSION_CODE.find(it.name)?.groupValues?.get(1)?.toLongOrNull() }
            ?: version.versionCode
        val sha = apkAsset?.digest?.let { SHA256_DIGEST.matchEntire(it.trim())?.groupValues?.get(1) }
            ?: SHA256_MARKER.find(body)?.groupValues?.get(1)
        return Release(
            tag = gh.tagName,
            version = version,
            versionCode = versionCode,
            title = gh.name?.takeIf { it.isNotBlank() } ?: "Keys Again $version",
            notes = body.replace(HTML_COMMENT, "").replace("\r\n", "\n").trim(),
            isPreRelease = gh.prerelease || version.isPreRelease,
            isDraft = false,
            publishedAtEpochMs = gh.publishedAt?.let(::parseInstant),
            pageUrl = gh.htmlUrl,
            apk = apkAsset?.let { ApkAsset(it.name, it.downloadUrl, it.size, sha?.lowercase()) },
        )
    }

    /** Prefers our own `keysagain-*.apk` naming; otherwise any uploaded `.apk`. Ignores half-uploaded assets. */
    private fun pickApk(assets: List<GhAsset>): GhAsset? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) && (it.state == null || it.state == "uploaded") }
        return apks.firstOrNull { it.name.startsWith("keysagain", ignoreCase = true) } ?: apks.firstOrNull()
    }

    private fun parseInstant(s: String): Long? = try {
        Instant.parse(s).toEpochMilli()
    } catch (_: DateTimeParseException) {
        null
    }
}
