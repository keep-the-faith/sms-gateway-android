package pro.ktf.smsgateway.testing

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import pro.ktf.smsgateway.data.db.WebhookOutboxDao
import pro.ktf.smsgateway.data.db.WebhookOutboxEntity

/** In-memory WebhookOutboxDao with the same semantics as the Room queries (per-key ordering). */
class FakeWebhookOutboxDao : WebhookOutboxDao {
    private val events = MutableStateFlow<List<WebhookOutboxEntity>>(emptyList())
    private var seq = 0L

    val all: List<WebhookOutboxEntity> get() = events.value

    override suspend fun insert(event: WebhookOutboxEntity): Long = synchronized(this) {
        val assigned = ++seq
        events.value = events.value + event.copy(seq = assigned)
        assigned
    }

    override suspend fun deliverable(now: Long, limit: Int): List<WebhookOutboxEntity> =
        heads().filter { it.nextAttemptAt <= now }.sortedBy { it.seq }.take(limit)

    /** Events with no older event of the same ordering key. */
    private fun heads(): List<WebhookOutboxEntity> {
        val list = events.value
        return list.filter { e -> list.none { p -> e.orderingKey != null && p.orderingKey == e.orderingKey && p.seq < e.seq } }
    }

    override suspend fun reschedule(seq: Long, attempts: Int, nextAttemptAt: Long) = events.update { list ->
        list.map { if (it.seq == seq) it.copy(attempts = attempts, nextAttemptAt = nextAttemptAt) else it }
    }

    override suspend fun delete(seq: Long) = events.update { list -> list.filterNot { it.seq == seq } }

    override suspend fun deleteCreatedBefore(before: Long): Int {
        val old = events.value.count { it.createdAt < before }
        events.update { list -> list.filterNot { it.createdAt < before } }
        return old
    }

    override suspend fun nextAttemptAt(): Long? = heads().minOfOrNull { it.nextAttemptAt }

    override suspend fun deleteAll() = events.update { emptyList() }

    override fun observeCount(): Flow<Int> = events.map { it.size }
}
