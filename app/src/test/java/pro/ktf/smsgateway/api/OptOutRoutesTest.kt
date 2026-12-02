package pro.ktf.smsgateway.api

import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pro.ktf.smsgateway.api.docs.OpenApiSpec
import pro.ktf.smsgateway.api.routes.DocsConfig
import pro.ktf.smsgateway.data.db.OptOutEntity
import pro.ktf.smsgateway.data.db.OptOutStatus
import pro.ktf.smsgateway.messaging.SmsNetworkState
import pro.ktf.smsgateway.testing.TestMessaging
import java.time.Instant

/** `GET /v1/optout`, `PUT` and `DELETE /v1/optout/{phone}`, and `GET /v1/healthz`. */
class OptOutRoutesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val key = "gw_test"
    private val app by lazy { TestMessaging(tmp.root) }

    private fun ApplicationTestBuilder.setup() = application {
        gatewayModule(app.api({ it == key }, DocsConfig(OpenApiSpec.fromResources(), { null }) { true }))
    }

    private suspend fun ApplicationTestBuilder.get(path: String): HttpResponse =
        client.get(path) { header(HttpHeaders.Authorization, "Bearer $key") }

    private suspend fun ApplicationTestBuilder.delete(path: String): HttpResponse =
        client.delete(path) { header(HttpHeaders.Authorization, "Bearer $key") }

    private suspend fun HttpResponse.json(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject
    private suspend fun HttpResponse.errorCode() = json().getValue("error").jsonObject.getValue("code").jsonPrimitive.content
    private suspend fun HttpResponse.phones() = json().getValue("items").jsonArray.map { it.jsonObject.getValue("phone").jsonPrimitive.content }
    private suspend fun HttpResponse.nextCursor() = json().getValue("nextCursor").takeUnless { it == JsonNull }?.jsonPrimitive?.content

    private suspend fun row(phone: String, status: String, at: Long, keyword: String? = "STOP", source: String = "sms") =
        app.optOutDao.upsert(OptOutEntity(phone, status, keyword, source, at))

    @Test
    fun `list opted-out numbers with pagination`() = testApplication {
        setup()
        row("+33600000003", OptOutStatus.OPTED_OUT, 2_000)
        row("+33600000001", OptOutStatus.OPTED_OUT, 1_000)
        row("+33600000002", OptOutStatus.OPTED_OUT, 2_000)
        row("+33600000009", OptOutStatus.OPTED_IN, 1_500, "START")

        val all = get("/v1/optout")
        assertEquals(HttpStatusCode.OK, all.status)
        assertEquals(listOf("+33600000001", "+33600000002", "+33600000003"), all.phones())
        assertEquals(null, all.nextCursor())
        val first = all.json().getValue("items").jsonArray[0].jsonObject
        assertEquals("opted_out", first.getValue("status").jsonPrimitive.content)
        assertEquals("STOP", first.getValue("keyword").jsonPrimitive.content)
        assertEquals("sms", first.getValue("source").jsonPrimitive.content)
        assertEquals(Instant.ofEpochMilli(1_000).toString(), first.getValue("updatedAt").jsonPrimitive.content)

        // Same updatedAt on both sides of a page boundary: the (updatedAt, phone) cursor keeps them all.
        val page1 = get("/v1/optout?limit=2")
        assertEquals(listOf("+33600000001", "+33600000002"), page1.phones())
        val page2 = get("/v1/optout?limit=2&cursor=${page1.nextCursor()}")
        assertEquals(listOf("+33600000003"), page2.phones())
        assertEquals(null, page2.nextCursor())
    }

    @Test
    fun `since returns every change, opt-ins included`() = testApplication {
        setup()
        row("+33600000001", OptOutStatus.OPTED_OUT, Instant.parse("2026-12-01T10:00:00Z").toEpochMilli())
        row("+33600000002", OptOutStatus.OPTED_IN, Instant.parse("2026-12-02T10:00:00Z").toEpochMilli(), "START")
        row("+33600000003", OptOutStatus.OPTED_OUT, Instant.parse("2026-12-02T11:00:00Z").toEpochMilli())

        assertEquals(listOf("+33600000002", "+33600000003"), get("/v1/optout?since=2026-12-02T00:00:00Z").phones())
        assertEquals(listOf("+33600000003"), get("/v1/optout?since=2026-12-02T11:30:00%2B01:00").phones())
        assertEquals(emptyList<String>(), get("/v1/optout?since=2026-12-03T00:00:00Z").phones())
    }

    @Test
    fun `list validation errors`() = testApplication {
        setup()
        listOf("since=yesterday", "limit=0", "limit=5001", "limit=ten", "cursor=%25%25").forEach {
            val response = get("/v1/optout?$it")
            assertEquals(it, HttpStatusCode.BadRequest, response.status)
            assertEquals(it, "validation_error", response.errorCode())
        }
        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/optout").status)
    }

    @Test
    fun `delete an opt-out`() = testApplication {
        setup()
        row("+33612345678", OptOutStatus.OPTED_OUT, 1_000)

        assertEquals(HttpStatusCode.NoContent, delete("/v1/optout/%2B33612345678").status)
        assertEquals(OptOutStatus.OPTED_IN, app.optOutDao.get("+33612345678")!!.status)
        assertTrue(get("/v1/optout").phones().isEmpty())
        assertTrue("no confirmation SMS", app.dao.all.isEmpty())
        assertEquals(listOf("optout.deleted"), app.outbox.all.map { it.event })

        val again = delete("/v1/optout/0612345678")
        assertEquals(HttpStatusCode.NotFound, again.status)
        assertEquals("not_found", again.errorCode())
        assertEquals("validation_error", delete("/v1/optout/hello").errorCode())
        assertEquals(HttpStatusCode.Unauthorized, client.delete("/v1/optout/0612345678").status)
    }

    @Test
    fun `put an opt-out`() = testApplication {
        setup()
        val put = client.put("/v1/optout/06%2012%2034%2056%2078") { header(HttpHeaders.Authorization, "Bearer $key") }
        assertEquals(HttpStatusCode.NoContent, put.status)
        assertEquals(listOf("+33612345678"), get("/v1/optout").phones())
        assertEquals("source api, no keyword", "api", get("/v1/optout").json().getValue("items").jsonArray[0].jsonObject.getValue("source").jsonPrimitive.content)
        assertTrue("no confirmation SMS", app.dao.all.isEmpty())

        val again = client.put("/v1/optout/%2B33612345678") { header(HttpHeaders.Authorization, "Bearer $key") }
        assertEquals("idempotent", HttpStatusCode.NoContent, again.status)
        assertEquals("one event only", listOf("optout.created"), app.outbox.all.map { it.event })

        val sms = client.post("/v1/sms") {
            header(HttpHeaders.Authorization, "Bearer $key")
            contentType(ContentType.Application.Json)
            setBody("""{"to":"0612345678","text":"Hello"}""")
        }
        assertEquals("then refused", HttpStatusCode.Conflict, sms.status)

        assertEquals(HttpStatusCode.NoContent, delete("/v1/optout/0612345678").status)
        val invalid = client.put("/v1/optout/hello") { header(HttpHeaders.Authorization, "Bearer $key") }
        assertEquals("validation_error", invalid.errorCode())
        assertEquals(HttpStatusCode.Unauthorized, client.put("/v1/optout/0612345678").status)
    }

    @Test
    fun `healthz says OK only when the SMS network is usable`() = testApplication {
        setup()
        val ok = get("/v1/healthz")
        assertEquals(HttpStatusCode.OK, ok.status)
        assertEquals("OK", ok.bodyAsText())
        assertEquals(ContentType.Text.Plain, ok.contentType()?.withoutParameters())

        mapOf(
            SmsNetworkState.SIM_UNAVAILABLE to "sim_unavailable",
            SmsNetworkState.RADIO_OFF to "radio_off",
            SmsNetworkState.NO_SERVICE to "no_service",
        ).forEach { (state, code) ->
            app.smsNetwork = state
            val response = get("/v1/healthz")
            assertEquals(code, HttpStatusCode.ServiceUnavailable, response.status)
            assertEquals(code, response.errorCode())
        }
        app.smsNetwork = SmsNetworkState.READY
        app.mobileData = false
        assertEquals("SMS only by default", HttpStatusCode.OK, get("/v1/healthz").status)
        assertEquals(HttpStatusCode.OK, get("/v1/healthz?type=sms").status)
        val mms = get("/v1/healthz?type=mms")
        assertEquals(HttpStatusCode.ServiceUnavailable, mms.status)
        assertEquals("mobile_data_off", mms.errorCode())
        app.mobileData = true
        assertEquals("OK", get("/v1/healthz?type=mms").bodyAsText())
        assertEquals("validation_error", get("/v1/healthz?type=fax").errorCode())
        assertEquals("public, no API key", "OK", client.get("/v1/healthz").bodyAsText())
        assertEquals("other /v1 routes still need the key", HttpStatusCode.Unauthorized, client.get("/v1/optout").status)
        assertEquals("a wrong key is ignored", HttpStatusCode.OK, client.get("/v1/healthz") { header(HttpHeaders.Authorization, "Bearer wrong") }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/messages/x").status)
    }
}
