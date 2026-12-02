package pro.ktf.smsgateway.webhook

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pro.ktf.smsgateway.data.settings.Settings
import pro.ktf.smsgateway.messaging.MessageError
import pro.ktf.smsgateway.messaging.MessageState
import pro.ktf.smsgateway.messaging.MessageStatus
import pro.ktf.smsgateway.testing.FakeWebhookOutboxDao

class WebhookTest {
    private val dao = FakeWebhookOutboxDao()
    private var now = 1_000_000L
    private var settings = Settings(webhookUrl = "https://hooks.example.com")
    private var deliveryRequests = 0
    private val dispatcher = WebhookDispatcher(dao, { settings }, { deliveryRequests++ }, { now })

    /** Records every POST; answers with the next code (default 200), null = unreachable. */
    private class RecordingTransport : WebhookTransport {
        val posts = mutableListOf<String>()
        val codes = ArrayDeque<Int?>()
        override suspend fun post(url: String, event: String, deliveryId: String, body: String, secret: String, timestampSeconds: Long): Int? {
            posts += deliveryId
            return if (codes.isEmpty()) 200 else codes.removeFirst()
        }
    }

    private val transport = RecordingTransport()
    private val delivery = WebhookDelivery(dao, transport) { now }

    private suspend fun emit(event: String, key: String?) = dispatcher.emit(event, key) { put("k", key) }

    @Test
    fun `signature is HMAC-SHA256 of timestamp dot body`() {
        // printf '1764667800.{"a":1}' | openssl dgst -sha256 -hmac secret
        assertEquals("sha256=0e10f5600f575e519c85af38b9e534aa4fbb2f48f37c16adf45c98466d7782ab", WebhookSigner.sign("secret", 1764667800, """{"a":1}"""))
    }

    @Test
    fun `dispatcher stores the envelope and follows the settings`() = runTest {
        emit(WebhookEventType.OPTOUT_CREATED, "+33600000001")
        val stored = dao.all.single()
        val body = Json.parseToJsonElement(stored.payload).jsonObject
        assertEquals(stored.id, body.getValue("id").jsonPrimitive.content)
        assertEquals("optout.created", body.getValue("event").jsonPrimitive.content)
        assertEquals("1970-01-01T00:16:40Z", body.getValue("createdAt").jsonPrimitive.content)
        assertEquals("+33600000001", body.getValue("data").jsonObject.getValue("k").jsonPrimitive.content)
        assertEquals(1, deliveryRequests)

        settings = settings.copy(webhookOptOutEvents = false)
        emit(WebhookEventType.OPTOUT_DELETED, "+33600000001")
        emit(WebhookEventType.MESSAGE_SENT, "+33600000001")
        settings = settings.copy(webhookMessageEvents = false)
        emit(WebhookEventType.MESSAGE_FAILED, "+33600000001")
        settings = Settings(webhookUrl = null)
        emit(WebhookEventType.MESSAGE_SENT, "+33600000001")
        assertEquals(listOf("optout.created", "message.sent"), dao.all.map { it.event })
    }

    @Test
    fun `delivery keeps the order per phone number and backs off`() = runTest {
        emit("a1", "A")
        emit("b1", "B")
        emit("a2", "A")
        val (a1, b1, a2) = dao.all.map { it.id }

        transport.codes += listOf(500, 200) // a1 fails, b1 succeeds; a2 must wait behind a1
        val next = delivery.deliverDue("https://hooks.example.com", "secret")
        assertEquals(listOf(a1, b1), transport.posts)
        assertEquals(now + 30_000, next)
        assertEquals(listOf(a1, a2), dao.all.map { it.id })

        now += 30_000
        transport.codes += listOf(null) // unreachable: 2nd backoff is 1 min
        assertEquals(now + 60_000, delivery.deliverDue("https://hooks.example.com", "secret"))

        now += 60_000
        assertNull(delivery.deliverDue("https://hooks.example.com", "secret"))
        assertEquals(listOf(a1, b1, a1, a1, a2), transport.posts)
        assertTrue(dao.all.isEmpty())
    }

