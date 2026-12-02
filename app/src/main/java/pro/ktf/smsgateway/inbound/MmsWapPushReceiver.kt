package pro.ktf.smsgateway.inbound

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import pro.ktf.smsgateway.GatewayApp
import pro.ktf.smsgateway.messaging.pdu.CharacterSets
import pro.ktf.smsgateway.messaging.pdu.NotificationInd
import pro.ktf.smsgateway.messaging.pdu.PduParser
import pro.ktf.smsgateway.messaging.pdu.RetrieveConf
import pro.ktf.smsgateway.messaging.smsManager
import pro.ktf.smsgateway.prototype.maskPhone
import java.io.File

/**
 * `WAP_PUSH_DELIVER`: an MMS is waiting at the carrier. It is downloaded so that a STOP / START
 * sent by MMS is handled like an SMS; the result arrives in [MmsDownloadedReceiver].
 */
class MmsWapPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        val data = intent.getByteArrayExtra("data") ?: return
        val notification = runCatching { PduParser(data, true).parse() as? NotificationInd }.getOrNull() ?: return
        val location = notification.contentLocation?.let { String(it) } ?: return
        val container = (context.applicationContext as GatewayApp).container
        container.events.add("mms.notification", "${maskPhone(notification.from?.string)} size=${notification.messageSize} B")

        val dir = File(context.cacheDir, "mms").apply { mkdirs() }
        val file = File.createTempFile("in-", ".pdu", dir)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.mms", file)
        val downloaded = PendingIntent.getBroadcast(
            context,
            file.name.hashCode(),
            Intent(context, MmsDownloadedReceiver::class.java).putExtra(MmsDownloadedReceiver.EXTRA_FILE, file.absolutePath),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ONE_SHOT,
        )
        val subscriptionId = intent.getIntExtra("subscription", -1)
        try {
            context.smsManager(subscriptionId).downloadMultimediaMessage(context, location, uri, null, downloaded)
        } catch (e: Exception) {
            file.delete()
            container.events.add("mms.error", "download not started: $e")
        }
    }
}

/** Download finished: read the text parts, then delete the file. */
class MmsDownloadedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val file = intent.getStringExtra(EXTRA_FILE)?.let(::File) ?: return
        val container = (context.applicationContext as GatewayApp).container
        val code = resultCode
        val pending = goAsync()
        container.scope.launch {
            try {
                if (code != Activity.RESULT_OK || !file.exists()) {
                    container.events.add("mms.error", "download failed (result $code)")
                    return@launch
                }
                val conf = runCatching { PduParser(file.readBytes(), true).parse() as? RetrieveConf }.getOrNull() ?: return@launch
                val body = conf.body
                val text = (0 until (body?.partsNum ?: 0))
                    .map { body!!.getPart(it) }
                    .filter { String(it.contentType ?: ByteArray(0)).startsWith("text/plain") }
                    .joinToString(" ") { part ->
                        val charsetName = runCatching { CharacterSets.getMimeName(part.charset) }.getOrNull() ?: "UTF-8"
                        String(part.data ?: ByteArray(0), runCatching { charset(charsetName) }.getOrDefault(Charsets.UTF_8))
                    }
                container.inbound.handle(conf.from?.string, text, OptOutSource.MMS)
            } finally {
                file.delete()
                pending.finish()
            }
        }
    }

    companion object {
        const val EXTRA_FILE = "file"
    }
}
