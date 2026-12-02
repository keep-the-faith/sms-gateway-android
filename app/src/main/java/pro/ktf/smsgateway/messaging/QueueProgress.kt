package pro.ktf.smsgateway.messaging

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Current batch, for the circular progress on the screen (plan §5.3). */
data class QueueProgress(val pending: Int = 0, val done: Int = 0, val failed: Int = 0) {
    val total: Int get() = pending + done
    val fraction: Float get() = if (total == 0) 0f else done.toFloat() / total
}

/**
 * Counts the messages finished since the current batch started. A new batch starts when messages
 * arrive after the queue has been empty for [resetAfterMillis]; the last batch stays visible until then.
 */
class QueueProgressTracker(
    private val clock: () -> Long = System::currentTimeMillis,
    private val resetAfterMillis: Long = 60_000,
) {
    private val _state = MutableStateFlow(QueueProgress())
    val state: StateFlow<QueueProgress> = _state
    private var emptySince: Long? = clock()
    /** IDs already counted: a delivery report after `sent` must not count twice. */
    private val counted = LinkedHashSet<String>()

    /** Number of messages in the queue (queued or sending). */
    @Synchronized
    fun onPending(count: Int) {
        val now = clock()
        val since = emptySince
        var current = _state.value
        if (count > 0 && since != null && now - since >= resetAfterMillis) current = QueueProgress()
        emptySince = if (count == 0) since ?: now else null
        _state.value = current.copy(pending = count)
    }

    /** Every status change from the queue; only the first `sent` or `failed` of a message counts. */
    @Synchronized
    fun onStatusChange(status: MessageStatus) {
        if (status.status != MessageState.SENT && status.status != MessageState.FAILED) return
        if (!counted.add(status.id)) return
        if (counted.size > MAX_REMEMBERED) counted.remove(counted.first())
        val current = _state.value
        _state.value = current.copy(
            done = current.done + 1,
            failed = current.failed + if (status.status == MessageState.FAILED) 1 else 0,
        )
    }

    private companion object {
        const val MAX_REMEMBERED = 2_000
    }
}
