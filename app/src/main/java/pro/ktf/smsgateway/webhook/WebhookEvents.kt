package pro.ktf.smsgateway.webhook

import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import pro.ktf.smsgateway.messaging.MessageState
import pro.ktf.smsgateway.messaging.MessageStatus
import java.time.Instant

object WebhookEventType {
    const val OPTOUT_CREATED = "optout.created"
    const val OPTOUT_DELETED = "optout.deleted"
    const val MESSAGE_SENT = "message.sent"
    const val MESSAGE_DELIVERED = "message.delivered"
    const val MESSAGE_FAILED = "message.failed"
    const val PING = "ping"
}

/** Stores an event for delivery. [orderingKey]: events with the same key are delivered in order. */
fun interface WebhookEmitter {
    suspend fun emit(event: String, orderingKey: String?, data: JsonObjectBuilder.() -> Unit)
}

/** `message.*` events from the queue's status changes. Message text is never included. */
class MessageWebhookEvents(private val emitter: WebhookEmitter) {
    suspend fun onStatusChange(status: MessageStatus) {
        val at = Instant.ofEpochMilli(status.updatedAt).toString()
        when (status.status) {
            MessageState.SENT -> emitter.emit(WebhookEventType.MESSAGE_SENT, status.to) {
                common(status)
                put("type", status.type)
                put("segments", status.segments)
                put("sentAt", at)
            }
            MessageState.DELIVERED -> emitter.emit(WebhookEventType.MESSAGE_DELIVERED, status.to) {
                common(status)
                put("deliveredAt", at)
            }
            MessageState.FAILED -> emitter.emit(WebhookEventType.MESSAGE_FAILED, status.to) {
                common(status)
                put("type", status.type)
                putJsonObject("error") {
                    put("code", status.error?.code)
                    put("message", status.error?.message)
                }
                put("failedAt", at)
            }
        }
    }

    private fun JsonObjectBuilder.common(status: MessageStatus) {
        put("id", status.id)
        put("reference", status.reference)
        put("to", status.to)
    }
}

/** `{ "id", "event", "createdAt", "data" }`, the body POSTed to the webhook. */
fun webhookPayload(id: String, event: String, createdAt: Long, data: JsonObjectBuilder.() -> Unit): String =
    buildJsonObject {
        put("id", id)
        put("event", event)
        put("createdAt", Instant.ofEpochMilli(createdAt).toString())
        putJsonObject("data", data)
    }.toString()
