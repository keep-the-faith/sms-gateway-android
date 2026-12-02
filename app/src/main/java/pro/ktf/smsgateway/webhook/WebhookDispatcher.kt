package pro.ktf.smsgateway.webhook

import kotlinx.serialization.json.JsonObjectBuilder
import pro.ktf.smsgateway.data.db.WebhookOutboxDao
import pro.ktf.smsgateway.data.db.WebhookOutboxEntity
import pro.ktf.smsgateway.data.settings.Settings
import pro.ktf.smsgateway.util.Ulid

/**
 * Writes events to the Room outbox (filtered by the webhook settings) and asks for a delivery run.
 * Nothing is stored while no webhook URL is set.
 */
class WebhookDispatcher(
    private val dao: WebhookOutboxDao,
    private val settings: () -> Settings,
    private val requestDelivery: () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) : WebhookEmitter {

    override suspend fun emit(event: String, orderingKey: String?, data: JsonObjectBuilder.() -> Unit) {
        val current = settings()
        if (current.webhookUrl.isNullOrBlank()) return
        val enabled = when {
            event.startsWith("optout.") -> current.webhookOptOutEvents
            event.startsWith("message.") -> current.webhookMessageEvents
            else -> true
        }
        if (!enabled) return
        val now = clock()
        val id = Ulid.next(now)
        dao.insert(
            WebhookOutboxEntity(
                id = id,
                event = event,
                orderingKey = orderingKey,
                payload = webhookPayload(id, event, now, data),
                nextAttemptAt = now,
                createdAt = now,
            ),
        )
        requestDelivery()
    }
}
