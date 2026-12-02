package pro.ktf.smsgateway.testing

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import pro.ktf.smsgateway.data.db.QueueDao
import pro.ktf.smsgateway.data.db.QueueItemEntity
import pro.ktf.smsgateway.data.db.QueueStatus

/** In-memory QueueDao with the same semantics as the Room queries. */
class FakeQueueDao : QueueDao {
    private val items = MutableStateFlow<List<QueueItemEntity>>(emptyList())
    private var seq = 0L

    val all: List<QueueItemEntity> get() = items.value

    override suspend fun insert(item: QueueItemEntity): Long = synchronized(this) {
        val assigned = ++seq
        items.value = items.value + item.copy(seq = assigned)
        assigned
    }

    override suspend fun count(): Int = items.value.size

    override suspend fun get(id: String): QueueItemEntity? = items.value.firstOrNull { it.id == id }

    override suspend fun next(now: Long): QueueItemEntity? = items.value
        .filter { it.status == QueueStatus.QUEUED && it.nextAttemptAt <= now }
        .sortedWith(compareByDescending<QueueItemEntity> { it.priority }.thenBy { it.seq })
        .firstOrNull()

    override suspend fun nextAttemptAt(): Long? =
        items.value.filter { it.status == QueueStatus.QUEUED }.minOfOrNull { it.nextAttemptAt }

    override suspend fun update(id: String, status: String, attempts: Int, lastError: String?, nextAttemptAt: Long, now: Long) = items.update { list ->
        list.map {
            if (it.id == id) it.copy(status = status, attempts = attempts, lastError = lastError, nextAttemptAt = nextAttemptAt, updatedAt = now) else it
        }
    }

    override suspend fun delete(id: String) = items.update { list -> list.filterNot { it.id == id } }

    override suspend fun resetSending(): Int {
        val count = items.value.count { it.status == QueueStatus.SENDING }
        items.update { list -> list.map { if (it.status == QueueStatus.SENDING) it.copy(status = QueueStatus.QUEUED) else it } }
        return count
    }

    override suspend fun position(priority: Int, seq: Long): Int =
        items.value.count { it.priority > priority || (it.priority == priority && it.seq <= seq) }

    override fun observeAll(): Flow<List<QueueItemEntity>> = items

    override fun observeCount(): Flow<Int> = items.map { it.size }
}
