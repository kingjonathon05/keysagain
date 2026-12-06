package app.keysagain.update

/** Trimmed copies of real GitHub "list releases" responses. */
object Fixtures {
    const val SHA = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"

    fun release(
        tag: String,
        prerelease: Boolean = false,
        draft: Boolean = false,
        body: String = "## Changes\\n- Something",
        assets: String = apk(tag),
        publishedAt: String = "2026-12-01T10:00:00Z",
    ) = """
        {
          "url": "https://api.github.com/repos/kingjonathon05/keysagain/releases/1",
          "html_url": "https://github.com/kingjonathon05/keysagain/releases/tag/$tag",
          "id": 1,
          "author": { "login": "kingjonathon05", "id": 1 },
          "tag_name": "$tag",
          "target_commitish": "main",
          "name": "Keys Again ${tag.removePrefix("v")}",
          "draft": $draft,
          "immutable": false,
          "prerelease": $prerelease,
          "created_at": "2026-12-01T09:58:00Z",
          "published_at": ${if (publishedAt.isEmpty()) "null" else "\"$publishedAt\""},
          "assets": [$assets],
          "tarball_url": "https://api.github.com/repos/kingjonathon05/keysagain/tarball/$tag",
          "body": "$body"
        }
    """.trimIndent()

    fun apk(tag: String, name: String? = null, digest: String? = "sha256:$SHA", size: Long = 23_456_789) = """
        {
          "url": "https://api.github.com/repos/kingjonathon05/keysagain/releases/assets/9",
          "id": 9,
          "name": "${name ?: "keysagain-${tag.removePrefix("v")}.apk"}",
          "label": "",
          "content_type": "application/vnd.android.package-archive",
          "state": "uploaded",
          "size": $size,
          "digest": ${digest?.let { "\"$it\"" } ?: "null"},
          "download_count": 3,
          "browser_download_url": "https://github.com/kingjonathon05/keysagain/releases/download/$tag/${name ?: "keysagain-${tag.removePrefix("v")}.apk"}"
        }
    """.trimIndent()

    fun list(vararg releases: String) = releases.joinToString(",\n", "[", "]")
}
