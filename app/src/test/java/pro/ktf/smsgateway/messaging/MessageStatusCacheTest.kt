package pro.ktf.smsgateway.messaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageStatusCacheTest {
    private var now = 0L
    private fun status(id: String, state: String = MessageState.SENT) =
        MessageStatus(id, null, MessageType.SMS, "+33600000000", state, null, 1, now, now)

    @Test
    fun `LRU limit and 24 h expiry`() {
        val cache = MessageStatusCache(maxEntries = 2, clock = { now })
        cache.put(status("a"))
        cache.put(status("b"))
        cache.put(status("c"))
        assertNull(cache.get("a"))
        assertEquals(listOf("c", "b"), cache.recent(10).map { it.id })

        now += 24 * 3_600_000L + 1
        assertNull(cache.get("b"))
        assertNull(cache.get("c"))
    }

    @Test
    fun `delivery report matched even after eviction, until 48 h`() {
        val cache = MessageStatusCache(maxEntries = 1, clock = { now })
        cache.put(status("waiting"), awaitingDeliveryReport = true)
        cache.put(status("other"))
        assertEquals(MessageState.SENT, cache.get("waiting")?.status)

        now += 30 * 3_600_000L
        val delivered = cache.completeDelivery("waiting", delivered = true)
        assertEquals(MessageState.DELIVERED, delivered?.status)
        assertEquals(MessageState.DELIVERED, cache.get("waiting")?.status)
        assertNull("only one report is applied", cache.completeDelivery("waiting", delivered = false))
    }

    @Test
    fun `negative report and expired wait`() {
        val cache = MessageStatusCache(clock = { now })
        cache.put(status("x"), awaitingDeliveryReport = true)
        val failed = cache.completeDelivery("x", delivered = false)
        assertEquals(MessageState.FAILED, failed?.status)
        assertEquals("delivery_failed", failed?.error?.code)

        cache.put(status("y"), awaitingDeliveryReport = true)
        now += 48 * 3_600_000L + 1
        assertNull(cache.completeDelivery("y", delivered = true))
    }

    @Test
    fun `revision changes on every update`() {
        val cache = MessageStatusCache()
        val status = MessageStatus("a", null, "sms", "+33600000001", MessageState.SENT, null, 1, 0, System.currentTimeMillis())
        val start = cache.revision.value
        cache.put(status, awaitingDeliveryReport = true)
        org.junit.Assert.assertEquals(start + 1, cache.revision.value)
        cache.completeDelivery("a", delivered = true)
        org.junit.Assert.assertEquals(start + 2, cache.revision.value)
        cache.completeDelivery("unknown", delivered = true)
        org.junit.Assert.assertEquals(start + 2, cache.revision.value)
    }
}
