package pro.ktf.smsgateway.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** One row per phone number that ever opted out. `opted_in` rows only serve `GET /v1/optout?since=` (30 days). */
@Entity(tableName = "optout", indices = [Index("updatedAt")])
data class OptOutEntity(
    /** E.164. */
    @PrimaryKey val phone: String,
    /** [OptOutStatus]. */
    val status: String,
    /** Keyword received (`STOP`, `START`…), null for an API change. */
    val keyword: String?,
    /** `sms`, `mms` or `api`. */
    val source: String,
    /** Epoch millis. */
    val updatedAt: Long,
)

object OptOutStatus {
    const val OPTED_OUT = "opted_out"
    const val OPTED_IN = "opted_in"
}

/**
 * A message waiting to be sent. Deleted as soon as it is finished: there is no message history.
 * Arrival order is [seq]; [priority] puts system messages (STOP/START confirmations) first.
 */
@Entity(
    tableName = "queue_item",
    indices = [Index(value = ["id"], unique = true), Index(value = ["status", "priority", "seq"])],
)
data class QueueItemEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    /** Public message ID (ULID). */
    val id: String,
    /** `api` or `system`. */
    val kind: String,
    /** `sms` or `mms`. */
    val type: String,
    /** [QueuePriority]. */
    val priority: Int,
    val phone: String,
    val text: String?,
    val subject: String?,
    /** MMS only: converted image, stored in the app's private files until sent. */
    val mediaPath: String?,
    val mediaContentType: String?,
    val reference: String?,
    val deliveryReport: Boolean,
    val ignoreOptOut: Boolean,
    /** [QueueStatus]. */
    val status: String,
    val attempts: Int = 0,
    /** Error code of the last failed attempt, while the message waits for a retry. */
    val lastError: String? = null,
    /** Epoch millis: retries are delayed. */
    val nextAttemptAt: Long,
    val createdAt: Long,
    val updatedAt: Long,
)

object QueuePriority {
    const val NORMAL = 0
    const val HIGH = 1
}

object QueueStatus {
    const val QUEUED = "queued"
    const val SENDING = "sending"
}

/** Webhook event waiting for a `2xx`. Events sharing an [orderingKey] (phone number) are delivered in [seq] order. */
@Entity(tableName = "webhook_outbox", indices = [Index(value = ["id"], unique = true), Index("orderingKey")])
data class WebhookOutboxEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    /** Delivery ID (ULID), sent as `X-Gateway-Delivery` and used by receivers to deduplicate. */
    val id: String,
    val event: String,
    val orderingKey: String?,
    /** JSON body, signed when sent. */
    val payload: String,
    val attempts: Int = 0,
    val nextAttemptAt: Long,
    val createdAt: Long,
)
