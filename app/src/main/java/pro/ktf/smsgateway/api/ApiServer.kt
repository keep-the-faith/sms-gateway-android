package pro.ktf.smsgateway.api

import io.ktor.server.application.Application
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import pro.ktf.smsgateway.security.SelfSignedCertificate
import pro.ktf.smsgateway.security.TlsMaterial

/** HTTPS-only Ktor server (Netty engine). No plain HTTP connector is ever opened. */
class ApiServer(
    private val tls: TlsMaterial,
    private val port: Int,
    private val host: String = "0.0.0.0",
    private val module: Application.() -> Unit,
) {
    @Volatile
    private var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null

    /** Starts the server and returns the time it took, in milliseconds. */
    fun start(): Long {
        val startedAt = System.nanoTime()
        val instance = embeddedServer(
            factory = Netty,
            configure = {
                sslConnector(
                    keyStore = tls.keyStore,
                    keyAlias = SelfSignedCertificate.KEY_ALIAS,
                    keyStorePassword = { tls.password },
                    privateKeyPassword = { tls.password },
                ) {
                    port = this@ApiServer.port
                    host = this@ApiServer.host
                    enabledProtocols = listOf("TLSv1.3", "TLSv1.2")
                }
                // ALPN needs netty-tcnative or a JDK ALPN provider: keep HTTP/1.1 only.
                enableHttp2 = false
            },
            module = module,
        )
        instance.start(wait = false)
        server = instance
        return (System.nanoTime() - startedAt) / 1_000_000
    }

    fun stop() {
        server?.stop(gracePeriodMillis = 500, timeoutMillis = 2_000)
        server = null
    }
}
