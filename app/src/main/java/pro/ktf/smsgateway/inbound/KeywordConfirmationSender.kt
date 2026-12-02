package pro.ktf.smsgateway.inbound

import kotlinx.coroutines.CancellationException
import pro.ktf.smsgateway.data.db.QueuePriority
import pro.ktf.smsgateway.data.settings.Settings
import pro.ktf.smsgateway.messaging.MessageKind
import pro.ktf.smsgateway.messaging.MessageType
import pro.ktf.smsgateway.messaging.NewMessage
import pro.ktf.smsgateway.util.SmsEncoding

/** What the confirmation sender needs from the queue (QueueManager in the app). */
fun interface SystemMessageQueue {
    suspend fun enqueue(message: NewMessage)
}

/**
 * STOP and START confirmation SMS (plan §6.1): high priority, at most one per number and per type
 * every 24 h (in memory, cleared on restart), each with its own on/off setting and text.
 */
class KeywordConfirmationSender(
    private val queue: SystemMessageQueue,
    private val settings: () -> Settings,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lastSent = HashMap<Pair<String, KeywordType>, Long>()

    /** True if a confirmation was queued. */
    suspend fun confirm(phone: String, type: KeywordType): Boolean {
        val current = settings()
        val (enabled, text) = when (type) {
            KeywordType.STOP -> current.stopConfirmationEnabled to current.stopConfirmationText
            KeywordType.START -> current.startConfirmationEnabled to current.startConfirmationText
        }
        if (!enabled || text.isBlank()) return false

        val now = clock()
        synchronized(lastSent) {
            val previous = lastSent[phone to type]
            if (previous != null && now - previous < RATE_LIMIT_MS) return false
            lastSent[phone to type] = now
            lastSent.values.removeAll { now - it >= RATE_LIMIT_MS }
        }
        try {
            queue.enqueue(
                NewMessage(
                    type = MessageType.SMS,
                    phone = phone,
                    text = text,
                    reference = if (type == KeywordType.STOP) OPTOUT_REFERENCE else OPTIN_REFERENCE,
                    kind = MessageKind.SYSTEM,
                    priority = QueuePriority.HIGH,
                    // The number has just opted out: the STOP confirmation must still go out. The START
                    // confirmation goes through the check, so a new STOP before it is sent cancels it.
                    ignoreOptOut = type == KeywordType.STOP,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not queued (e.g. a STOP arrived just before a START confirmation): it does not count.
            synchronized(lastSent) { lastSent.remove(phone to type) }
            return false
        }
        return true
    }

    companion object {
        const val OPTOUT_REFERENCE = "system:optout-confirmation"
        const val OPTIN_REFERENCE = "system:optin-confirmation"
        private const val RATE_LIMIT_MS = 24 * 3_600_000L

        /** Settings check: a confirmation must fit in a single GSM-7 SMS. Null when valid. */
        fun validateText(text: String): String? {
            if (text.isBlank()) return "The text cannot be empty"
            val length = SmsEncoding.measure(text)
            return when {
                length.encoding != SmsEncoding.GSM7 -> "Use only GSM-7 characters (no emoji or special characters)"
                length.segments > 1 -> "The text must fit in one SMS (160 GSM-7 characters, ${length.units} used)"
                else -> null
            }
        }
    }
}
