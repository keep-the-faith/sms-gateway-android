package pro.ktf.smsgateway.api.docs

import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.getAllRoutes
import io.ktor.server.application.plugin
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pro.ktf.smsgateway.api.gatewayModule
import pro.ktf.smsgateway.api.routes.DocsConfig
import pro.ktf.smsgateway.testing.TestMessaging

/** Every `/v1` route is documented in openapi.yaml, and every documented operation exists. */
class OpenApiRoutesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `routes and spec match`() = testApplication {
        var routes = emptySet<String>()
        application {
            gatewayModule(TestMessaging(tmp.root).api({ false }, DocsConfig(OpenApiSpec.fromResources(), { null }) { true }))
            routes = plugin(RoutingRoot).getAllRoutes().mapNotNull { node ->
                // e.g. "/v1/messages/{id}/(method:GET)"
                val match = Regex("^(.*)/\\(method:([A-Z]+)\\)$").find(node.toString()) ?: return@mapNotNull null
                val path = match.groupValues[1].replace(Regex("/\\([^)]*\\)"), "")
                if (path.startsWith("/v1/")) "${match.groupValues[2]} $path" else null
            }.toSet()
        }
        startApplication()

        val paths = Json.parseToJsonElement(OpenApiSpec.fromResources().json("https://x")).jsonObject.getValue("paths").jsonObject
        val documented = paths.flatMap { (path, item) -> item.jsonObject.keys.filter { it in METHODS }.map { "${it.uppercase()} $path" } }.toSet()

        assertEquals(documented.sorted(), routes.sorted())
    }

    private companion object {
        val METHODS = setOf("get", "post", "put", "patch", "delete")
    }
}
