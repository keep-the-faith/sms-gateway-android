package pro.ktf.smsgateway.api

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pro.ktf.smsgateway.api.docs.OpenApiSpec
import pro.ktf.smsgateway.api.routes.DocsConfig
import pro.ktf.smsgateway.security.SelfSignedCertificate
import pro.ktf.smsgateway.security.TlsMaterial
import pro.ktf.smsgateway.testing.FakePrototypeBackend
import pro.ktf.smsgateway.testing.TestMessaging
import java.net.ServerSocket
import java.net.URI
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.X509TrustManager

/** Ktor Netty + self-signed certificate + SPKI pinning, on the host JVM. */
class ApiServerTlsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val apiKey = "gw_test"
    private val port = ServerSocket(0).use { it.localPort }
    private lateinit var tls: TlsMaterial
    private lateinit var server: ApiServer

    private fun start(): Long {
        tls = SelfSignedCertificate.generate("pw".toCharArray(), listOf("127.0.0.1"))
        val docs = DocsConfig(OpenApiSpec.fromResources(), { null }) { true }
        server = ApiServer(tls, port, host = "127.0.0.1") {
            gatewayModule(TestMessaging(tmp.root).api({ it == apiKey }, docs, FakePrototypeBackend))
        }
        return server.start()
    }

    @After
    fun tearDown() {
        if (::server.isInitialized) server.stop()
    }

    @Test
    fun `serves HTTPS with bearer auth and a pinnable key`() {
        val startupMs = start()
        println("Netty HTTPS startup on host JVM: $startupMs ms")

        assertEquals(401, request("/proto/status", tls.spkiPin, key = null).first)
        assertEquals(401, request("/proto/status", tls.spkiPin, key = "wrong").first)
        val (code, body) = request("/proto/status", tls.spkiPin, key = apiKey)
        assertEquals(200, code)
        assertTrue(body, body.contains("\"fake\":true"))
        val (smsCode, smsBody) = request("/v1/sms", tls.spkiPin, apiKey, """{"to":"+33600000000","text":"hi"}""")
        assertEquals(202, smsCode)
        assertTrue(smsBody, smsBody.contains("\"status\":\"queued\""))
        assertEquals(400, request("/v1/sms", tls.spkiPin, apiKey, """{"to":"+33600000000","text":""}""").first)
    }

    @Test(expected = SSLHandshakeException::class)
    fun `client pinning rejects a different key`() {
        start()
        request("/openapi.json", "sha256//" + Base64.getEncoder().encodeToString(ByteArray(32)), key = null)
    }

    @Test
    fun `curl pinnedpubkey accepts the pin, TLS 1_1 is refused`() {
        assumeTrue("curl not available", runCatching { ProcessBuilder("curl", "--version").start().waitFor() == 0 }.getOrDefault(false))
        start()
        val url = "https://127.0.0.1:$port/proto/status"
        val ok = curl("-sk", "--pinnedpubkey", tls.spkiPin, "-H", "Authorization: Bearer $apiKey", "-o", "/dev/null", "-w", "%{http_code}", url)
        assertEquals("200", ok.second)
        val badPin = curl("-sk", "--pinnedpubkey", "sha256//" + Base64.getEncoder().encodeToString(ByteArray(32)), url)
        assertEquals(90, badPin.first) // CURLE_SSL_PINNEDPUBKEYNOTMATCH
        val tls11 = curl("-sk", "--tlsv1.0", "--tls-max", "1.1", url)
        assertTrue("TLS 1.1 must fail, curl exit=${tls11.first}", tls11.first != 0)
    }

    private fun curl(vararg args: String): Pair<Int, String> {
        val process = ProcessBuilder(listOf("curl") + args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor(20, TimeUnit.SECONDS))
        return process.exitValue() to output.trim()
    }

    private fun request(path: String, pin: String, key: String?, json: String? = null): Pair<Int, String> {
        val connection = URI("https://127.0.0.1:$port$path").toURL().openConnection() as HttpsURLConnection
        connection.sslSocketFactory = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(PinningTrustManager(pin)), null)
        }.socketFactory
        connection.hostnameVerifier = { _, _ -> true } // the pin is the identity check, not the host name
        key?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
        if (json != null) {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(json.toByteArray()) }
        }
        val code = connection.responseCode
        val stream = if (code < 400) connection.inputStream else connection.errorStream
        return code to (stream?.bufferedReader()?.readText() ?: "")
    }

    private class PinningTrustManager(private val pin: String) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            val spki = MessageDigest.getInstance("SHA-256").digest(chain[0].publicKey.encoded)
            if ("sha256//" + Base64.getEncoder().encodeToString(spki) != pin) {
                throw java.security.cert.CertificateException("SPKI pin mismatch")
            }
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
