package pro.ktf.smsgateway.messaging

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import pro.ktf.smsgateway.data.db.QueueDao
import pro.ktf.smsgateway.data.db.QueueItemEntity
import pro.ktf.smsgateway.data.db.QueuePriority
import pro.ktf.smsgateway.data.db.QueueStatus
import pro.ktf.smsgateway.data.settings.Settings
import pro.ktf.smsgateway.util.SmsEncoding
import pro.ktf.smsgateway.util.Ulid
import java.io.File

data class NewMessage(
    val type: String,
    val phone: String,
    val text: String?,
    val subject: String? = null,
    val mediaPath: String? = null,
    val mediaContentType: String? = null,
    val reference: String? = null,
    val deliveryReport: Boolean = false,
    /** Only true once the "Allow ignoreOptOut" setting has been checked, or for a STOP confirmation. */
    val ignoreOptOut: Boolean = false,
    val kind: String = MessageKind.API,
    val priority: Int = QueuePriority.NORMAL,
    val id: String = Ulid.next(),
)

data class Enqueued(val id: String, val queuePosition: Int)

class QueueFullException : RuntimeException("The send queue is full")
class OptedOutException : RuntimeException("The recipient has opted out")

/**
 * Single send queue, one message at a time: high priority first, then arrival order, with a
 * delay between two sends. Items are stored in Room only to survive a restart, and deleted as soon
 * as they are finished; the final status then lives in the [MessageStatusCache].
 */
class QueueManager(
    private val dao: QueueDao,
    private val optOuts: OptOutChecker,
    private val sender: MessageSender,
    private val statuses: MessageStatusCache,
    private val settings: () -> Settings,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Called on every status change after queuing: `message.*` webhook events. */
    private val onStatusChange: suspend (MessageStatus) -> Unit = {},
) {
    private val wakeUp = Channel<Unit>(Channel.CONFLATED)
    private val enqueueMutex = Mutex()

    /**
     * System messages (STOP / START confirmations) are never refused for capacity: they are rare
     * and the opt-out law requires them to be answered.
     * @throws QueueFullException @throws OptedOutException
     */
    suspend fun enqueue(message: NewMessage): Enqueued {
        if (!message.ignoreOptOut && optOuts.isOptedOut(message.phone)) throw OptedOutException()
        val now = clock()
        val seq = enqueueMutex.withLock {
            if (message.kind != MessageKind.SYSTEM && dao.count() >= settings().queueCapacity) throw QueueFullException()
            dao.insert(
                QueueItemEntity(
                    id = message.id,
                    kind = message.kind,
                    type = message.type,
                    priority = message.priority,
                    phone = message.phone,
                    text = message.text,
                    subject = message.subject,
                    mediaPath = message.mediaPath,
                    mediaContentType = message.mediaContentType,
                    reference = message.reference,
                    deliveryReport = message.deliveryReport,
                    ignoreOptOut = message.ignoreOptOut,
                    status = QueueStatus.QUEUED,
                    nextAttemptAt = now,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }
        wakeUp.trySend(Unit)
        return Enqueued(message.id, dao.position(message.priority, seq))
    }

    /** Queued or sending (from Room), or finished recently (from memory). */
    suspend fun find(id: String): MessageStatus? = dao.get(id)?.toStatus() ?: statuses.get(id)

    /** Delivery report for an SMS sent with `deliveryReport: true`. */
    suspend fun onDeliveryReport(id: String, delivered: Boolean) {
        statuses.completeDelivery(id, delivered)?.let { onStatusChange(it) }
    }

    /** Worker loop: runs until cancelled. */
    suspend fun run() {
        dao.resetSending()
        while (true) {
            val now = clock()
            val item = dao.next(now)
            if (item == null) {
                val nextAt = dao.nextAttemptAt()
                if (nextAt == null) wakeUp.receive() else withTimeoutOrNull((nextAt - now).coerceAtLeast(1)) { wakeUp.receive() }
                continue
            }
            process(item)
            delay(settings().sendDelayMs)
        }
    }

    private suspend fun process(item: QueueItemEntity) {
        val attempts = item.attempts + 1
        dao.update(item.id, QueueStatus.SENDING, attempts, item.lastError, item.nextAttemptAt, clock())

        if (!item.ignoreOptOut && optOuts.isOptedOut(item.phone)) {
            finish(item, attempts, MessageState.FAILED, "opted_out")
            return
        }
        val outcome = try {
            sender.send(item)
        } catch (e: Exception) {
            SendOutcome.Failed("generic_failure", transient = false)
        }
        when (outcome) {
            SendOutcome.Sent -> finish(item, attempts, MessageState.SENT, null)
            is SendOutcome.Failed ->
                if (outcome.transient && attempts <= RETRY_DELAYS_MS.size) {
                    val now = clock()
                    dao.update(item.id, QueueStatus.QUEUED, attempts, outcome.code, now + RETRY_DELAYS_MS[attempts - 1], now)
                } else {
                    finish(item, attempts, MessageState.FAILED, outcome.code)
                }
        }
    }

    private suspend fun finish(item: QueueItemEntity, attempts: Int, state: String, errorCode: String?) {
        dao.delete(item.id)
        item.mediaPath?.let { File(it).delete() }
        val status = item.toStatus().copy(
            status = state,
            error = errorCode?.let { MessageError(it, SendErrors.message(it)) },
            attempts = attempts,
            updatedAt = clock(),
            segments = if (item.type == MessageType.SMS) SmsEncoding.measure(item.text.orEmpty()).segments else null,
        )
        val awaitingReport = state == MessageState.SENT && item.type == MessageType.SMS && item.deliveryReport
        statuses.put(status, awaitingReport)
        onStatusChange(status)
    }

    private fun QueueItemEntity.toStatus() = MessageStatus(
        id = id,
        reference = reference,
        type = type,
        to = phone,
        status = if (status == QueueStatus.SENDING) MessageState.SENDING else MessageState.QUEUED,
        // Last failed attempt, so that a message waiting for a retry tells why.
        error = lastError?.let { MessageError(it, SendErrors.message(it)) },
        attempts = attempts,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    companion object {
        /** Two more attempts for transient errors: after 30 s, then after 2 min. */
        val RETRY_DELAYS_MS = listOf(30_000L, 120_000L)
    }
}
