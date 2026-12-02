package pro.ktf.smsgateway.messaging

import android.app.Activity
import android.content.Context
import android.os.Build
import android.telephony.SmsManager
import pro.ktf.smsgateway.messaging.pdu.PduHeaders

/** SmsManager bound to [preferred] (a subscription ID from the settings), or to the default SMS SIM when -1. */
fun Context.smsManager(preferred: Int = -1): SmsManager {
    val subscriptionId = if (preferred != -1) preferred else SmsManager.getDefaultSmsSubscriptionId()
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = getSystemService(SmsManager::class.java)
        if (subscriptionId != -1) manager.createForSubscriptionId(subscriptionId) else manager
    } else {
        @Suppress("DEPRECATION")
        if (subscriptionId != -1) SmsManager.getSmsManagerForSubscriptionId(subscriptionId) else SmsManager.getDefault()
    }
}

fun smsResultName(code: Int): String = when (code) {
    Activity.RESULT_OK -> "ok"
    SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "generic_failure"
    SmsManager.RESULT_ERROR_RADIO_OFF -> "radio_off"
    SmsManager.RESULT_ERROR_NULL_PDU -> "null_pdu"
    SmsManager.RESULT_ERROR_NO_SERVICE -> "no_service"
    SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "limit_exceeded"
    SmsManager.RESULT_ERROR_FDN_CHECK_FAILURE -> "fdn_check_failure"
    SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED -> "short_code_not_allowed"
    SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED -> "short_code_never_allowed"
    else -> RIL_ERRORS[code] ?: "error_$code"
}

/** SmsManager.RESULT_RIL_* (API 30+, values stable): failures reported by the modem. */
private val RIL_ERRORS = mapOf(
    100 to "radio_not_available",
    101 to "sms_send_fail_retry",
    102 to "network_reject",
    103 to "invalid_state",
    104 to "invalid_arguments",
    105 to "no_memory",
    106 to "request_rate_limited",
    107 to "invalid_sms_format",
    108 to "system_error",
    109 to "encoding_error",
    110 to "invalid_smsc_address",
    111 to "modem_error",
    112 to "network_error",
    113 to "internal_error",
    114 to "request_not_supported",
    115 to "invalid_modem_state",
    116 to "network_not_ready",
    117 to "operation_not_allowed",
    118 to "no_resources",
    119 to "cancelled",
    120 to "sim_absent",
)

fun mmsResultName(code: Int): String = when (code) {
    Activity.RESULT_OK -> "ok"
    SmsManager.MMS_ERROR_UNSPECIFIED -> "mms_unspecified"
    SmsManager.MMS_ERROR_INVALID_APN -> "mms_invalid_apn"
    SmsManager.MMS_ERROR_UNABLE_CONNECT_MMS -> "mms_unable_connect"
    SmsManager.MMS_ERROR_HTTP_FAILURE -> "mms_http_failure"
    SmsManager.MMS_ERROR_IO_ERROR -> "mms_io_error"
    SmsManager.MMS_ERROR_RETRY -> "mms_retry"
    SmsManager.MMS_ERROR_CONFIGURATION_ERROR -> "mms_configuration_error"
    SmsManager.MMS_ERROR_NO_DATA_NETWORK -> "mms_no_data_network"
    else -> "error_$code"
}

/**
 * Carrier answer (`X-Mms-Response-Status` of the M-Send.conf) to a status: `ok` only for 0x80.
 * Android reports RESULT_OK as soon as the MMSC answers over HTTP, even when it refuses the message.
 */
fun mmsResponseStatusName(status: Int): String = when (status) {
    PduHeaders.RESPONSE_STATUS_OK -> "ok"
    PduHeaders.RESPONSE_STATUS_ERROR_SERVICE_DENIED,
    PduHeaders.RESPONSE_STATUS_ERROR_PERMANENT_SERVICE_DENIED -> "mms_service_denied"
    PduHeaders.RESPONSE_STATUS_ERROR_PERMANENT_LACK_OF_PREPAID -> "mms_lack_of_prepaid"
    PduHeaders.RESPONSE_STATUS_ERROR_MESSAGE_FORMAT_CORRUPT,
    PduHeaders.RESPONSE_STATUS_ERROR_PERMANENT_MESSAGE_FORMAT_CORRUPT -> "mms_format_corrupt"
    PduHeaders.RESPONSE_STATUS_ERROR_SENDING_ADDRESS_UNRESOLVED,
    PduHeaders.RESPONSE_STATUS_ERROR_PERMANENT_SENDING_ADDRESS_UNRESOLVED -> "mms_address_unresolved"
    PduHeaders.RESPONSE_STATUS_ERROR_CONTENT_NOT_ACCEPTED,
    PduHeaders.RESPONSE_STATUS_ERROR_PERMANENT_CONTENT_NOT_ACCEPTED,
    PduHeaders.RESPONSE_STATUS_ERROR_UNSUPPORTED_MESSAGE -> "mms_content_not_accepted"
    in PduHeaders.RESPONSE_STATUS_ERROR_TRANSIENT_FAILURE..PduHeaders.RESPONSE_STATUS_ERROR_TRANSIENT_PARTIAL_SUCCESS -> "mms_carrier_transient"
    else -> "mms_rejected"
}
