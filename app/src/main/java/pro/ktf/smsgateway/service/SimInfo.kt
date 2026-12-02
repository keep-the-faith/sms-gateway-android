package pro.ktf.smsgateway.service

import android.annotation.SuppressLint
import android.content.Context
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager

/** An active SIM, for the SIM choice in the settings. */
data class SimCard(val subscriptionId: Int, val slot: Int, val carrier: String)

/** What the main screen shows on the SIM line. Null fields are unknown (missing permission, no SIM). */
data class SimStatus(val card: SimCard?, val networkType: String?, val signalLevel: Int?)

/** SIM cards, network type and signal, read on demand (READ_PHONE_STATE; empty without it). */
class SimInfo(private val context: Context) {
    private val subscriptions get() = context.getSystemService(SubscriptionManager::class.java)
    private val telephony get() = context.getSystemService(TelephonyManager::class.java)

    @SuppressLint("MissingPermission")
    fun cards(): List<SimCard> = runCatching {
        subscriptions.activeSubscriptionInfoList.orEmpty().map {
            SimCard(it.subscriptionId, it.simSlotIndex + 1, it.carrierName?.toString().orEmpty().ifBlank { it.displayName?.toString().orEmpty() })
        }.sortedBy { it.slot }
    }.getOrDefault(emptyList())

    /** [subscriptionId] -1: the phone's default SMS SIM. */
    @SuppressLint("MissingPermission")
    fun status(subscriptionId: Int): SimStatus {
        val id = if (subscriptionId != -1) subscriptionId else SubscriptionManager.getDefaultSmsSubscriptionId()
        val card = cards().firstOrNull { it.subscriptionId == id }
        if (card == null) return SimStatus(null, null, null)
        val manager = telephony.createForSubscriptionId(id)
        val type = runCatching { networkTypeName(manager.dataNetworkType) }.getOrNull()
        val level = runCatching { manager.signalStrength?.level }.getOrNull()
        return SimStatus(card, type, level)
    }

    private fun networkTypeName(type: Int): String? = when (type) {
        TelephonyManager.NETWORK_TYPE_NR -> "5G"
        TelephonyManager.NETWORK_TYPE_LTE, TelephonyManager.NETWORK_TYPE_IWLAN -> "4G"
        TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA,
        TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_TD_SCDMA -> "3G"
        TelephonyManager.NETWORK_TYPE_GSM, TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_EDGE -> "2G"
        else -> null
    }
}
