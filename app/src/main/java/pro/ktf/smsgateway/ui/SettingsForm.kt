package pro.ktf.smsgateway.ui

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import pro.ktf.smsgateway.data.settings.Settings
import pro.ktf.smsgateway.inbound.KeywordConfirmationSender
import pro.ktf.smsgateway.inbound.KeywordParser

/**
 * Settings screen fields as typed (strings), validated before saving. Kept apart from Compose so
 * that the rules are tested on the host.
 */
data class SettingsForm(
    val port: String,
    val sendDelaySeconds: String,
    val mmsMaxKb: String,
    val queueCapacity: String,
    val subscriptionId: Int,
    val stopKeywords: String,
    val startKeywords: String,
    val stopConfirmationEnabled: Boolean,
    val stopConfirmationText: String,
    val startConfirmationEnabled: Boolean,
    val startConfirmationText: String,
    val allowIgnoreOptOut: Boolean,
    val exposeDocs: Boolean,
    val webhookUrl: String,
    val webhookOptOutEvents: Boolean,
    val webhookMessageEvents: Boolean,
) {
    enum class Field { PORT, SEND_DELAY, MMS_MAX, QUEUE_CAPACITY, STOP_KEYWORDS, START_KEYWORDS, STOP_TEXT, START_TEXT, WEBHOOK_URL }

    /** Error message per invalid field; empty when the form can be saved. */
    fun validate(): Map<Field, String> = buildMap {
        if (port.trim().toIntOrNull()?.takeIf { it in 1024..65535 } == null) put(Field.PORT, "Between 1024 and 65535")
        if (delayMs() == null) put(Field.SEND_DELAY, "Between 0 and 600 seconds")
        if (mmsMaxKb.trim().toIntOrNull()?.takeIf { it in MMS_MIN_KB..MMS_MAX_KB } == null) put(Field.MMS_MAX, "Between $MMS_MIN_KB and $MMS_MAX_KB KB")
        if (queueCapacity.trim().toIntOrNull()?.takeIf { it in 1..100_000 } == null) put(Field.QUEUE_CAPACITY, "Between 1 and 100000")

        val stop = keywords(stopKeywords)
        val start = keywords(startKeywords)
        if (stop.isEmpty()) put(Field.STOP_KEYWORDS, "At least one keyword")
        if (start.isEmpty()) put(Field.START_KEYWORDS, "At least one keyword")
        val both = stop intersect start
        if (both.isNotEmpty()) put(Field.START_KEYWORDS, "Also a STOP keyword: ${both.joinToString()}")

        if (stopConfirmationEnabled) KeywordConfirmationSender.validateText(stopConfirmationText)?.let { put(Field.STOP_TEXT, it) }
        if (startConfirmationEnabled) KeywordConfirmationSender.validateText(startConfirmationText)?.let { put(Field.START_TEXT, it) }

        val url = webhookUrl.trim()
        if (url.isNotEmpty() && (!(url.startsWith("https://") || url.startsWith("http://")) || url.toHttpUrlOrNull() == null)) {
            put(Field.WEBHOOK_URL, "A full http(s) URL, e.g. https://example.com/sms-events")
        }
    }

    /** True for an http:// webhook: events would travel unencrypted. */
    val webhookInsecure: Boolean get() = webhookUrl.trim().startsWith("http://")

    /** The webhook URL is saved apart (it may create the signing secret): null turns it off. */
    val webhookUrlOrNull: String? get() = webhookUrl.trim().ifEmpty { null }

    /** Call only when [validate] is empty. Leaves the webhook URL and the onboarding flag as they are. */
    fun applyTo(settings: Settings): Settings = settings.copy(
        port = port.trim().toInt(),
        sendDelayMs = delayMs()!!,
        mmsMaxBytes = mmsMaxKb.trim().toInt() * 1_000,
        queueCapacity = queueCapacity.trim().toInt(),
        subscriptionId = subscriptionId,
        stopKeywords = keywords(stopKeywords),
        startKeywords = keywords(startKeywords),
        stopConfirmationEnabled = stopConfirmationEnabled,
        stopConfirmationText = stopConfirmationText.trim(),
        startConfirmationEnabled = startConfirmationEnabled,
        startConfirmationText = startConfirmationText.trim(),
        allowIgnoreOptOut = allowIgnoreOptOut,
        exposeDocs = exposeDocs,
        webhookOptOutEvents = webhookOptOutEvents,
        webhookMessageEvents = webhookMessageEvents,
    )

    private fun delayMs(): Long? = sendDelaySeconds.trim().replace(',', '.').toDoubleOrNull()
        ?.takeIf { it in 0.0..600.0 }
        ?.let { Math.round(it * 1_000) }

    companion object {
        const val MMS_MIN_KB = 30
        const val MMS_MAX_KB = 5_000

        /** Comma or space separated, normalized like incoming messages (`arrêt` → `ARRET`). */
        fun keywords(input: String): Set<String> =
            input.split(',', ' ', ';', '\n').map(KeywordParser::normalize).filter { it.isNotEmpty() }.toSet()

        fun from(settings: Settings) = SettingsForm(
            port = settings.port.toString(),
            sendDelaySeconds = (settings.sendDelayMs / 1_000.0).toString().removeSuffix(".0"),
            mmsMaxKb = (settings.mmsMaxBytes / 1_000).toString(),
            queueCapacity = settings.queueCapacity.toString(),
            subscriptionId = settings.subscriptionId,
            stopKeywords = settings.stopKeywords.sorted().joinToString(", "),
            startKeywords = settings.startKeywords.sorted().joinToString(", "),
            stopConfirmationEnabled = settings.stopConfirmationEnabled,
            stopConfirmationText = settings.stopConfirmationText,
            startConfirmationEnabled = settings.startConfirmationEnabled,
            startConfirmationText = settings.startConfirmationText,
            allowIgnoreOptOut = settings.allowIgnoreOptOut,
            exposeDocs = settings.exposeDocs,
            webhookUrl = settings.webhookUrl.orEmpty(),
            webhookOptOutEvents = settings.webhookOptOutEvents,
            webhookMessageEvents = settings.webhookMessageEvents,
        )
    }
}
