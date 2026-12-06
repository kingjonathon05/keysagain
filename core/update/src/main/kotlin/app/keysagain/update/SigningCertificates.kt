package app.keysagain.update

import java.security.MessageDigest

/**
 * Signing identity of an app or APK, as SHA-256 digests of its X.509 signing certificates.
 *
 * @property current digests of the certificate(s) that sign the APK contents now.
 * @property history the rotation lineage (original first, current last) when the APK uses key rotation (APK
 *   signature scheme v3); empty when unknown or not rotated.
 * @property multipleSigners true when the APK is signed by more than one signer (no rotation possible then).
 */
data class SignerInfo(
    val current: Set<String>,
    val history: List<String> = emptyList(),
    val multipleSigners: Boolean = current.size > 1,
) {
    companion object {
        /** Builds a [SignerInfo] from raw certificate encodings (`Signature.toByteArray()`). */
        fun fromCertificates(current: List<ByteArray>, history: List<ByteArray> = emptyList(), multipleSigners: Boolean = current.size > 1) =
            SignerInfo(current.mapTo(LinkedHashSet()) { SigningCertificates.sha256Hex(it) }, history.map { SigningCertificates.sha256Hex(it) }, multipleSigners)
    }
}

sealed interface CertificateCheck {
    /** Same signer (or a rotated key whose lineage includes the installed signer). Safe to hand to the installer. */
    data object Match : CertificateCheck

    /** Signed by someone else. Android would refuse the update anyway; we refuse earlier with a clear message. */
    data class Mismatch(val installed: Set<String>, val candidate: Set<String>) : CertificateCheck

    /** Signature could not be read. Treated as a failure: an update is never installed unverified. */
    data class Unverifiable(val reason: String) : CertificateCheck
}

object SigningCertificates {

    private val HEX = "0123456789abcdef".toCharArray()

    /** Lower-case hex SHA-256 of [bytes]. */
    fun sha256Hex(bytes: ByteArray): String = toHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0F]
        }
        return String(out)
    }

    /** Normalises digests written as `AB:CD:...`, with spaces, or upper-case, to plain lower-case hex. */
    fun normalize(digest: String): String = buildString(digest.length) {
        for (c in digest) if (c != ':' && !c.isWhitespace()) append(c.lowercaseChar())
    }

    /** Formats a digest the way `keytool` / `apksigner` print it (`AB:CD:...`), for display. */
    fun pretty(digest: String): String = normalize(digest).uppercase().chunked(2).joinToString(":")

    /**
     * Decides whether a downloaded APK may replace the installed app. Mirrors Android's own rule for updates:
     * - multiple signers: the candidate's signer set must equal the installed set exactly;
     * - single signer: the candidate's current certificate must equal the installed one, or the candidate's
     *   rotation history must contain the installed certificate (a legitimate key rotation).
     */
    fun compare(installed: SignerInfo, candidate: SignerInfo): CertificateCheck {
        val inst = installed.current.mapTo(HashSet()) { normalize(it) }
        val cand = candidate.current.mapTo(HashSet()) { normalize(it) }
        if (inst.isEmpty()) return CertificateCheck.Unverifiable("The installed app's signature could not be read.")
        if (cand.isEmpty()) return CertificateCheck.Unverifiable("The downloaded APK is unsigned or its signature could not be read.")
        if (installed.multipleSigners || candidate.multipleSigners || inst.size > 1 || cand.size > 1) {
            return if (inst == cand) CertificateCheck.Match else CertificateCheck.Mismatch(inst, cand)
        }
        if (inst == cand) return CertificateCheck.Match
        val lineage = candidate.history.mapTo(HashSet()) { normalize(it) }
        return if (inst.single() in lineage) CertificateCheck.Match else CertificateCheck.Mismatch(inst, cand)
    }
}
