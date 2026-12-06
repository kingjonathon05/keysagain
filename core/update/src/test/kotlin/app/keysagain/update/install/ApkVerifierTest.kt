package app.keysagain.update.install

import app.keysagain.update.InstalledApp
import app.keysagain.update.SignerInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkVerifierTest {
    private val key = SignerInfo(setOf("aa".repeat(32)))
    private val otherKey = SignerInfo(setOf("bb".repeat(32)))
    private val installed = InstalledApp("app.keysagain", "1.3.0", 1_030_099)

    private fun apk(pkg: String = "app.keysagain", code: Long = 1_040_099, signer: SignerInfo = key) = ApkInfo(pkg, code, "1.4.0", signer)

    @Test fun `matching update passes`() {
        assertEquals(Verification.Ok, ApkVerifier.verify(apk(), installed, key, 1_040_099))
    }

    @Test fun `rejects unreadable apk, wrong package, wrong version, downgrade and foreign key`() {
        assertTrue(ApkVerifier.verify(null, installed, key, 1_040_099) is Verification.Failed)
        assertTrue(ApkVerifier.verify(apk(pkg = "com.evil"), installed, key, 1_040_099) is Verification.Failed)
        assertTrue(ApkVerifier.verify(apk(code = 1_040_098), installed, key, 1_040_099) is Verification.Failed)
        assertTrue(ApkVerifier.verify(apk(code = 1_020_099), installed, key, 1_020_099) is Verification.Failed)
        val foreign = ApkVerifier.verify(apk(signer = otherKey), installed, key, 1_040_099)
        assertTrue(foreign is Verification.Failed && foreign.reason.contains("different key"))
    }

    @Test fun `debug builds get an explanation`() {
        val r = ApkVerifier.verify(apk(signer = otherKey), installed.copy(isDebuggable = true), key, 1_040_099)
        assertTrue(r is Verification.Failed && r.reason.contains("debug build"))
    }
}
