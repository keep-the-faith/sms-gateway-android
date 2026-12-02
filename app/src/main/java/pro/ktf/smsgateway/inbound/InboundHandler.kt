package pro.ktf.smsgateway.inbound

import pro.ktf.smsgateway.data.phone.PhoneNormalizer
import pro.ktf.smsgateway.data.settings.Settings
import pro.ktf.smsgateway.prototype.EventLog
import pro.ktf.smsgateway.prototype.maskPhone

/** Common path for SMS and MMS: normalize the sender, look for a keyword, update the opt-out list. */
class InboundHandler(
    private val phones: PhoneNormalizer,
    private val optOuts: OptOutRepository,
    private val settings: () -> Settings,
    private val events: EventLog?,
) {
    suspend fun handle(sender: String?, body: String, source: String) {
        // Alphanumeric senders ("ORANGE") cannot opt out.
        val phone = sender?.let(phones::normalize) ?: return
        val current = settings()
        val keyword = KeywordParser.parse(body, current.stopKeywords, current.startKeywords) ?: return
        val changed = optOuts.onKeyword(phone, keyword, source)
        events?.add("optout.${keyword.type.name.lowercase()}", "${maskPhone(phone)} via $source → ${if (changed) "changed" else "no change"}")
    }
}
