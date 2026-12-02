package pro.ktf.smsgateway.prototype

import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.provider.Settings
import android.telephony.CarrierConfigManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import pro.ktf.smsgateway.api.ApiException
import pro.ktf.smsgateway.di.AppContainer
import pro.ktf.smsgateway.util.Ulid
import java.time.Instant

class AndroidPrototypeBackend(
    private val context: Context,
    private val container: AppContainer,
) : PrototypeBackend {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val burstState = MutableStateFlow<BurstStatus?>(null)
    private var burstJob: Job? = null

    override fun status(): JsonObject {
        val runtime = Runtime.getRuntime()
        val server = container.serverState.value
        return buildJsonObject {
            putJsonObject("server") {
                put("running", server.running)
                put("startupMs", server.startupMs)
                put("uptimeSeconds", server.startedAtMillis?.let { (System.currentTimeMillis() - it) / 1000 })
                put("spkiPin", container.tls.material.value?.spkiPin)
                put("sha256Fingerprint", container.tls.material.value?.sha256Fingerprint)
                put("ipv4", container.network.addresses.value.joinToString(","))
            }
            putJsonObject("memory") {
                put("heapUsedKb", (runtime.totalMemory() - runtime.freeMemory()) / 1024)
                put("heapMaxKb", runtime.maxMemory() / 1024)
                put("pssKb", Debug.getPss())
            }
            putJsonObject("device") {
                put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
                put("sdk", Build.VERSION.SDK_INT)
                put("defaultSmsApp", context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_SMS))
                put("simState", simState())
                put("defaultSmsSubscriptionId", SmsManager.getDefaultSmsSubscriptionId())
                put("carrierMmsMaxBytes", carrierMmsMaxBytes())
                val power = context.getSystemService(PowerManager::class.java)
                put("batteryOptimizationIgnored", power.isIgnoringBatteryOptimizations(context.packageName))
                put("deviceIdle", power.isDeviceIdleMode)
                @Suppress("DEPRECATION") // replacement is API 35+
                put("smsCapable", context.getSystemService(TelephonyManager::class.java).isSmsCapable)
                put("subscriptions", subscriptions())
            }
            putJsonObject("smsUsageMonitor") {
                // Hidden global settings: may be unreadable depending on the Android version.
                put("sms_outgoing_check_max_count", globalSetting("sms_outgoing_check_max_count"))
                put("sms_outgoing_check_interval_ms", globalSetting("sms_outgoing_check_interval_ms"))
            }
        }
    }

    @Synchronized
    override fun startBurst(request: BurstRequest): BurstStatus {
        if (burstJob?.isActive == true) throw ApiException(HttpStatusCode.Conflict, "conflict", "A burst is already running")
        val initial = BurstStatus(running = true, requested = request.count, startedAt = Instant.now().toString(), items = emptyList())
        burstState.value = initial
        container.events.add("burst.start", "${request.count} SMS, interval ${request.intervalMs} ms")
        burstJob = scope.launch {
            for (index in 1..request.count) {
                val startedAt = System.currentTimeMillis()
                val item = runCatching {
                    val subscriptionId = container.settings.state.value.subscriptionId
                    container.smsSender.send(Ulid.next(), request.to, "${request.text} #$index", false, subscriptionId, request.perMessageTimeoutMs)
                }.fold(
                    onSuccess = { BurstItem(index, it.status, durationMs = it.durationMs, at = Instant.now().toString()) },
                    onFailure = {
                        BurstItem(index, "exception", it.toString(), System.currentTimeMillis() - startedAt, Instant.now().toString())
                    },
                )
                burstState.update { it?.copy(items = it.items + item) }
                if (request.intervalMs > 0) delay(request.intervalMs)
            }
            burstState.update { it?.copy(running = false) }
            container.events.add("burst.end", summary(burstState.value))
        }
        return initial
    }

    override fun burst(): BurstStatus? = burstState.value

    override fun events(): List<EventEntry> = container.events.entries.value

    private fun summary(status: BurstStatus?): String =
        status?.items?.groupingBy { it.status }?.eachCount()?.toString() ?: "-"

    /** One entry per active SIM, to see which one sends SMS and whether it is on a mobile network. */
    @SuppressLint("MissingPermission") // READ_PHONE_STATE: failures are reported in the JSON
    private fun subscriptions(): JsonArray = runCatching {
        val defaultSms = SmsManager.getDefaultSmsSubscriptionId()
        val telephony = context.getSystemService(TelephonyManager::class.java)
        val infos = context.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty()
        buildJsonArray {
            infos.forEach { info ->
                val tm = telephony.createForSubscriptionId(info.subscriptionId)
                addJsonObject {
                    put("subscriptionId", info.subscriptionId)
                    put("slot", info.simSlotIndex)
                    put("carrier", info.carrierName?.toString())
                    put("usedForSms", info.subscriptionId == defaultSms)
                    put("networkOperator", tm.networkOperatorName)
                    put("networkType", runCatching { networkTypeName(tm.dataNetworkType) }.getOrElse { "unreadable" })
                    put("signalLevel", tm.signalStrength?.level)
                    put("roaming", tm.isNetworkRoaming)
                }
            }
        }
    }.getOrElse { buildJsonArray { addJsonObject { put("error", it.toString()) } } }

    private fun networkTypeName(type: Int): String = when (type) {
        TelephonyManager.NETWORK_TYPE_NR -> "5G"
        TelephonyManager.NETWORK_TYPE_LTE -> "4G"
        TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSPA, TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
        TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
        TelephonyManager.NETWORK_TYPE_IWLAN -> "Wi-Fi calling"
        TelephonyManager.NETWORK_TYPE_UNKNOWN -> "none"
        else -> "type_$type"
    }

    private fun simState(): String = when (context.getSystemService(TelephonyManager::class.java).simState) {
        TelephonyManager.SIM_STATE_READY -> "ready"
        TelephonyManager.SIM_STATE_ABSENT -> "absent"
        TelephonyManager.SIM_STATE_PIN_REQUIRED -> "pin_required"
        else -> "other"
    }

    // SecurityException (READ_PHONE_STATE not granted) is handled by runCatching.
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION") // getConfigForSubId(subId, keys) is API 34+
    private fun carrierMmsMaxBytes(): Int? = runCatching {
        context.getSystemService(CarrierConfigManager::class.java)
            .getConfigForSubId(SmsManager.getDefaultSmsSubscriptionId())
            ?.getInt(CarrierConfigManager.KEY_MMS_MAX_MESSAGE_SIZE_INT)
    }.getOrNull()

    private fun globalSetting(name: String): String =
        runCatching { Settings.Global.getString(context.contentResolver, name) ?: "unset (default)" }
            .getOrElse { "unreadable: ${it.javaClass.simpleName}" }
}
