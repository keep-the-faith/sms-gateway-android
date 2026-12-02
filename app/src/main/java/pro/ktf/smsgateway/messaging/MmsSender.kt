package pro.ktf.smsgateway.messaging

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import pro.ktf.smsgateway.messaging.pdu.PduHeaders
import pro.ktf.smsgateway.messaging.pdu.PduParser
import pro.ktf.smsgateway.messaging.pdu.SendConf
import pro.ktf.smsgateway.prototype.EventLog
import pro.ktf.smsgateway.prototype.maskPhone
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Sends an MMS: PDU → cache file → FileProvider URI → `sendMultimediaMessage` → await result. */
class MmsSender(private val context: Context, private val events: EventLog) {

    /** `ok`, an MMS error name (Android or carrier), or `timeout`. Details (HTTP status, carrier answer) go to the event log. */
    @JvmInline
    value class Result(val status: String)

    private class Outcome(val code: Int, val httpStatus: Int, val sendConf: ByteArray?)

    private val pending = ConcurrentHashMap<String, CompletableDeferred<Outcome>>()
    private val requestCodes = AtomicInteger()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getStringExtra(EXTRA_ID) ?: return
            pending.remove(id)?.complete(
                Outcome(
                    code = resultCode,
                    httpStatus = intent.getIntExtra(SmsManager.EXTRA_MMS_HTTP_STATUS, 0),
                    sendConf = intent.getByteArrayExtra(SmsManager.EXTRA_MMS_DATA),
                ),
            )
        }
    }

    init {
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION_MMS_SENT), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    suspend fun send(
        id: String,
        to: String,
        subject: String?,
        text: String?,
        image: MmsPduBuilder.Image,
        subscriptionId: Int = -1,
        timeoutMs: Long = 180_000,
    ): Result {
        val startedAt = System.currentTimeMillis()
        val pdu = MmsPduBuilder.build(context, to, subject, text, image)

        val dir = File(context.cacheDir, "mms").apply { mkdirs() }
        val file = File(dir, "$id.pdu").apply { writeBytes(pdu) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.mms", file)

        val deferred = CompletableDeferred<Outcome>()
        pending[id] = deferred
        val sentIntent = PendingIntent.getBroadcast(
            context,
            requestCodes.incrementAndGet(),
            Intent(ACTION_MMS_SENT).setPackage(context.packageName).putExtra(EXTRA_ID, id),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ONE_SHOT,
        )

        val outcome = try {
            context.smsManager(subscriptionId).sendMultimediaMessage(context, uri, null, null, sentIntent)
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            pending.remove(id)
            file.delete()
        }

        val details = mutableMapOf("pduBytes" to pdu.size.toString())
        val status = if (outcome == null) {
            "timeout"
        } else {
            details["httpStatus"] = outcome.httpStatus.toString()
            val conf = parseSendConf(outcome.sendConf)
            conf?.let {
                details["mmsResponseStatus"] = "0x%02X".format(it.responseStatus)
                it.messageId?.let { messageId -> details["mmsMessageId"] = String(messageId) }
            }
            // RESULT_OK only means the MMSC answered: its M-Send.conf says whether it accepted the message.
            mmsResultName(outcome.code).let { if (it == "ok" && conf != null) mmsResponseStatusName(conf.responseStatus) else it }
        }
        val durationMs = System.currentTimeMillis() - startedAt
        events.add("mms.result", "${maskPhone(to)} ${pdu.size} B → $status in $durationMs ms $details")
        return Result(status)
    }

    private fun parseSendConf(data: ByteArray?): SendConf? = data?.let {
        runCatching { PduParser(it, true).parse() as? SendConf }.getOrNull()
            ?.takeIf { conf -> conf.messageType == PduHeaders.MESSAGE_TYPE_SEND_CONF }
    }

    private companion object {
        const val ACTION_MMS_SENT = "pro.ktf.smsgateway.MMS_SENT"
        const val EXTRA_ID = "id"
    }
}
