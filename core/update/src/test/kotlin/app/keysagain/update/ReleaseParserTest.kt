package app.keysagain.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseParserTest {

    @Test fun `parses a GitHub releases list newest first`() {
        val json = Fixtures.list(
            Fixtures.release("v1.3.0"),
            Fixtures.release("v1.4.0-beta.1", prerelease = true),
            Fixtures.release("v1.2.0"),
        )
        val releases = ReleaseParser.parse(json)
        assertEquals(listOf("v1.4.0-beta.1", "v1.3.0", "v1.2.0"), releases.map { it.tag })
        val r = releases[1]
        assertEquals(AppVersion(1, 3, 0), r.version)
        assertEquals(1_030_099L, r.versionCode)
        assertEquals("Keys Again 1.3.0", r.title)
        assertFalse(r.isPreRelease)
        assertEquals(1_796_119_200_000L, r.publishedAtEpochMs)
        assertEquals("https://github.com/kingjonathon05/keysagain/releases/tag/v1.3.0", r.pageUrl)
        val apk = r.apk!!
        assertEquals("keysagain-1.3.0.apk", apk.name)
        assertEquals(23_456_789L, apk.sizeBytes)
        assertEquals(Fixtures.SHA, apk.sha256)
        assertTrue(apk.downloadUrl.endsWith("/download/v1.3.0/keysagain-1.3.0.apk"))
        assertTrue(releases[0].isPreRelease)
    }

    @Test fun `versionCode and checksum come from body markers, which are hidden from the notes`() {
        val body = "## Changes\\n- Faster scoring\\n\\n<!-- keysagain:versionCode=1030077 -->\\n<!-- keysagain:sha256=${Fixtures.SHA.uppercase()} -->"
        val r = ReleaseParser.parse(Fixtures.list(Fixtures.release("v1.3.0", body = body, assets = Fixtures.apk("v1.3.0", digest = null)))).single()
        assertEquals(1_030_077L, r.versionCode)
        assertEquals(Fixtures.SHA, r.apk!!.sha256)
        assertEquals("## Changes\n- Faster scoring", r.notes)
    }

    @Test fun `versionCode falls back to the asset name`() {
        val r = ReleaseParser.parse(Fixtures.list(Fixtures.release("v1.3.0", assets = Fixtures.apk("v1.3.0", name = "keysagain-1.3.0-vc1030042.apk")))).single()
        assertEquals(1_030_042L, r.versionCode)
    }

    @Test fun `skips drafts and tags outside the version scheme, tolerates missing fields`() {
        val json = Fixtures.list(
            Fixtures.release("v1.3.0", draft = true),
            Fixtures.release("nightly"),
            Fixtures.release("v1.1.0", assets = "", publishedAt = ""),
            """{"tag_name":"v1.0.0","body":null,"name":null}""",
        )
        val releases = ReleaseParser.parse(json)
        assertEquals(listOf("v1.1.0", "v1.0.0"), releases.map { it.tag })
        assertNull(releases[0].apk)
        assertNull(releases[0].publishedAtEpochMs)
        assertEquals("Keys Again 1.0.0", releases[1].title)
        assertEquals("", releases[1].notes)
    }

    @Test fun `semver pre-release counts as pre-release even if GitHub flag is off`() {
        val r = ReleaseParser.parse(Fixtures.list(Fixtures.release("v2.0.0-rc.1", prerelease = false))).single()
        assertTrue(r.isPreRelease)
    }

    @Test fun `prefers our apk over other assets and ignores partial uploads`() {
        val other = Fixtures.apk("v1.0.0", name = "debug-tools.apk")
        val partial = Fixtures.apk("v1.0.0", name = "keysagain-1.0.0-x.apk").replace("\"uploaded\"", "\"starter\"")
        val ours = Fixtures.apk("v1.0.0")
        val r = ReleaseParser.parse(Fixtures.list(Fixtures.release("v1.0.0", assets = "$other,$partial,$ours"))).single()
        assertEquals("keysagain-1.0.0.apk", r.apk!!.name)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `malformed JSON throws`() {
        ReleaseParser.parse("""{"message":"Not Found"}""")
    }
}
