package app.keysagain.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionTest {

    @Test fun `parses tags with and without v prefix`() {
        assertEquals(AppVersion(1, 4, 0), AppVersion.parse("v1.4.0"))
        assertEquals(AppVersion(1, 4, 0), AppVersion.parse("1.4.0"))
        assertEquals(AppVersion(0, 2, 0), AppVersion.parse("v0.2"))
        assertEquals(AppVersion(1, 4, 0, AppVersion.PreRelease(AppVersion.Kind.BETA, 2)), AppVersion.parse("v1.4.0-beta.2"))
        assertEquals(AppVersion(2, 0, 0, AppVersion.PreRelease(AppVersion.Kind.RC, 1)), AppVersion.parse("v2.0.0-RC1"))
        assertEquals(AppVersion(1, 0, 0, AppVersion.PreRelease(AppVersion.Kind.ALPHA, 0)), AppVersion.parse("1.0.0-alpha"))
    }

    @Test fun `rejects versions outside the scheme`() {
        listOf("", "v1", "latest", "v1.2.3.4", "v1.2.3-preview.1", "v1.100.0", "v1.2.100", "v1.2.3-beta.32", "v2100.0.0", "nightly-2026-12-06")
            .forEach { assertNull(it, AppVersion.parse(it)) }
    }

    @Test fun `versionCode matches the documented formula and the Gradle hook`() {
        // Same vectors as `./gradlew :app:printKeysagainVersionCode -PkeysagainVersion=...`
        assertEquals(1_040_035L, AppVersion.parse("1.4.0-beta.2")!!.versionCode)
        assertEquals(2_000_099L, AppVersion.parse("2.0.0")!!.versionCode)
        assertEquals(10_099L, AppVersion.parse("0.1.0")!!.versionCode)
        assertEquals(1_040_001L, AppVersion.parse("1.4.0-alpha.0")!!.versionCode)
        assertEquals(1_040_096L, AppVersion.parse("1.4.0-rc.31")!!.versionCode)
        assertEquals(2_099_999_999L, AppVersion.parse("2099.99.99")!!.versionCode)
        assertTrue(AppVersion.parse("2099.99.99")!!.versionCode <= Int.MAX_VALUE)
    }

    @Test fun `ordering - pre-releases sort below their release and above the previous one`() {
        val ordered = listOf("1.3.9", "1.4.0-alpha.0", "1.4.0-alpha.31", "1.4.0-beta.0", "1.4.0-beta.10", "1.4.0-rc.1", "1.4.0", "1.4.1-alpha.0", "1.10.0", "2.0.0")
            .map { AppVersion.parse(it)!! }
        assertEquals(ordered, ordered.shuffled(java.util.Random(7)).sorted())
        ordered.zipWithNext().forEach { (a, b) -> assertTrue("$a < $b", a.versionCode < b.versionCode) }
    }

    @Test fun `round trips through versionCode`() {
        listOf("0.1.0", "1.4.0-beta.2", "3.2.1-rc.7", "1.0.0-alpha.31", "12.34.56").forEach {
            val v = AppVersion.parse(it)!!
            assertEquals(v, AppVersion.fromVersionCode(v.versionCode))
            assertEquals(it, v.toString())
        }
        assertNull(AppVersion.fromVersionCode(1_040_000)) // suffix 0 is never produced
        assertNull(AppVersion.fromVersionCode(1_040_097))
    }
}
