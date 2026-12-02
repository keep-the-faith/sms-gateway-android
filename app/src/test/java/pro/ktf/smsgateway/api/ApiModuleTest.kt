package pro.ktf.smsgateway.api

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pro.ktf.smsgateway.api.docs.OpenApiSpec
import pro.ktf.smsgateway.api.routes.DocsConfig
import pro.ktf.smsgateway.testing.FakePrototypeBackend
import pro.ktf.smsgateway.testing.TestMessaging

class ApiModuleTest {
    private val apiKey = "gw_test"
    private var docsEnabled = true
    private val assets = mapOf(
        "index.html" to "<html>swagger</html>",
        "docs/swagger-ui-bundle.js" to "console.log(1)",
    )

    @get:Rule
    val tmp = TemporaryFolder()

    private fun ApplicationTestBuilder.setup() = application {
        gatewayModule(
            TestMessaging(tmp.root).api(
                verifyApiKey = { it == apiKey },
                docs = DocsConfig(OpenApiSpec.fromResources(), { assets[it]?.toByteArray() }) { docsEnabled },
                prototype = FakePrototypeBackend,
            ),
        )
    }

    private fun assertError(status: HttpStatusCode, code: String, actualStatus: HttpStatusCode, body: String) {
        assertEquals(body, status, actualStatus)
        assertTrue(body, body.contains("\"error\":{\"code\":\"$code\""))
    }

    @Test
    fun `missing or wrong key gives 401 in the common format`() = testApplication {
        setup()
        client.get("/proto/status").let { assertError(HttpStatusCode.Unauthorized, "unauthorized", it.status, it.bodyAsText()) }
        client.get("/proto/status") { header(HttpHeaders.Authorization, "Bearer nope") }
            .let { assertError(HttpStatusCode.Unauthorized, "unauthorized", it.status, it.bodyAsText()) }
        client.get("/proto/status") { header(HttpHeaders.Authorization, "Basic $apiKey") }
            .let { assertEquals(HttpStatusCode.Unauthorized, it.status) }
        client.get("/proto/status") { header(HttpHeaders.Authorization, "bearer $apiKey") }
            .let { assertEquals(HttpStatusCode.OK, it.status) }
    }

    @Test
    fun `unknown route, invalid JSON and oversized body`() = testApplication {
        setup()
        client.get("/v1/nothing-here") { header(HttpHeaders.Authorization, "Bearer $apiKey") }
            .let { assertError(HttpStatusCode.NotFound, "not_found", it.status, it.bodyAsText()) }
        client.post("/v1/sms") {
            header(HttpHeaders.Authorization, "Bearer $apiKey")
            contentType(ContentType.Application.Json)
            setBody("{not json")
        }.let { assertError(HttpStatusCode.BadRequest, "validation_error", it.status, it.bodyAsText()) }
        client.post("/v1/sms") {
            header(HttpHeaders.Authorization, "Bearer $apiKey")
            contentType(ContentType.Application.Json)
            setBody(ByteArray((MAX_REQUEST_BYTES + 1).toInt()))
        }.let { assertError(HttpStatusCode.PayloadTooLarge, "payload_too_large", it.status, it.bodyAsText()) }
    }

    @Test
    fun `docs are public, use the request address and can be disabled`() = testApplication {
        setup()
        client.get("/").let {
            assertEquals(HttpStatusCode.OK, it.status)
            assertTrue(it.headers["Content-Security-Policy"]!!.contains("script-src 'self'"))
            assertEquals("nosniff", it.headers["X-Content-Type-Options"])
        }
        client.get("/docs/swagger-ui-bundle.js").let {
            assertEquals(HttpStatusCode.OK, it.status)
            assertTrue(it.headers[HttpHeaders.ContentType]!!.startsWith("text/javascript"))
        }
        client.get("/docs/../index.html").let { assertEquals(HttpStatusCode.NotFound, it.status) }
        client.get("/docs/missing.js").let { assertEquals(HttpStatusCode.NotFound, it.status) }
        client.get("/openapi.json") { header(HttpHeaders.Host, "192.168.1.50:8443") }.let {
            assertEquals(HttpStatusCode.OK, it.status)
            assertTrue(it.bodyAsText().contains("\"url\":\"https://192.168.1.50:8443\""))
        }
        client.get("/openapi.yaml") { header(HttpHeaders.Host, "192.168.1.50:8443") }.let {
            assertTrue(it.headers[HttpHeaders.ContentType]!!.startsWith("application/yaml"))
            assertTrue(it.bodyAsText().contains("url: https://192.168.1.50:8443"))
        }

        docsEnabled = false
        listOf("/", "/openapi.yaml", "/openapi.json", "/docs/swagger-ui-bundle.js").forEach { path ->
            client.get(path).let { assertError(HttpStatusCode.NotFound, "not_found", it.status, it.bodyAsText()) }
        }
    }
}
