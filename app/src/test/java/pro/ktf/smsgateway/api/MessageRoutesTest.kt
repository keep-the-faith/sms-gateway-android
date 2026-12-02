package pro.ktf.smsgateway.api

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
import pro.ktf.smsgateway.testing.TestImages
import pro.ktf.smsgateway.testing.TestMessaging
import java.util.Base64

class MessageRoutesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val key = "gw_test"
    private val messaging by lazy { TestMessaging(tmp.root) }

    private fun ApplicationTestBuilder.setup() = application {
        gatewayModule(messaging.api({ it == key }, DocsConfig(OpenApiSpec.fromResources(), { null }) { true }))
    }

    private suspend fun ApplicationTestBuilder.post(path: String, json: String): HttpResponse = client.post(path) {
        header(HttpHeaders.Authorization, "Bearer $key")
        contentType(ContentType.Application.Json)
        setBody(json)
    }

    private suspend fun ApplicationTestBuilder.get(path: String): HttpResponse =
        client.get(path) { header(HttpHeaders.Authorization, "Bearer $key") }

    private suspend fun HttpResponse.json(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject
    private fun JsonObject.str(name: String) = getValue(name).jsonPrimitive.content
    private suspend fun HttpResponse.errorCode() = json().getValue("error").jsonObject.str("code")

    private suspend fun assertError(response: HttpResponse, status: HttpStatusCode, code: String) {
        val body = response.bodyAsText()
        assertEquals(body, status, response.status)
        assertEquals(body, code, response.errorCode())
    }

    @Test
    fun `queue an SMS and read its status`() = testApplication {
        setup()
        val response = post("/v1/sms", """{"to":"06 12 34 56 78","text":"Rendez-vous confirmé à 10h","reference":"appt-1","deliveryReport":true}""")
        assertEquals(response.bodyAsText(), HttpStatusCode.Accepted, response.status)
        val body = response.json()
        assertEquals("+33612345678", body.str("to"))
        assertEquals("queued", body.str("status"))
        assertEquals("appt-1", body.str("reference"))
        assertEquals("1", body.str("segments"))
        assertEquals("GSM7", body.str("encoding"))
        assertEquals("1", body.str("queuePosition"))

        val status = get("/v1/messages/${body.str("id")}").json()
        assertEquals("queued", status.str("status"))
        assertEquals("sms", status.str("type"))
        assertTrue("error is an explicit null", status.containsKey("error"))
        assertTrue("text is never returned", "text" !in status)

        val unicode = post("/v1/sms", """{"to":"+33612345678","text":"${"ô".repeat(71)}"}""").json()
        assertEquals("UCS2", unicode.str("encoding"))
        assertEquals("2", unicode.str("segments"))
        assertEquals("2", unicode.str("queuePosition"))
    }

    @Test
    fun `SMS validation errors`() = testApplication {
        setup()
        assertError(post("/v1/sms", """{"text":"hi"}"""), HttpStatusCode.BadRequest, "validation_error")
        assertError(post("/v1/sms", """{"to":"hello","text":"hi"}"""), HttpStatusCode.BadRequest, "validation_error")
        assertError(post("/v1/sms", """{"to":"0612345678"}"""), HttpStatusCode.BadRequest, "validation_error")
        assertError(post("/v1/sms", """{"to":"0612345678","text":"${"a".repeat(1601)}"}"""), HttpStatusCode.BadRequest, "validation_error")
        assertError(post("/v1/sms", """{"to":"0612345678","text":"hi","reference":"system:x"}"""), HttpStatusCode.BadRequest, "validation_error")
        assertError(post("/v1/sms", """{"to":"0612345678","text":"hi","reference":"${"r".repeat(129)}"}"""), HttpStatusCode.BadRequest, "validation_error")
        assertError(post("/v1/sms", """{"to":"0612345678","text":"hi","deliveryReport":"yes"}"""), HttpStatusCode.BadRequest, "validation_error")
        assertError(post("/v1/sms", ""), HttpStatusCode.BadRequest, "validation_error")
        assertError(get("/v1/messages/nope"), HttpStatusCode.NotFound, "not_found")
        assertError(client.post("/v1/sms") { setBody("{}") }, HttpStatusCode.Unauthorized, "unauthorized")
    }

    @Test
    fun `opt-out, ignoreOptOut setting, full queue and missing SIM`() = testApplication {
        setup()
        messaging.optOutDao.upsert(OptOutEntity("+33612345678", OptOutStatus.OPTED_OUT, "STOP", "sms", 1))
        assertError(post("/v1/sms", """{"to":"0612345678","text":"hi"}"""), HttpStatusCode.Conflict, "opted_out")
        assertError(post("/v1/sms", """{"to":"0612345678","text":"hi","ignoreOptOut":true}"""), HttpStatusCode.Forbidden, "ignore_optout_disabled")

        messaging.settings = messaging.settings.copy(allowIgnoreOptOut = true, queueCapacity = 1)
        assertEquals(HttpStatusCode.Accepted, post("/v1/sms", """{"to":"0612345678","text":"hi","ignoreOptOut":true}""").status)
        assertError(post("/v1/sms", """{"to":"0611111111","text":"hi"}"""), HttpStatusCode.TooManyRequests, "queue_full")

        messaging.simReady = false
        assertError(post("/v1/sms", """{"to":"0611111111","text":"hi"}"""), HttpStatusCode.ServiceUnavailable, "sim_unavailable")
    }

    @Test
    fun `queue an MMS from base64 or URL`() = testApplication {
        setup()
        val data = Base64.getEncoder().encodeToString(TestImages.png())
        val response = post("/v1/mms", """{"to":"0612345678","subject":"Order","text":"Slip","media":{"contentType":"image/png","data":"$data"}}""")
        assertEquals(response.bodyAsText(), HttpStatusCode.Accepted, response.status)
        val body = response.json()
        assertTrue(body.str("mediaBytes").toInt() in 1..300_000)
        assertEquals("[]", body.getValue("warnings").toString())
        assertEquals(1, messaging.mediaDirectory.listFiles()?.size)
        assertEquals("mms", get("/v1/messages/${body.str("id")}").json().str("type"))

        messaging.downloads["https://img.test/a.gif"] = TestImages.gif(400_000, animated = true)
        val fromUrl = post("/v1/mms", """{"to":"0612345678","media":{"url":"https://img.test/a.gif"}}""").json()
        assertEquals("""["media_converted_static"]""", fromUrl.getValue("warnings").toString())
    }

    @Test
    fun `MMS media errors`() = testApplication {
        setup()
        val png = Base64.getEncoder().encodeToString(TestImages.png())
        assertError(post("/v1/mms", """{"to":"0612345678"}"""), HttpStatusCode.BadRequest, "validation_error")
        assertError(post("/v1/mms", """{"to":"0612345678","media":{}}"""), HttpStatusCode.BadRequest, "validation_error")
        assertError(post("/v1/mms", """{"to":"0612345678","media":{"contentType":"image/png","data":"$png","url":"https://x"}}"""), HttpStatusCode.BadRequest, "validation_error")
        assertError(post("/v1/mms", """{"to":"0612345678","media":{"data":"$png"}}"""), HttpStatusCode.BadRequest, "validation_error")
        assertError(post("/v1/mms", """{"to":"0612345678","media":{"contentType":"image/png","data":"%%%"}}"""), HttpStatusCode.BadRequest, "validation_error")
        assertError(post("/v1/mms", """{"to":"0612345678","media":{"contentType":"application/pdf","data":"$png"}}"""), HttpStatusCode.UnprocessableEntity, "media_unsupported_type")
        val pdf = Base64.getEncoder().encodeToString("%PDF-1.7 not an image".toByteArray())
        assertError(post("/v1/mms", """{"to":"0612345678","media":{"contentType":"image/png","data":"$pdf"}}"""), HttpStatusCode.UnprocessableEntity, "media_unsupported_type")
        val broken = Base64.getEncoder().encodeToString(TestImages.png() + "BROKEN".toByteArray())
        assertError(post("/v1/mms", """{"to":"0612345678","media":{"contentType":"image/png","data":"$broken"}}"""), HttpStatusCode.UnprocessableEntity, "media_invalid")
        assertError(post("/v1/mms", """{"to":"0612345678","media":{"url":"https://img.test/missing.png"}}"""), HttpStatusCode.UnprocessableEntity, "media_download_failed")

        messaging.carrierMmsLimit = 6_000
        assertError(post("/v1/mms", """{"to":"0612345678","media":{"contentType":"image/png","data":"$png"}}"""), HttpStatusCode.UnprocessableEntity, "media_too_large")

        val huge = Base64.getEncoder().encodeToString(TestImages.jpeg(10 * 1024 * 1024 + 10))
        assertError(post("/v1/mms", """{"to":"0612345678","media":{"contentType":"image/jpeg","data":"$huge"}}"""), HttpStatusCode.PayloadTooLarge, "media_input_too_large")
        assertEquals("nothing left behind", 0, messaging.mediaDirectory.listFiles()?.size ?: 0)
    }
}
