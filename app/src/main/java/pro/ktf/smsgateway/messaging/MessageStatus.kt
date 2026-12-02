package pro.ktf.smsgateway.messaging

/** Message statuses exposed by `GET /v1/messages/{id}` and the webhook. */
object MessageState {
    const val QUEUED = "queued"
    const val SENDING = "sending"
    const val SENT = "sent"
    const val DELIVERED = "delivered"
    const val FAILED = "failed"
}

object MessageType {
    const val SMS = "sms"
    const val MMS = "mms"
}

object MessageKind {
    /** Created through the API. */
    const val API = "api"
    /** Created by the gateway itself (STOP / START confirmations). */
    const val SYSTEM = "system"
}

data class MessageError(val code: String, val message: String)

/** What is known about a message. Never contains the text or the image. */
data class MessageStatus(
    val id: String,
    val reference: String?,
    val type: String,
    val to: String,
    val status: String,
    val error: MessageError?,
    val attempts: Int,
    val createdAt: Long,
    val updatedAt: Long,
    /** SMS only: number of SMS the text needed (for `message.sent`). */
    val segments: Int? = null,
)