    @Test
    fun `backoff doubles up to one hour, events are given up after 24 hours`() = runTest {
        assertEquals(listOf(30_000L, 60_000L, 120_000L, 240_000L), (1..4).map { WebhookDelivery.backoff(it) })
        assertEquals(3_600_000L, WebhookDelivery.backoff(8))
        assertEquals(3_600_000L, WebhookDelivery.backoff(100))

        emit("old", "A")
        now += WebhookDelivery.MAX_AGE_MS + 1
        assertNull(delivery.deliverDue("https://hooks.example.com", "secret"))
        assertTrue(transport.posts.isEmpty())
    }

    @Test
    fun `webhook turned off empties the outbox`() = runTest {
        emit("a1", "A")
        assertNull(delivery.deliverDue(null, "secret"))
        assertTrue(dao.all.isEmpty())
        assertTrue(transport.posts.isEmpty())
    }

    @Test
    fun `message events never contain the text`() = runTest {
        val events = MessageWebhookEvents(dispatcher)
        val base = MessageStatus("01J", "ref-1", "sms", "+33600000001", MessageState.SENT, null, 1, 0, now, segments = 2)
        events.onStatusChange(base)
        events.onStatusChange(base.copy(status = MessageState.DELIVERED))
        events.onStatusChange(base.copy(status = MessageState.FAILED, error = MessageError("opted_out", "Recipient has opted out")))
        events.onStatusChange(base.copy(status = MessageState.SENDING))

        val bodies = dao.all.map { Json.parseToJsonElement(it.payload).jsonObject }
        assertEquals(listOf("message.sent", "message.delivered", "message.failed"), bodies.map { it.getValue("event").jsonPrimitive.content })
        val (sent, delivered, failed) = bodies.map { it.getValue("data").jsonObject }
        assertEquals(setOf("id", "reference", "to", "type", "segments", "sentAt"), sent.keys)
        assertEquals("2", sent.getValue("segments").jsonPrimitive.content)
        assertEquals(setOf("id", "reference", "to", "deliveredAt"), delivered.keys)
        assertEquals(setOf("id", "reference", "to", "type", "error", "failedAt"), failed.keys)
        assertEquals("opted_out", failed.getValue("error").jsonObject.getValue("code").jsonPrimitive.content)
        assertTrue(dao.all.all { it.orderingKey == "+33600000001" })
        assertFalse(dao.all.any { it.payload.contains("text") })
    }

    @Test
    fun `OkHttp transport sends the signed headers and returns the status`() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(204).build())
            val url = server.url("/hook").toString()
            val body = """{"id":"01J","event":"ping","createdAt":"2026-12-02T09:00:00Z","data":{}}"""
            assertEquals(204, OkHttpWebhookTransport().post(url, "ping", "01J", body, "secret", 1764667800))

            val request = server.takeRequest()
            assertEquals("ping", request.headers["X-Gateway-Event"])
            assertEquals("01J", request.headers["X-Gateway-Delivery"])
            assertEquals("1764667800", request.headers["X-Gateway-Timestamp"])
            assertEquals(WebhookSigner.sign("secret", 1764667800, body), request.headers["X-Gateway-Signature"])
            assertTrue(request.headers["Content-Type"]!!.startsWith("application/json"))
            assertEquals(body, request.body?.utf8())
        }
        assertNull("unreachable", OkHttpWebhookTransport().post("http://127.0.0.1:1/hook", "ping", "01J", "{}", "s", 0))
        assertNull("malformed URL", OkHttpWebhookTransport().post("not a url", "ping", "01J", "{}", "s", 0))
    }

    @Test
    fun `ping payload has an empty data object`() {
        val body = Json.parseToJsonElement(webhookPayload("01J", WebhookEventType.PING, 0) {}).jsonObject
        assertEquals(0, body.getValue("data").jsonObject.size)
        assertFalse(body.getValue("data") == JsonNull)
    }
}
