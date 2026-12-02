package pro.ktf.smsgateway.api.docs

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SchemaValidatorsConfig
import com.networknt.schema.SpecVersion
import io.ktor.client.request.delete
import io.ktor.client.request.put
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pro.ktf.smsgateway.api.MAX_REQUEST_BYTES
import pro.ktf.smsgateway.api.gatewayModule
import pro.ktf.smsgateway.api.routes.DocsConfig
import pro.ktf.smsgateway.data.db.OptOutEntity
import pro.ktf.smsgateway.data.db.OptOutStatus
import pro.ktf.smsgateway.data.phone.PhoneNormalizer
import pro.ktf.smsgateway.inbound.InboundHandler
import pro.ktf.smsgateway.inbound.OptOutSource
import pro.ktf.smsgateway.messaging.MessageError
import pro.ktf.smsgateway.messaging.MessageState
import pro.ktf.smsgateway.messaging.MessageStatus
import pro.ktf.smsgateway.messaging.SmsNetworkState
import pro.ktf.smsgateway.testing.TestImages
import pro.ktf.smsgateway.testing.TestMessaging
import pro.ktf.smsgateway.webhook.MessageWebhookEvents
import pro.ktf.smsgateway.webhook.WebhookEventType
import pro.ktf.smsgateway.webhook.webhookPayload
import java.util.Base64

/**
 * Plan §3.8: the spec examples are valid against their schemas, the real API responses are valid
 * against the schema of their documented status code (and no undocumented code is returned), and
 * the real webhook payloads are valid against the `webhooks` section.
 */
class OpenApiContractTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val mapper = ObjectMapper()
    private val spec: ObjectNode = mapper.readTree(OpenApiSpec.fromResources().json("https://x")) as ObjectNode
    private val factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
    private val config = SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build()

    /** Validates [instance] against [schema], a node of the spec whose `$ref`s point into the spec. */
    private fun errors(schema: JsonNode, instance: JsonNode): List<String> {
        // The schema keywords are copied to the root of the spec document, so `#/components/...` resolves.
        val root = spec.deepCopy()
        schema.properties().forEach { (key, value) -> root.set<JsonNode>(key, value) }
        return factory.getSchema(root, config).validate(instance).map { it.message }
    }

    private fun resolve(node: JsonNode): JsonNode {
        val ref = node.get("\$ref")?.asText() ?: return node
        return resolve(spec.at(ref.removePrefix("#")))
    }

    @Test
    fun `the validator rejects invalid instances`() {
        val ref = mapper.readTree("""{"${'$'}ref":"#/components/schemas/MessageStatus"}""")
        val valid = """{"id":"a","reference":null,"type":"sms","to":"+33600000001","status":"sent","error":null,"attempts":1,
            "createdAt":"2026-12-02T09:30:00Z","updatedAt":"2026-12-02T09:30:07Z"}"""
        assertTrue(errors(ref, mapper.readTree(valid)).isEmpty())
        listOf(
            valid.replace("\"sent\"", "\"lost\""),                       // enum
            valid.replace("\"attempts\":1", "\"attempts\":\"1\""),      // type
            valid.replace("\"id\":\"a\",", ""),                            // required
            valid.replace("2026-12-02T09:30:00Z", "yesterday"),             // format
            valid.replace("\"error\":null", "\"error\":{\"code\":1}"),  // nested oneOf
        ).forEach { assertTrue(it, errors(ref, mapper.readTree(it)).isNotEmpty()) }
    }

    // ---- 1. Examples ----

    @Test
    fun `every example in the spec is valid`() {
        var checked = 0
        fun checkContent(where: String, content: JsonNode?) {
            content?.properties()?.forEach { (mediaType, media) ->
                val schema = media.get("schema") ?: return@forEach
                val examples = buildList {
                    media.get("example")?.let { add("example" to it) }
                    media.get("examples")?.properties()?.forEach { (name, example) -> add(name to example.get("value")) }
                }
                examples.forEach { (name, example) ->
                    val problems = errors(schema, example)
                    assertTrue("$where $mediaType $name: $problems", problems.isEmpty())
                    checked++
                }
            }
        }
        fun checkOperation(where: String, operation: JsonNode) {
            operation.get("requestBody")?.let { checkContent("$where request", resolve(it).get("content")) }
            operation.get("responses")?.properties()?.forEach { (code, response) -> checkContent("$where $code", resolve(response).get("content")) }
            operation.get("parameters")?.forEach { parameter ->
                val p = resolve(parameter)
                val example = p.get("example") ?: return@forEach
                if (p.get("in")?.asText() == "path") return@forEach // URL-encoded on purpose (%2B…)
                assertTrue("$where parameter ${p.get("name")}", errors(p.get("schema"), example).isEmpty())
                checked++
            }
        }
        listOf("paths", "webhooks").forEach { section ->
            spec.get(section).properties().forEach { (path, item) ->
                item.properties().forEach { (method, operation) -> checkOperation("$section $method $path", operation) }
            }
        }
        assertTrue("examples found: $checked", checked >= 25)
    }

    // ---- 2. Real responses ----

    private val key = "gw_test"
    private val app by lazy { TestMessaging(tmp.root) }
    private val covered = mutableSetOf<String>()

    private fun ApplicationTestBuilder.setup() = application {
        gatewayModule(app.api({ it == key }, DocsConfig(OpenApiSpec.fromResources(), { null }) { true }))
    }

    /** Checks [response] against the spec operation [method] [path] (template) and returns the body. */
    private suspend fun HttpResponse.check(method: String, path: String): String {
        val body = bodyAsText()
        val code = status.value.toString()
        val operation = spec.at("/paths/${path.replace("/", "~1")}/$method")
        assertTrue("$method $path is documented", !operation.isMissingNode)
        val documented = operation.get("responses").get(code)
            ?: fail("$method $path returned undocumented $code: $body") as Nothing
        val content = resolve(documented).get("content")
        if (content == null) {
            assertEquals("$method $path $code has no documented body", "", body)
        } else {
            val type = contentType()?.withoutParameters()?.toString()
            val media = content.get(type) ?: fail("$method $path $code: undocumented content type $type") as Nothing
            val instance = if (type == "application/json") mapper.readTree(body) else TextNode(body)
            val problems = errors(media.get("schema"), instance)
            assertTrue("$method $path $code: $problems\n$body", problems.isEmpty())
            if (instance is ObjectNode) assertNoUndocumentedFields("$method $path $code", resolve(media.get("schema")), instance)
        }
        covered += "$method $path $code"
        return body
    }

    /** Top-level fields must all be documented: schemas do not forbid extra fields. */
    private fun assertNoUndocumentedFields(where: String, schema: JsonNode, instance: ObjectNode) {
        val documented = schema.get("properties")?.fieldNames()?.asSequence()?.toSet() ?: return
        val extra = instance.fieldNames().asSequence().toSet() - documented
        assertTrue("$where: undocumented fields $extra", extra.isEmpty())
    }

    private suspend fun ApplicationTestBuilder.post(path: String, json: String, auth: Boolean = true) = client.post(path) {
        if (auth) header(HttpHeaders.Authorization, "Bearer $key")
        contentType(ContentType.Application.Json)
        setBody(json)
    }

    private suspend fun ApplicationTestBuilder.get(path: String, auth: Boolean = true) =
        client.get(path) { if (auth) header(HttpHeaders.Authorization, "Bearer $key") }

    private suspend fun ApplicationTestBuilder.delete(path: String) =
        client.delete(path) { header(HttpHeaders.Authorization, "Bearer $key") }

    private suspend fun ApplicationTestBuilder.put(path: String) =
        client.put(path) { header(HttpHeaders.Authorization, "Bearer $key") }

    @Test
    fun `real responses match the spec`() = testApplication {
        setup()
        val png = Base64.getEncoder().encodeToString(TestImages.png())

        // SMS
        val sms = post("/v1/sms", """{"to":"0612345678","text":"Hello","reference":"r-1","deliveryReport":true}""").check("post", "/v1/sms")
        post("/v1/sms", """{"to":"nope","text":"Hello"}""").check("post", "/v1/sms")
        post("/v1/sms", """{"to":"0612345678","text":"Hello"}""", auth = false).check("post", "/v1/sms")
        post("/v1/sms", """{"to":"0612345678","text":"Hello","ignoreOptOut":true}""").check("post", "/v1/sms")
        client.post("/v1/sms") {
            header(HttpHeaders.Authorization, "Bearer $key")
            contentType(ContentType.Application.Json)
            setBody(ByteArray((MAX_REQUEST_BYTES + 1).toInt()))
        }.check("post", "/v1/sms")

        // MMS
        post("/v1/mms", """{"to":"0612345678","text":"Slip","media":{"contentType":"image/png","data":"$png"}}""").check("post", "/v1/mms")
        post("/v1/mms", """{"to":"0612345678"}""").check("post", "/v1/mms")
        post("/v1/mms", """{"to":"0612345678","media":{"contentType":"application/pdf","data":"$png"}}""").check("post", "/v1/mms")
        post("/v1/mms", """{"to":"0612345678","media":{"contentType":"image/png","data":"$png"}}""", auth = false).check("post", "/v1/mms")
        post("/v1/mms", """{"to":"0612345678","ignoreOptOut":true,"media":{"contentType":"image/png","data":"$png"}}""").check("post", "/v1/mms")

        // Status
        val id = mapper.readTree(sms).get("id").asText()
        get("/v1/messages/$id").check("get", "/v1/messages/{id}")
        app.statuses.put(MessageStatus("done", null, "sms", "+33612345678", MessageState.FAILED, MessageError("opted_out", "Recipient has opted out"), 1, 0, 1_000))
        get("/v1/messages/done").check("get", "/v1/messages/{id}")
        get("/v1/messages/unknown").check("get", "/v1/messages/{id}")
        get("/v1/messages/unknown", auth = false).check("get", "/v1/messages/{id}")

        // Opt-outs
        app.optOutDao.upsert(OptOutEntity("+33612345678", OptOutStatus.OPTED_OUT, "STOP", "sms", 1_000))
        app.optOutDao.upsert(OptOutEntity("+33698765432", OptOutStatus.OPTED_IN, null, "api", 2_000))
        get("/v1/optout").check("get", "/v1/optout")
        get("/v1/optout?since=1970-01-01T00:00:00Z&limit=1").check("get", "/v1/optout")
        get("/v1/optout?limit=0").check("get", "/v1/optout")
        get("/v1/optout", auth = false).check("get", "/v1/optout")
        post("/v1/sms", """{"to":"0612345678","text":"Hello"}""").check("post", "/v1/sms") // 409
        post("/v1/mms", """{"to":"0612345678","media":{"contentType":"image/png","data":"$png"}}""").check("post", "/v1/mms") // 409
        delete("/v1/optout/%2B33612345678").check("delete", "/v1/optout/{phone}")
        delete("/v1/optout/%2B33612345678").check("delete", "/v1/optout/{phone}")
        delete("/v1/optout/hello").check("delete", "/v1/optout/{phone}")
        client.delete("/v1/optout/%2B33612345678").check("delete", "/v1/optout/{phone}")
        put("/v1/optout/0612345678").check("put", "/v1/optout/{phone}")
        put("/v1/optout/hello").check("put", "/v1/optout/{phone}")
        client.put("/v1/optout/0612345678").check("put", "/v1/optout/{phone}")

        // Queue full, ignoreOptOut allowed, SIM missing
        app.settings = app.settings.copy(queueCapacity = 1, allowIgnoreOptOut = true)
        post("/v1/sms", """{"to":"0611111111","text":"Hello"}""").check("post", "/v1/sms")
        post("/v1/mms", """{"to":"0611111111","media":{"contentType":"image/png","data":"$png"}}""").check("post", "/v1/mms")
        app.simReady = false
        post("/v1/sms", """{"to":"0611111111","text":"Hello"}""").check("post", "/v1/sms")
        post("/v1/mms", """{"to":"0611111111","media":{"contentType":"image/png","data":"$png"}}""").check("post", "/v1/mms")

        // Health
        get("/v1/healthz", auth = false).check("get", "/v1/healthz")
        get("/v1/healthz?type=fax", auth = false).check("get", "/v1/healthz")
        app.mobileData = false
        get("/v1/healthz?type=mms", auth = false).check("get", "/v1/healthz")
        app.smsNetwork = SmsNetworkState.NO_SERVICE
        get("/v1/healthz", auth = false).check("get", "/v1/healthz")

        // Every documented status code is produced at least once, except the ones listed here.
        val notProduced = setOf(
            "post /v1/mms 413", // a 10 MB image: covered by MessageRoutesTest, too slow to repeat here
        )
        val documented = spec.get("paths").properties().flatMap { (path, item) ->
            item.properties().flatMap { (method, op) -> op.get("responses").fieldNames().asSequence().map { "$method $path $it" }.toList() }
        }.toSet()
        assertEquals((documented - notProduced).sorted(), covered.sorted())
    }

    // ---- 3. Webhook payloads ----

    @Test
    fun `real webhook payloads match the webhooks section`() = runBlocking {
        val inbound = InboundHandler(PhoneNormalizer(), app.optOuts, { app.settings }, null)
        inbound.handle("+33612345678", "STOP", OptOutSource.SMS)
        inbound.handle("+33612345678", "START", OptOutSource.MMS)
        inbound.handle("+33612345678", "STOP", OptOutSource.SMS)
        app.optOuts.deleteViaApi("+33612345678")
        app.optOuts.optOutViaApi("+33698765432")

        val events = MessageWebhookEvents(app.webhooks)
        val sms = MessageStatus("01J1", "r-1", "sms", "+33600000001", MessageState.SENT, null, 1, 0, 1_000, segments = 2)
        events.onStatusChange(sms)
        events.onStatusChange(sms.copy(status = MessageState.DELIVERED))
        events.onStatusChange(sms.copy(id = "01J2", reference = null, type = "mms", segments = null))
        events.onStatusChange(sms.copy(id = "01J3", status = MessageState.FAILED, error = MessageError("timeout", "No answer from the modem")))

        val payloads = app.outbox.all.map { it.event to mapper.readTree(it.payload) } +
            (WebhookEventType.PING to mapper.readTree(webhookPayload("01J9", WebhookEventType.PING, 0) {}))
        assertEquals(
            setOf("optout.created", "optout.deleted", "message.sent", "message.delivered", "message.failed", "ping"),
            payloads.map { it.first }.toSet(),
        )
        payloads.forEach { (event, payload) ->
            val schema = spec.at("/webhooks/$event/post/requestBody/content/application~1json/schema")
            assertTrue("$event documented", !schema.isMissingNode)
            val problems = errors(schema, payload)
            assertTrue("$event: $problems\n$payload", problems.isEmpty())
        }
    }
}
