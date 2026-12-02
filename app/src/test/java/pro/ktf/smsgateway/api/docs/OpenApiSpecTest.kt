package pro.ktf.smsgateway.api.docs

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenApiSpecTest {
    private val spec = OpenApiSpec.fromResources()

    @Test
    fun `spec is OpenAPI 3_1 with bearer auth and the shared error schema`() {
        val root = Json.parseToJsonElement(spec.json("https://10.0.0.2:8443")).jsonObject
        assertTrue(root.getValue("openapi").jsonPrimitive.content.startsWith("3.1"))
        val components = root.getValue("components").jsonObject
        assertEquals("bearer", components["securitySchemes"]!!.jsonObject["bearerAuth"]!!.jsonObject["scheme"]!!.jsonPrimitive.content)
        assertTrue("Error" in components.getValue("schemas").jsonObject)
        listOf("ValidationError", "Unauthorized", "NotFound", "PayloadTooLarge", "InternalError").forEach {
            assertTrue(it, it in components.getValue("responses").jsonObject)
        }
    }

    @Test
    fun `servers is replaced by the address used, in JSON and YAML`() {
        val root = Json.parseToJsonElement(spec.json("https://10.0.0.2:8443")).jsonObject
        val servers = root.getValue("servers").jsonArray
        assertEquals(1, servers.size)
        assertEquals("https://10.0.0.2:8443", servers[0].jsonObject["url"]!!.jsonPrimitive.content)

        val yaml = spec.yaml("https://10.0.0.3:9443")
        assertTrue(yaml, yaml.contains("- url: https://10.0.0.3:9443"))
        assertEquals(1, Regex("(?m)^- url: ").findAll(yaml).count())
    }
}
