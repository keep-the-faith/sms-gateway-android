package pro.ktf.smsgateway.security

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pro.ktf.smsgateway.data.settings.SecretStore
import pro.ktf.smsgateway.testing.testSecretStore
import java.io.File

class TlsCertificateManagerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `generates an EC P-256 self-signed certificate with SAN`() {
        val cert = SelfSignedCertificate.generate("pw".toCharArray(), listOf("192.168.1.42")).certificate
        assertEquals("EC", cert.publicKey.algorithm)
        assertEquals(cert.subjectX500Principal, cert.issuerX500Principal)
        assertTrue(cert.subjectX500Principal.name.startsWith("CN=sms-gateway-"))
        cert.verify(cert.publicKey)
        val sans = cert.subjectAlternativeNames.map { it[1].toString() }
        assertTrue(sans.containsAll(listOf("sms-gateway.local", "192.168.1.42")))
        assertTrue(cert.notAfter.time - System.currentTimeMillis() > 3640L * 24 * 3600 * 1000)
    }

    @Test
    fun `fingerprint and SPKI pin formats`() {
        val material = SelfSignedCertificate.generate("pw".toCharArray())
        assertTrue(Regex("^([0-9A-F]{2}:){31}[0-9A-F]{2}$").matches(material.sha256Fingerprint))
        assertTrue(Regex("^sha256//[A-Za-z0-9+/]{43}=$").matches(material.spkiPin))
        assertTrue(material.toPem().startsWith("-----BEGIN CERTIFICATE-----\n"))
    }

    @Test
    fun `created once, reloaded with the stored password, replaced by regenerate`() = runBlocking {
        val secrets = testSecretStore(tmp.root)
        val dir = File(tmp.root, "tls")
        val first = TlsCertificateManager(dir, secrets).init()
        assertEquals(first.sha256Fingerprint, TlsCertificateManager(dir, secrets).init().sha256Fingerprint)

        val manager = TlsCertificateManager(dir, secrets)
        manager.init()
        val regenerated = manager.regenerate()
        assertNotEquals(first.sha256Fingerprint, regenerated.sha256Fingerprint)
        assertEquals(regenerated.sha256Fingerprint, manager.material.value?.sha256Fingerprint)
        assertEquals(regenerated.sha256Fingerprint, TlsCertificateManager(dir, secrets).init().sha256Fingerprint)
    }

    @Test
    fun `lost password or corrupt file gives a new certificate`() = runBlocking {
        val secrets = testSecretStore(tmp.root)
        val dir = File(tmp.root, "tls")
        val first = TlsCertificateManager(dir, secrets).init()

        secrets.remove(SecretStore.TLS_PASSWORD)
        val afterLostPassword = TlsCertificateManager(dir, secrets).init()
        assertNotEquals(first.sha256Fingerprint, afterLostPassword.sha256Fingerprint)

        File(dir, "gateway.p12").writeText("garbage")
        val afterCorruption = TlsCertificateManager(dir, secrets).init()
        assertNotEquals(afterLostPassword.sha256Fingerprint, afterCorruption.sha256Fingerprint)
    }
}
