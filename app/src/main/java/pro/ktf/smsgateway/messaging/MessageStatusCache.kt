package pro.ktf.smsgateway.messaging

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Final statuses kept **in memory only** (cleared on restart): at most [maxEntries], for at most
 * [ttlMillis]. A message sent with a delivery report is kept apart until the report arrives, for
 * at most [deliveryWaitMillis], so that the report can still be matched after LRU eviction.
 */
class MessageStatusCache(
    private val maxEntries: Int = 1_000,
    private val ttlMillis: Long = 24 * HOUR,
    private val deliveryWaitMillis: Long = 48 * HOUR,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val entries = LinkedHashMap<String, MessageStatus>()
    private val awaitingDelivery = HashMap<String, MessageStatus>()
    private val _revision = MutableStateFlow(0L)

    /** Changes on every update, so that the screen knows when to read [recent] again. */
    val revision: StateFlow<Long> = _revision

    @Synchronized
    fun put(status: MessageStatus, awaitingDeliveryReport: Boolean = false) {
        entries.remove(status.id)
        entries[status.id] = status
        if (awaitingDeliveryReport) awaitingDelivery[status.id] = status else awaitingDelivery.remove(status.id)
        prune()
        _revision.value++
    }

    @Synchronized
    fun get(id: String): MessageStatus? {
        prune()
        return entries[id] ?: awaitingDelivery[id]
    }

    /** Applies a delivery report. Null if the message is unknown or its wait has expired. */
    @Synchronized
    fun completeDelivery(id: String, delivered: Boolean): MessageStatus? {
        prune()
        val current = awaitingDelivery.remove(id) ?: return null
        val updated = current.copy(
            status = if (delivered) MessageState.DELIVERED else MessageState.FAILED,
            error = if (delivered) null else MessageError("delivery_failed", "The carrier reported the message as not delivered"),
            updatedAt = clock(),
        )
        entries.remove(id)
        entries[id] = updated
        prune()
        _revision.value++
        return updated
    }

    /** Most recent first, for the screen. */
    @Synchronized
    fun recent(limit: Int): List<MessageStatus> {
        prune()
        return entries.values.toList().asReversed().take(limit)
    }

    private fun prune() {
        val now = clock()
        entries.values.removeAll { now - it.updatedAt > ttlMillis }
        awaitingDelivery.values.removeAll { now - it.updatedAt > deliveryWaitMillis }
        val iterator = entries.keys.iterator()
        while (entries.size > maxEntries && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}
