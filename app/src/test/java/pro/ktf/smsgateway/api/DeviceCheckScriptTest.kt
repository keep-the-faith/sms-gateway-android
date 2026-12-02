package pro.ktf.smsgateway.api

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pro.ktf.smsgateway.api.docs.OpenApiSpec
import pro.ktf.smsgateway.api.routes.DocsConfig
import pro.ktf.smsgateway.messaging.MessageState
import pro.ktf.smsgateway.security.SelfSignedCertificate
import pro.ktf.smsgateway.testing.TestMessaging
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

/** Runs `tools/device-check.sh` against the real HTTPS server on the host, with a working fake queue. */
class DeviceCheckScriptTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var server: ApiServer? = null

    @After
    fun tearDown() {
        scope.cancel()
        server?.stop()
    }

    private fun available(vararg command: String) =
        runCatching { ProcessBuilder(*command).redirectErrorStream(true).start().waitFor(10, TimeUnit.SECONDS) }.getOrDefault(false)

    @Test
    fun `device-check script passes against the gateway`() {
        val script = File("../tools/device-check.sh").takeIf { it.exists() } ?: File("tools/device-check.sh")
        assumeTrue("bash, curl and python3 needed", available("bash", "--version") && available("curl", "--version") && available("python3", "--version"))

        val app = TestMessaging(tmp.root).apply { settings = settings.copy(sendDelayMs = 0) }
        val tls = SelfSignedCertificate.generate("pw".toCharArray(), listOf("127.0.0.1"))
        val port = ServerSocket(0).use { it.localPort }
        server = ApiServer(tls, port, host = "127.0.0.1") {
            gatewayModule(app.api({ it == "gw_test" }, DocsConfig(OpenApiSpec.fromResources(), { "<html></html>".toByteArray() }) { true }))
        }.also { it.start() }
        scope.launch { app.queue.run() }
        // The "carrier": every sent SMS gets a positive delivery report.
        scope.launch {
            while (isActive) {
                app.statuses.recent(1_000).filter { it.status == MessageState.SENT }.forEach { app.queue.onDeliveryReport(it.id, true) }
                delay(200)
            }
        }

        val process = ProcessBuilder("bash", script.absolutePath).redirectErrorStream(true).apply {
            environment() += mapOf(
                "GW" to "https://127.0.0.1:$port", "KEY" to "gw_test", "PIN" to tls.spkiPin,
                "TO" to "+33612345678", "N" to "3", "WAIT" to "30",
            )
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue("script timed out", process.waitFor(120, TimeUnit.SECONDS))
        println(output)
        assertEquals(output, 0, process.exitValue())
        assertTrue(output, output.contains("3 delivered"))
        assertTrue(output, output.contains("15 passed, 0 failed"))
    }
}
