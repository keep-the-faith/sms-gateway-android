package pro.ktf.smsgateway.messaging

import android.annotation.SuppressLint
import android.content.Context
import android.telephony.CarrierConfigManager
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import pro.ktf.smsgateway.data.db.QueueItemEntity
import pro.ktf.smsgateway.data.settings.Settings
import java.io.File

/** Sends queued items with SmsManager, on the SIM chosen in the settings. */
class TelephonyMessageSender(
    private val sms: SmsSender,
    private val mms: MmsSender,
    private val settings: () -> Settings,
) : MessageSender {
    override suspend fun send(item: QueueItemEntity): SendOutcome {
        val subscriptionId = settings().subscriptionId
        val status = when (item.type) {
            MessageType.SMS -> sms.send(item.id, item.phone, item.text.orEmpty(), item.deliveryReport, subscriptionId).status
            MessageType.MMS -> {
                val path = item.mediaPath ?: return SendOutcome.Failed("media_missing", transient = false)
                val bytes = File(path).takeIf { it.exists() }?.readBytes()
                    ?: return SendOutcome.Failed("media_missing", transient = false)
                val image = MmsPduBuilder.Image(bytes, item.mediaContentType ?: ImageFormats.JPEG)
                mms.send(item.id, item.phone, item.subject, item.text, image, subscriptionId).status
            }
            else -> return SendOutcome.Failed("unsupported_type", transient = false)
        }
        return if (status == "ok") SendOutcome.Sent else SendOutcome.Failed(status, SendErrors.isTransient(status))
    }
}

/** Can an SMS be sent right now? Anything but [READY] is an error code of `GET /v1/healthz`. */
enum class SmsNetworkState(val code: String) {
    READY("ok"),
    SIM_UNAVAILABLE("sim_unavailable"),
    RADIO_OFF("radio_off"),
    NO_SERVICE("no_service"),
}

/** SIM state, mobile network and carrier limits, read at request time. */
interface DeviceState {
    fun simReady(subscriptionId: Int): Boolean
    fun smsNetwork(subscriptionId: Int): SmsNetworkState
    /** Mobile data switched on: MMS go through the carrier's MMS APN, never over Wi-Fi. */
    fun mobileDataEnabled(subscriptionId: Int): Boolean
    fun carrierMmsMaxBytes(subscriptionId: Int): Int?
}

class AndroidDeviceState(private val context: Context) : DeviceState {
    private fun resolve(subscriptionId: Int) =
        if (subscriptionId != -1) subscriptionId else SubscriptionManager.getDefaultSmsSubscriptionId()

    @SuppressLint("MissingPermission") // READ_PHONE_STATE missing: reported as "not ready"
    override fun simReady(subscriptionId: Int): Boolean = runCatching {
        val id = resolve(subscriptionId)
        id != SubscriptionManager.INVALID_SUBSCRIPTION_ID &&
            context.getSystemService(TelephonyManager::class.java).createForSubscriptionId(id).simState ==
            TelephonyManager.SIM_STATE_READY
    }.getOrDefault(false)

    /**
     * SIM ready, radio on and registered on a mobile network. Reading the service state needs the
     * location permission before Android 12: without it, a known network operator counts as registered.
     * A carrier that refuses SMS on a registered line (operator-side issue) cannot be seen from here.
     */
    @SuppressLint("MissingPermission")
    override fun smsNetwork(subscriptionId: Int): SmsNetworkState {
        if (!simReady(subscriptionId)) return SmsNetworkState.SIM_UNAVAILABLE
        val airplane = android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.AIRPLANE_MODE_ON, 0) != 0
        if (airplane) return SmsNetworkState.RADIO_OFF
        val telephony = context.getSystemService(TelephonyManager::class.java).createForSubscriptionId(resolve(subscriptionId))
        return when (runCatching { telephony.serviceState?.state }.getOrNull()) {
            ServiceState.STATE_IN_SERVICE -> SmsNetworkState.READY
            ServiceState.STATE_POWER_OFF -> SmsNetworkState.RADIO_OFF
            ServiceState.STATE_OUT_OF_SERVICE, ServiceState.STATE_EMERGENCY_ONLY -> SmsNetworkState.NO_SERVICE
            else -> if (telephony.networkOperator.isNullOrEmpty()) SmsNetworkState.NO_SERVICE else SmsNetworkState.READY
        }
    }

    /** Unknown (permission missing) counts as enabled: [smsNetwork] already reports the SIM as not ready then. */
    @SuppressLint("MissingPermission")
    override fun mobileDataEnabled(subscriptionId: Int): Boolean = runCatching {
        context.getSystemService(TelephonyManager::class.java).createForSubscriptionId(resolve(subscriptionId)).isDataEnabled
    }.getOrDefault(true)

    @SuppressLint("MissingPermission") // SecurityException handled by runCatching: falls back to the app limit
    @Suppress("DEPRECATION") // getConfigForSubId(subId, keys) is API 34+
    override fun carrierMmsMaxBytes(subscriptionId: Int): Int? = runCatching {
        context.getSystemService(CarrierConfigManager::class.java)
            .getConfigForSubId(resolve(subscriptionId))
            ?.getInt(CarrierConfigManager.KEY_MMS_MAX_MESSAGE_SIZE_INT)
    }.getOrNull()
}
