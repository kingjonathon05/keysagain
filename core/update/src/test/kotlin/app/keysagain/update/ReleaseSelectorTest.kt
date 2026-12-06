package app.keysagain.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReleaseSelectorTest {

    private fun rel(tag: String, pre: Boolean = AppVersion.parse(tag)!!.isPreRelease, apk: Boolean = true): Release {
        val v = AppVersion.parse(tag)!!
        return Release(tag, v, v.versionCode, tag, "", pre, false, null, "https://example/$tag", if (apk) ApkAsset("a.apk", "https://example/a.apk", 1, null) else null)
    }

    private val releases = listOf(
        rel("v1.5.0-beta.1"),
        rel("v1.4.0"),
        rel("v1.4.0-beta.3"),
        rel("v1.3.0"),
        rel("v1.2.0", apk = false),
        rel("v1.1.0"),
    )

    @Test fun `stable channel hides pre-releases`() {
        assertEquals(listOf("v1.4.0", "v1.3.0", "v1.2.0", "v1.1.0"), ReleaseSelector.visible(releases, ReleaseChannel.STABLE).map { it.tag })
        assertEquals("v1.4.0", ReleaseSelector.latest(releases, ReleaseChannel.STABLE)!!.tag)
    }

    @Test fun `beta channel includes pre-releases`() {
        assertEquals(6, ReleaseSelector.visible(releases, ReleaseChannel.BETA).size)
        assertEquals("v1.5.0-beta.1", ReleaseSelector.latest(releases, ReleaseChannel.BETA)!!.tag)
    }

    @Test fun `update is offered only when newer than installed`() {
        val installed130 = AppVersion.parse("1.3.0")!!.versionCode
        assertEquals("v1.4.0", ReleaseSelector.update(releases, ReleaseChannel.STABLE, installed130)!!.tag)
        assertEquals("v1.5.0-beta.1", ReleaseSelector.update(releases, ReleaseChannel.BETA, installed130)!!.tag)
        assertNull(ReleaseSelector.update(releases, ReleaseChannel.STABLE, AppVersion.parse("1.4.0")!!.versionCode))
    }

    @Test fun `a beta user moving to stable gets the final release once it is newer`() {
        val installedBeta = AppVersion.parse("1.4.0-beta.3")!!.versionCode
        assertEquals("v1.4.0", ReleaseSelector.update(releases, ReleaseChannel.STABLE, installedBeta)!!.tag)
        val betaOnTopOfStable = AppVersion.parse("1.5.0-beta.1")!!.versionCode
        assertNull(ReleaseSelector.update(releases, ReleaseChannel.STABLE, betaOnTopOfStable))
    }

    @Test fun `latest ignores releases without an apk`() {
        val onlyNoApk = listOf(rel("v9.0.0", apk = false), rel("v1.0.0"))
        assertEquals("v1.0.0", ReleaseSelector.latest(onlyNoApk, ReleaseChannel.STABLE)!!.tag)
    }

    @Test fun `rollback lists older installable releases on the channel, newest first`() {
        val installed = AppVersion.parse("1.4.0")!!.versionCode
        assertEquals(listOf("v1.3.0", "v1.1.0"), ReleaseSelector.older(releases, ReleaseChannel.STABLE, installed).map { it.tag })
        assertEquals(listOf("v1.4.0-beta.3", "v1.3.0", "v1.1.0"), ReleaseSelector.older(releases, ReleaseChannel.BETA, installed).map { it.tag })
    }

    @Test fun `installed release is found on any channel`() {
        assertEquals("v1.4.0-beta.3", ReleaseSelector.installed(releases, AppVersion.parse("1.4.0-beta.3")!!.versionCode)!!.tag)
        assertNull(ReleaseSelector.installed(releases, 1))
    }
}
