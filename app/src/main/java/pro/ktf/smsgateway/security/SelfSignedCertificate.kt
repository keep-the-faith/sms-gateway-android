package pro.ktf.smsgateway.security

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import java.util.concurrent.TimeUnit

/** EC P-256 key pair + self-signed X.509 v3 server certificate, in a PKCS#12 key store. Pure JVM. */
object SelfSignedCertificate {
    const val KEY_ALIAS = "gateway"
    const val DNS_NAME = "sms-gateway.local"
    private const val VALIDITY_DAYS = 3650L

    fun generate(password: CharArray, ipAddresses: List<String> = emptyList()): TlsMaterial {
        val keyPair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        }.generateKeyPair()

        val shortId = BigInteger(32, SecureRandom()).toString(16)
        val name = X500Name("CN=sms-gateway-$shortId")
        val now = System.currentTimeMillis()
        // IP addresses are informative only: clients pin the key, the address can change.
        val sanEntries = listOf(GeneralName(GeneralName.dNSName, DNS_NAME)) +
            ipAddresses.map { GeneralName(GeneralName.iPAddress, it) }

        val holder = JcaX509v3CertificateBuilder(
            name,
            BigInteger(64, SecureRandom()).add(BigInteger.ONE),
            Date(now - TimeUnit.DAYS.toMillis(1)),
            Date(now + TimeUnit.DAYS.toMillis(VALIDITY_DAYS)),
            name,
            keyPair.public,
        )
            .addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
            .addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
            .addExtension(Extension.subjectAlternativeName, false, GeneralNames(sanEntries.toTypedArray()))
            .build(JcaContentSignerBuilder("SHA256withECDSA").build(keyPair.private))

        // Re-parse with the platform factory so the certificate object is a standard JCA one.
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(holder.encoded.inputStream()) as X509Certificate

        val keyStore = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(KEY_ALIAS, keyPair.private, password, arrayOf(certificate))
        }
        return TlsMaterial(keyStore, password, certificate)
    }
}
