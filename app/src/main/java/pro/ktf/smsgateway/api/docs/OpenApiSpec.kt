package pro.ktf.smsgateway.api.docs

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.snakeyaml.engine.v2.api.Dump
import org.snakeyaml.engine.v2.api.DumpSettings
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.common.FlowStyle

/**
 * The handwritten OpenAPI spec (`resources/openapi/openapi.yaml`), served with `servers[0].url`
 * replaced by the address the client used, so that "Try it out" works right away.
 */
class OpenApiSpec(yaml: String) {
    @Suppress("UNCHECKED_CAST")
    private val document: Map<String, Any?> =
        Load(LoadSettings.builder().build()).loadFromString(yaml) as Map<String, Any?>

    fun yaml(serverUrl: String): String =
        Dump(DumpSettings.builder().setDefaultFlowStyle(FlowStyle.BLOCK).build()).dumpToString(withServer(serverUrl))

    fun json(serverUrl: String): String = Json.encodeToString(JsonElement.serializer(), toJson(withServer(serverUrl)))

    private fun withServer(url: String): Map<String, Any?> =
        document + ("servers" to listOf(mapOf("url" to url, "description" to "This gateway")))

    private fun toJson(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to toJson(v) })
        is List<*> -> JsonArray(value.map(::toJson))
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        else -> JsonPrimitive(value.toString())
    }

    companion object {
        const val RESOURCE = "/openapi/openapi.yaml"

        fun fromResources(): OpenApiSpec {
            val stream = checkNotNull(OpenApiSpec::class.java.getResourceAsStream(RESOURCE)) { "$RESOURCE missing" }
            return OpenApiSpec(stream.bufferedReader().use { it.readText() })
        }
    }
}
