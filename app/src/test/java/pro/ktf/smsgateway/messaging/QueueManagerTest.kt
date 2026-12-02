package pro.ktf.smsgateway.messaging

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pro.ktf.smsgateway.data.db.QueueItemEntity
import pro.ktf.smsgateway.data.db.QueuePriority
import pro.ktf.smsgateway.data.db.QueueStatus
import pro.ktf.smsgateway.data.settings.Settings
import pro.ktf.smsgateway.testing.FakeQueueDao

@OptIn(ExperimentalCoroutinesApi::class)
class QueueManagerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val dao = FakeQueueDao()
    private val optedOut = mutableSetOf<String>()
    private var settings = Settings(sendDelayMs = 3_000)
    private val sends = mutableListOf<Pair<Long, String>>()
    private val outcomes = ArrayDeque<SendOutcome>()
    private val changes = mutableListOf<MessageStatus>()

    private fun TestScope.queue(): QueueManager {
        val clock = { testScheduler.currentTime }
        return QueueManager(
            dao = dao,
            optOuts = { it in optedOut },
            sender = { item -> sends += clock() to (item.reference ?: item.id); outcomes.removeFirstOrNull() ?: SendOutcome.Sent },
            statuses = MessageStatusCache(clock = clock),
            settings = { settings },
            clock = clock,
            onStatusChange = { changes += it },
        )
    }

    private fun sms(reference: String, priority: Int = QueuePriority.NORMAL, phone: String = "+33600000001", deliveryReport: Boolean = false) =
        NewMessage(type = MessageType.SMS, phone = phone, text = "hi", reference = reference, priority = priority, deliveryReport = deliveryReport)

    @Test
    fun `high priority first, then arrival order, with the delay between sends`() = runTest {
        val queue = queue()
        assertEquals(1, queue.enqueue(sms("a")).queuePosition)
        assertEquals(2, queue.enqueue(sms("b")).queuePosition)
        assertEquals(1, queue.enqueue(sms("c", QueuePriority.HIGH)).queuePosition)

        val worker = backgroundScope.launch { queue.run() }
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(listOf(0L to "c", 3_000L to "a", 6_000L to "b"), sends)
        assertTrue(dao.all.isEmpty())
        worker.cancel()
    }

    @Test
    fun `final statuses are kept in memory, queued ones read from the queue`() = runTest {
        val queue = queue()
        val id = queue.enqueue(sms("a")).id
        assertEquals(MessageState.QUEUED, queue.find(id)?.status)

        backgroundScope.launch { queue.run() }
        runCurrent()
        val status = queue.find(id)!!
        assertEquals(MessageState.SENT, status.status)
        assertEquals(1, status.attempts)
        assertEquals(listOf(MessageState.SENT), changes.map { it.status })
        assertNull(queue.find("unknown"))
    }

    @Test
    fun `transient errors retried after 30 s then 2 min, then given up`() = runTest {
        val queue = queue()
        repeat(3) { outcomes += SendOutcome.Failed("no_service", transient = true) }
        val id = queue.enqueue(sms("a")).id
        backgroundScope.launch { queue.run() }

        advanceTimeBy(10_000)
        runCurrent()
        val waiting = queue.find(id)!!
        assertEquals("waiting for the retry, with the reason", MessageState.QUEUED, waiting.status)
        assertEquals("no_service", waiting.error?.code)
        assertEquals(SendErrors.message("no_service"), waiting.error?.message)

        advanceTimeBy(190_000)
        runCurrent()
        assertEquals(listOf(0L, 30_000L, 150_000L), sends.map { it.first })
        val status = queue.find(id)!!
        assertEquals(MessageState.FAILED, status.status)
        assertEquals("no_service", status.error?.code)
        assertEquals(3, status.attempts)
    }

    @Test
    fun `a retry succeeds, and other messages are not blocked meanwhile`() = runTest {
        val queue = queue()
        outcomes += SendOutcome.Failed("radio_off", transient = true)
        val first = queue.enqueue(sms("a")).id
        queue.enqueue(sms("b"))
        backgroundScope.launch { queue.run() }

        advanceTimeBy(40_000)
        runCurrent()
        assertEquals(listOf(0L to "a", 3_000L to "b", 30_000L to "a"), sends)
        assertEquals(MessageState.SENT, queue.find(first)?.status)
        assertEquals(2, queue.find(first)?.attempts)
    }

    @Test
    fun `permanent error fails at once`() = runTest {
        val queue = queue()
        outcomes += SendOutcome.Failed("network_error", transient = false)
        val id = queue.enqueue(sms("a")).id
        backgroundScope.launch { queue.run() }
        advanceTimeBy(300_000)
        runCurrent()
        assertEquals(1, sends.size)
        assertEquals("network_error", queue.find(id)?.error?.code)
    }

    @Test
    fun `opt-out checked when queuing and again right before sending`() = runTest {
        val queue = queue()
        optedOut += "+33600000009"
        assertThrows(OptedOutException::class.java) {
            kotlinx.coroutines.runBlocking { queue.enqueue(sms("x", phone = "+33600000009")) }
        }
        val allowed = queue.enqueue(sms("forced", phone = "+33600000009").copy(ignoreOptOut = true)).id

        val waiting = queue.enqueue(sms("w", phone = "+33600000002")).id
        optedOut += "+33600000002" // STOP received while waiting
        backgroundScope.launch { queue.run() }
        advanceTimeBy(10_000)
        runCurrent()

        assertEquals(listOf("forced"), sends.map { it.second })
        assertEquals(MessageState.SENT, queue.find(allowed)?.status)
        assertEquals("opted_out", queue.find(waiting)?.error?.code)
    }

    @Test
    fun `queue capacity`() = runTest {
        settings = settings.copy(queueCapacity = 2)
        val queue = queue()
        queue.enqueue(sms("a"))
        queue.enqueue(sms("b"))
        assertThrows(QueueFullException::class.java) { kotlinx.coroutines.runBlocking { queue.enqueue(sms("c")) } }
    }

    @Test
    fun `delivery report turns sent into delivered`() = runTest {
        val queue = queue()
        val id = queue.enqueue(sms("a", deliveryReport = true)).id
        backgroundScope.launch { queue.run() }
        runCurrent()
        assertEquals(MessageState.SENT, queue.find(id)?.status)

        queue.onDeliveryReport(id, delivered = true)
        assertEquals(MessageState.DELIVERED, queue.find(id)?.status)
        assertEquals(listOf(MessageState.SENT, MessageState.DELIVERED), changes.map { it.status })
    }

    @Test
    fun `restart - a message left sending is sent again, its image deleted once finished`() = runTest {
        val image = tmp.newFile("x.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        dao.insert(
            QueueItemEntity(
                id = "left", kind = MessageKind.API, type = MessageType.MMS, priority = 0, phone = "+33600000001",
                text = null, subject = null, mediaPath = image.absolutePath, mediaContentType = "image/jpeg",
                reference = "left", deliveryReport = false, ignoreOptOut = false, status = QueueStatus.SENDING,
                attempts = 1, nextAttemptAt = 0, createdAt = 0, updatedAt = 0,
            ),
        )
        val queue = queue()
        backgroundScope.launch { queue.run() }
        runCurrent()
        assertEquals(listOf(0L to "left"), sends)
        assertEquals(2, queue.find("left")?.attempts)
        assertFalse(image.exists())
    }
}
