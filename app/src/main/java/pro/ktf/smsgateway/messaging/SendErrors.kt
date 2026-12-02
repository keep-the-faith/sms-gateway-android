package pro.ktf.smsgateway.messaging

import pro.ktf.smsgateway.data.db.QueueItemEntity

/** Result of one send attempt. */
sealed interface SendOutcome {
    data object Sent : SendOutcome

    /** [transient]: worth retrying later (no network, radio off…). */
    data class Failed(val code: String, val transient: Boolean) : SendOutcome
}

object SendErrors {
    /** Retried twice (30 s, then 2 min), as these usually clear up on their own. */
    private val TRANSIENT = setOf(
        "no_service", "radio_off", "radio_not_available", "sms_send_fail_retry", "network_not_ready",
        "mms_io_error", "mms_retry", "mms_unable_connect", "mms_no_data_network", "mms_carrier_transient",
    )

    fun isTransient(code: String): Boolean = code in TRANSIENT

    fun message(code: String): String = when (code) {
        "opted_out" -> "The recipient opted out while the message was waiting"
        "timeout" -> "No answer from the phone's telephony service in time"
        "no_service" -> "No mobile network service"
        "radio_off", "radio_not_available" -> "Mobile radio is off (airplane mode?)"
        "network_error", "network_reject" -> "The mobile network rejected the message"
        "limit_exceeded" -> "Android's sending limit was reached and sending was not confirmed on the phone"
        "generic_failure" -> "The phone could not send the message"
        "mms_no_data_network" -> "No mobile data network to send the MMS (mobile data off?)"
        "mms_io_error", "mms_http_failure", "mms_unable_connect" -> "Could not reach the carrier's MMS server"
        "mms_configuration_error", "mms_invalid_apn" -> "MMS is not configured for this SIM"
        "mms_service_denied" -> "The carrier refused the MMS: service denied for this line (suspended, barred or no MMS option?)"
        "mms_lack_of_prepaid" -> "The carrier refused the MMS: no prepaid credit left"
        "mms_format_corrupt" -> "The carrier refused the MMS as malformed"
        "mms_address_unresolved" -> "The carrier could not resolve the recipient's number"
        "mms_content_not_accepted" -> "The carrier did not accept the MMS content"
        "mms_carrier_transient" -> "The carrier's MMS server failed temporarily"
        "mms_rejected" -> "The carrier rejected the MMS"
        else -> "Send failed ($code)"
    }
}

/** Sends one queued message. The Android implementation wraps SmsManager. */
fun interface MessageSender {
    suspend fun send(item: QueueItemEntity): SendOutcome
}

/** Second opt-out check, right before sending. */
fun interface OptOutChecker {
    suspend fun isOptedOut(phone: String): Boolean
}
