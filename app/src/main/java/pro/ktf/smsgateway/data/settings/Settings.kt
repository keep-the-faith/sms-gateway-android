package pro.ktf.smsgateway.data.settings

/** User settings (DataStore). Secrets live in [SecretStore], not here. */
data class Settings(
    val port: Int = 8443,
    val sendDelayMs: Long = 5_000,
    val mmsMaxBytes: Int = 300_000,
    val queueCapacity: Int = 1_000,
    /** -1: the phone's default SMS SIM. */
    val subscriptionId: Int = -1,
    val stopKeywords: Set<String> = setOf("STOP"),
    val startKeywords: Set<String> = setOf("START"),
    val stopConfirmationEnabled: Boolean = true,
    val stopConfirmationText: String = DEFAULT_STOP_CONFIRMATION,
    val startConfirmationEnabled: Boolean = true,
    val startConfirmationText: String = DEFAULT_START_CONFIRMATION,
    val allowIgnoreOptOut: Boolean = false,
    val exposeDocs: Boolean = true,
    val webhookUrl: String? = null,
    val webhookOptOutEvents: Boolean = true,
    val webhookMessageEvents: Boolean = true,
    /** The 3-step setup (permissions, default SMS app, battery) was finished or skipped. */
    val onboardingDone: Boolean = false,
) {
    init {
        require(port in 1024..65535) { "Port must be between 1024 and 65535" }
        require(sendDelayMs >= 0) { "Delay between sends cannot be negative" }
        require(queueCapacity > 0) { "Queue capacity must be positive" }
        require(mmsMaxBytes > 0) { "Maximum MMS size must be positive" }
    }

    companion object {
        const val DEFAULT_STOP_CONFIRMATION =
            "You have been unsubscribed and will no longer receive SMS from us. Reply START to subscribe again."
        const val DEFAULT_START_CONFIRMATION =
            "You have been subscribed again and will receive our SMS. Reply STOP to unsubscribe."
    }
}
