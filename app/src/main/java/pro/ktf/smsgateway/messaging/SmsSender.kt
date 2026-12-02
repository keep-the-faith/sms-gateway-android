package pro.ktf.smsgateway.messaging

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.telephony.SmsMessage
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import pro.ktf.smsgateway.prototype.EventLog
import pro.ktf.smsgateway.prototype.maskPhone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sends SMS (multipart when needed) and awaits the `sentIntent` results. Delivery reports arrive
 * later and are passed to [onDeliveryReport] once every part has reported.
 */
class SmsSender(
    private val context: Context,
    private val events: EventLog,
    private val onDeliveryReport: (id: String, delivered: Boolean) -> Unit = { _, _ -> },
) {

    data class Result(
        /** `ok`, an SmsManager error name, or `timeout`. */
        val status: String,
        val durationMs: Long,
    )

    private class Pending(val to: String, val parts: Int, val startedAt: Long) {
        val sentCodes = arrayOfNulls<Int>(parts)
        val networkErrorCodes = arrayOfNulls<Int>(parts)
        val deliveryStatuses = arrayOfNulls<String>(parts)
        val sent = CompletableDeferred<String>()
    }

    private val pending = ConcurrentHashMap<String, Pending>()
    private val requestCodes = AtomicInteger()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getStringExtra(EXTRA_ID) ?: return
            val part = intent.getIntExtra(EXTRA_PART, 0)
            val entry = pending[id] ?: return
            when (intent.action) {
                ACTION_SENT -> onSent(entry, part, resultCode, intent.getIntExtra(EXTRA_ERROR_CODE, -1).takeIf { it != -1 })
                ACTION_DELIVERED -> onDelivered(id, entry, part, intent)
            }
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(ACTION_SENT)
            addAction(ACTION_DELIVERED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    suspend fun send(
        id: String,
        to: String,
        text: String,
        deliveryReport: Boolean,
        subscriptionId: Int = -1,
        timeoutMs: Long = 60_000,
    ): Result {
        purgeStale()
        val manager = context.smsManager(subscriptionId)
        val parts = manager.divideMessage(text)
        val entry = Pending(to, parts.size, System.currentTimeMillis())
        pending[id] = entry

        val sentIntents = ArrayList((0 until parts.size).map { pendingIntent(ACTION_SENT, id, it) })
        val deliveryIntents = if (deliveryReport) {
            ArrayList((0 until parts.size).map { pendingIntent(ACTION_DELIVERED, id, it) })
        } else {
            null
        }

        try {
            if (parts.size == 1) {
                manager.sendTextMessage(to, null, text, sentIntents[0], deliveryIntents?.get(0))
            } else {
                manager.sendMultipartTextMessage(to, null, parts, sentIntents, deliveryIntents)
            }
        } catch (e: Exception) {
            pending.remove(id)
            throw e
        }

        val status = withTimeoutOrNull(timeoutMs) { entry.sent.await() } ?: "timeout"
        val durationMs = System.currentTimeMillis() - entry.startedAt
        // Cause reported by the modem / network for a failed part, logged for diagnosis.
        val networkErrorCode = if (status == "ok") null else entry.networkErrorCodes.firstOrNull { it != null }
        val cause = networkErrorCode?.let { " (network error code $it)" }.orEmpty()
        events.add("sms.result", "${maskPhone(to)} ${parts.size} part(s) → $status$cause in $durationMs ms")
        if (!deliveryReport || status != "ok") pending.remove(id)
        return Result(status, durationMs)
    }

    private fun onSent(entry: Pending, part: Int, code: Int, networkErrorCode: Int?) {
        synchronized(entry) {
            entry.sentCodes[part] = code
            entry.networkErrorCodes[part] = networkErrorCode
            if (entry.sentCodes.any { it == null }) return
        }
        val firstError = entry.sentCodes.firstOrNull { it != Activity.RESULT_OK }
        entry.sent.complete(if (firstError == null) "ok" else smsResultName(firstError))
    }

    private fun onDelivered(id: String, entry: Pending, part: Int, intent: Intent) {
        val pdu = intent.getByteArrayExtra("pdu")
        val format = intent.getStringExtra("format")
        val status = if (pdu == null) {
            "unknown"
        } else {
            // TP-Status (3GPP TS 23.040): 0x00-0x1F done, 0x20-0x3F still trying, 0x40+ failed.
            val tpStatus = SmsMessage.createFromPdu(pdu, format)?.status ?: -1
            when {
                tpStatus < 0 -> "unknown"
                tpStatus < 0x20 -> "delivered"
                tpStatus < 0x40 -> "pending"
                else -> "failed"
            }
        }
        val finalStatus = synchronized(entry) {
            entry.deliveryStatuses[part] = status
            if (status == "pending" || entry.deliveryStatuses.any { it == null }) return
            entry.deliveryStatuses.firstOrNull { it != "delivered" } ?: "delivered"
        }
        pending.remove(id)
        val elapsed = System.currentTimeMillis() - entry.startedAt
        events.add("sms.delivery", "${maskPhone(entry.to)} id=$id → $finalStatus after $elapsed ms")
        when (finalStatus) {
            "delivered" -> onDeliveryReport(id, true)
            "failed" -> onDeliveryReport(id, false)
        }
    }

    /** Reports that never came: forget them after 48 h (the message stays `sent`). */
    private fun purgeStale() {
        val limit = System.currentTimeMillis() - DELIVERY_WAIT_MS
        pending.entries.removeAll { it.value.startedAt < limit }
    }

    private fun pendingIntent(action: String, id: String, part: Int): PendingIntent {
        val intent = Intent(action)
            .setPackage(context.packageName)
            .putExtra(EXTRA_ID, id)
            .putExtra(EXTRA_PART, part)
        // Mutable: the telephony stack fills in extras (delivery PDU, error codes).
        return PendingIntent.getBroadcast(
            context,
            requestCodes.incrementAndGet(),
            intent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ONE_SHOT,
        )
    }

    private companion object {
        const val ACTION_SENT = "pro.ktf.smsgateway.SMS_SENT"
        const val ACTION_DELIVERED = "pro.ktf.smsgateway.SMS_DELIVERED"
        const val EXTRA_ID = "id"
        const val EXTRA_PART = "part"
        /** Filled in by telephony on failure: RP cause (GSM) or similar network-specific code. */
        const val EXTRA_ERROR_CODE = "errorCode"
        const val DELIVERY_WAIT_MS = 48 * 3_600_000L
    }
}
