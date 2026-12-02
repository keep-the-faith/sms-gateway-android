package pro.ktf.smsgateway.security

import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Base64

/** TLS key material used by the HTTPS server, plus the values clients need to pin it. */
class TlsMaterial(
    val keyStore: KeyStore,
    val password: CharArray,
    val certificate: X509Certificate,
) {
    /** SHA-256 of the DER certificate, `AB:CD:…` format. */
    val sha256Fingerprint: String =
        sha256(certificate.encoded).joinToString(":") { "%02X".format(it) }

    /** SPKI pin, usable with `curl --pinnedpubkey` and OkHttp `CertificatePinner`. */
    val spkiPin: String =
        "sha256//" + Base64.getEncoder().encodeToString(sha256(certificate.publicKey.encoded))

    fun toPem(): String {
        val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(certificate.encoded)
        return "-----BEGIN CERTIFICATE-----\n$body\n-----END CERTIFICATE-----\n"
    }

    private companion object {
        fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    }
}
