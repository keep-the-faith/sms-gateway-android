package pro.ktf.smsgateway.webhook

import pro.ktf.smsgateway.data.settings.SecretStore
import pro.ktf.smsgateway.data.settings.SettingsRepository
import java.security.SecureRandom
import java.util.Base64

/** Webhook URL (settings) and signing secret (encrypted), generated when a URL is first set. */
class WebhookConfig(
    private val settings: SettingsRepository,
    private val secrets: SecretStore,
) {
    suspend fun secret(): String? = secrets.get(SecretStore.WEBHOOK_SECRET)

    /** Null or blank turns the webhook off. @throws IllegalArgumentException for a URL that is not http(s). */
    suspend fun setUrl(url: String?) {
        val cleaned = url?.trim()?.takeIf { it.isNotEmpty() }
        require(cleaned == null || cleaned.startsWith("https://") || cleaned.startsWith("http://")) {
            "The webhook URL must start with https:// (or http://)"
        }
        if (cleaned != null && secret() == null) regenerateSecret()
        settings.update { it.copy(webhookUrl = cleaned) }
    }

    suspend fun regenerateSecret(): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val secret = "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        secrets.put(SecretStore.WEBHOOK_SECRET, secret)
        return secret
    }
}
