package app.keysagain.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SigningCertificatesTest {
    private val a = SigningCertificates.sha256Hex("cert-A".toByteArray())
    private val b = SigningCertificates.sha256Hex("cert-B".toByteArray())
    private val c = SigningCertificates.sha256Hex("cert-C".toByteArray())

    @Test fun `sha256 hex is the standard digest`() {
        assertEquals("9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08", SigningCertificates.sha256Hex("test".toByteArray()))
    }

    @Test fun `normalize accepts keytool formatting`() {
        val pretty = SigningCertificates.pretty(a)
        assertTrue(pretty.contains(':'))
        assertEquals(a, SigningCertificates.normalize(pretty))
        assertEquals(a, SigningCertificates.normalize(" ${a.uppercase()} "))
    }

    @Test fun `same single signer matches`() {
        assertEquals(CertificateCheck.Match, SigningCertificates.compare(SignerInfo(setOf(a)), SignerInfo(setOf(SigningCertificates.pretty(a)))))
    }

    @Test fun `different signer is a mismatch`() {
        val r = SigningCertificates.compare(SignerInfo(setOf(a)), SignerInfo(setOf(b)))
        assertTrue(r is CertificateCheck.Mismatch)
    }

    @Test fun `rotated key whose lineage contains the installed signer matches`() {
        assertEquals(CertificateCheck.Match, SigningCertificates.compare(SignerInfo(setOf(a), listOf(a)), SignerInfo(setOf(b), history = listOf(a, b))))
        assertTrue(SigningCertificates.compare(SignerInfo(setOf(a)), SignerInfo(setOf(b), history = listOf(c, b))) is CertificateCheck.Mismatch)
    }

    @Test fun `installed rotated past the candidate's key does not match an old-key apk`() {
        // Installed app already rotated A -> B; an APK still signed only with A is not accepted by this check.
        assertTrue(SigningCertificates.compare(SignerInfo(setOf(b), listOf(a, b)), SignerInfo(setOf(a))) is CertificateCheck.Mismatch)
    }

    @Test fun `multiple signers need an exact set match`() {
        assertEquals(CertificateCheck.Match, SigningCertificates.compare(SignerInfo(setOf(a, b)), SignerInfo(setOf(b, a))))
        assertTrue(SigningCertificates.compare(SignerInfo(setOf(a, b)), SignerInfo(setOf(a))) is CertificateCheck.Mismatch)
        assertTrue(SigningCertificates.compare(SignerInfo(setOf(a)), SignerInfo(setOf(a, b))) is CertificateCheck.Mismatch)
    }

    @Test fun `missing signatures are unverifiable, never a match`() {
        assertTrue(SigningCertificates.compare(SignerInfo(emptySet()), SignerInfo(setOf(a))) is CertificateCheck.Unverifiable)
        assertTrue(SigningCertificates.compare(SignerInfo(setOf(a)), SignerInfo(emptySet())) is CertificateCheck.Unverifiable)
    }

    @Test fun `fromCertificates hashes raw encodings`() {
        val info = SignerInfo.fromCertificates(listOf("cert-A".toByteArray()), listOf("cert-A".toByteArray()))
        assertEquals(setOf(a), info.current)
        assertEquals(listOf(a), info.history)
    }
}
