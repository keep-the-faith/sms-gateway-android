package pro.ktf.smsgateway.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface OptOutDao {
    @Query("SELECT * FROM optout WHERE phone = :phone")
    suspend fun get(phone: String): OptOutEntity?

    @Upsert
    suspend fun upsert(entity: OptOutEntity)

    @Query("SELECT COUNT(*) FROM optout WHERE status = 'opted_out'")
    fun observeOptedOutCount(): Flow<Int>

    /** Opted-out numbers, keyset pagination on (updatedAt, phone). */
    @Query(
        """SELECT * FROM optout WHERE status = 'opted_out'
           AND (updatedAt > :afterUpdatedAt OR (updatedAt = :afterUpdatedAt AND phone > :afterPhone))
           ORDER BY updatedAt, phone LIMIT :limit""",
    )
    suspend fun optedOutPage(afterUpdatedAt: Long, afterPhone: String, limit: Int): List<OptOutEntity>

    /** Every change (opt-outs and opt-ins) after [since], same pagination. */
    @Query(
        """SELECT * FROM optout WHERE updatedAt > :since
           AND (updatedAt > :afterUpdatedAt OR (updatedAt = :afterUpdatedAt AND phone > :afterPhone))
           ORDER BY updatedAt, phone LIMIT :limit""",
    )
    suspend fun changesPage(since: Long, afterUpdatedAt: Long, afterPhone: String, limit: Int): List<OptOutEntity>

    /** Every row, for the CSV export. */
    @Query("SELECT * FROM optout ORDER BY updatedAt, phone")
    suspend fun all(): List<OptOutEntity>

    @Query("DELETE FROM optout WHERE status = 'opted_in' AND updatedAt < :before")
    suspend fun deleteOptedInBefore(before: Long): Int
}

@Dao
interface QueueDao {
    @Insert
    suspend fun insert(item: QueueItemEntity): Long

    @Query("SELECT COUNT(*) FROM queue_item")
    suspend fun count(): Int

    @Query("SELECT * FROM queue_item WHERE id = :id")
    suspend fun get(id: String): QueueItemEntity?

    /** Next message to send: high priority first, then arrival order. */
    @Query(
        """SELECT * FROM queue_item WHERE status = 'queued' AND nextAttemptAt <= :now
           ORDER BY priority DESC, seq ASC LIMIT 1""",
    )
    suspend fun next(now: Long): QueueItemEntity?

    /** Earliest retry time among waiting messages, to know how long to sleep. */
    @Query("SELECT MIN(nextAttemptAt) FROM queue_item WHERE status = 'queued'")
    suspend fun nextAttemptAt(): Long?

    @Query(
        """UPDATE queue_item SET status = :status, attempts = :attempts, lastError = :lastError,
           nextAttemptAt = :nextAttemptAt, updatedAt = :now WHERE id = :id""",
    )
    suspend fun update(id: String, status: String, attempts: Int, lastError: String?, nextAttemptAt: Long, now: Long)

    @Query("DELETE FROM queue_item WHERE id = :id")
    suspend fun delete(id: String)

    /** After a restart, a message that was being sent goes back to the queue. */
    @Query("UPDATE queue_item SET status = 'queued' WHERE status = 'sending'")
    suspend fun resetSending(): Int

    /** 1-based position in send order of the item ([priority], [seq]), counting the one being sent. */
    @Query("SELECT COUNT(*) FROM queue_item WHERE priority > :priority OR (priority = :priority AND seq <= :seq)")
    suspend fun position(priority: Int, seq: Long): Int

    @Query("SELECT * FROM queue_item ORDER BY priority DESC, seq ASC")
    fun observeAll(): Flow<List<QueueItemEntity>>

    @Query("SELECT COUNT(*) FROM queue_item")
    fun observeCount(): Flow<Int>
}

@Dao
interface WebhookOutboxDao {
    @Insert
    suspend fun insert(event: WebhookOutboxEntity): Long

    /**
     * Events ready to send: for each ordering key, only the oldest one, so that events about one
     * phone number are never delivered out of order. Events without a key are independent.
     */
    @Query(
        """SELECT * FROM webhook_outbox AS o WHERE o.nextAttemptAt <= :now
           AND NOT EXISTS (SELECT 1 FROM webhook_outbox AS p WHERE p.orderingKey = o.orderingKey AND p.seq < o.seq)
           ORDER BY o.seq LIMIT :limit""",
    )
    suspend fun deliverable(now: Long, limit: Int): List<WebhookOutboxEntity>

    @Query("UPDATE webhook_outbox SET attempts = :attempts, nextAttemptAt = :nextAttemptAt WHERE seq = :seq")
    suspend fun reschedule(seq: Long, attempts: Int, nextAttemptAt: Long)

    @Query("DELETE FROM webhook_outbox WHERE seq = :seq")
    suspend fun delete(seq: Long)

    /** Events are given up after 24 h. */
    @Query("DELETE FROM webhook_outbox WHERE createdAt < :before")
    suspend fun deleteCreatedBefore(before: Long): Int

    /** When the next [deliverable] event is due: events waiting behind an older one of the same key do not count. */
    @Query(
        """SELECT MIN(o.nextAttemptAt) FROM webhook_outbox AS o
           WHERE NOT EXISTS (SELECT 1 FROM webhook_outbox AS p WHERE p.orderingKey = o.orderingKey AND p.seq < o.seq)""",
    )
    suspend fun nextAttemptAt(): Long?

    @Query("DELETE FROM webhook_outbox")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM webhook_outbox")
    fun observeCount(): Flow<Int>
}
