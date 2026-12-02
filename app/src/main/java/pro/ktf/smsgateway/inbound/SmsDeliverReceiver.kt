package pro.ktf.smsgateway.inbound

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import kotlinx.coroutines.launch
import pro.ktf.smsgateway.GatewayApp
import pro.ktf.smsgateway.prototype.maskPhone

/**
 * `SMS_DELIVER` (default SMS app only). Only STOP / START matter: the message is not written to the
 * SMS provider, and any other message is ignored (neither stored nor forwarded).
 */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return
        val sender = messages[0].displayOriginatingAddress
        val body = messages.joinToString("") { it.displayMessageBody.orEmpty() }

        val container = (context.applicationContext as GatewayApp).container
        val pending = goAsync()
        container.scope.launch {
            try {
                container.inbound.handle(sender, body, OptOutSource.SMS)
            } finally {
                pending.finish()
            }
        }
        container.events.add("sms.received", "${maskPhone(sender)} ${messages.size} part(s)")
    }
}
