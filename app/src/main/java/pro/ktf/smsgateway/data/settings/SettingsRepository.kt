package pro.ktf.smsgateway.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class SettingsRepository(private val dataStore: DataStore<Preferences>, scope: CoroutineScope) {

    /** Settings as stored; emits once loaded, then on every change. */
    val flow: Flow<Settings> = dataStore.data.map { it.toSettings() }.distinctUntilChanged()

    /** Synchronous view for hot paths (request handling). Defaults until the first load. */
    val state: StateFlow<Settings> = flow.stateIn(scope, SharingStarted.Eagerly, Settings())

    suspend fun current(): Settings = flow.first()

    /** Applies [transform] atomically; throws [IllegalArgumentException] if the result is invalid. */
    suspend fun update(transform: (Settings) -> Settings) {
        dataStore.edit { prefs -> prefs.write(transform(prefs.toSettings())) }
    }

    private fun Preferences.toSettings(): Settings {
        val defaults = Settings()
        return Settings(
            port = this[PORT] ?: defaults.port,
            sendDelayMs = this[SEND_DELAY_MS] ?: defaults.sendDelayMs,
            mmsMaxBytes = this[MMS_MAX_BYTES] ?: defaults.mmsMaxBytes,
            queueCapacity = this[QUEUE_CAPACITY] ?: defaults.queueCapacity,
            subscriptionId = this[SUBSCRIPTION_ID] ?: defaults.subscriptionId,
            stopKeywords = this[STOP_KEYWORDS] ?: defaults.stopKeywords,
            startKeywords = this[START_KEYWORDS] ?: defaults.startKeywords,
            stopConfirmationEnabled = this[STOP_CONFIRMATION_ENABLED] ?: defaults.stopConfirmationEnabled,
            stopConfirmationText = this[STOP_CONFIRMATION_TEXT] ?: defaults.stopConfirmationText,
            startConfirmationEnabled = this[START_CONFIRMATION_ENABLED] ?: defaults.startConfirmationEnabled,
            startConfirmationText = this[START_CONFIRMATION_TEXT] ?: defaults.startConfirmationText,
            allowIgnoreOptOut = this[ALLOW_IGNORE_OPT_OUT] ?: defaults.allowIgnoreOptOut,
            exposeDocs = this[EXPOSE_DOCS] ?: defaults.exposeDocs,
            webhookUrl = this[WEBHOOK_URL],
            webhookOptOutEvents = this[WEBHOOK_OPT_OUT_EVENTS] ?: defaults.webhookOptOutEvents,
            webhookMessageEvents = this[WEBHOOK_MESSAGE_EVENTS] ?: defaults.webhookMessageEvents,
            onboardingDone = this[ONBOARDING_DONE] ?: defaults.onboardingDone,
        )
    }

    private fun MutablePreferences.write(settings: Settings) {
        this[PORT] = settings.port
        this[SEND_DELAY_MS] = settings.sendDelayMs
        this[MMS_MAX_BYTES] = settings.mmsMaxBytes
        this[QUEUE_CAPACITY] = settings.queueCapacity
        this[SUBSCRIPTION_ID] = settings.subscriptionId
        this[STOP_KEYWORDS] = settings.stopKeywords
        this[START_KEYWORDS] = settings.startKeywords
        this[STOP_CONFIRMATION_ENABLED] = settings.stopConfirmationEnabled
        this[STOP_CONFIRMATION_TEXT] = settings.stopConfirmationText
        this[START_CONFIRMATION_ENABLED] = settings.startConfirmationEnabled
        this[START_CONFIRMATION_TEXT] = settings.startConfirmationText
        this[ALLOW_IGNORE_OPT_OUT] = settings.allowIgnoreOptOut
        this[EXPOSE_DOCS] = settings.exposeDocs
        settings.webhookUrl?.let { this[WEBHOOK_URL] = it } ?: remove(WEBHOOK_URL)
        this[WEBHOOK_OPT_OUT_EVENTS] = settings.webhookOptOutEvents
        this[WEBHOOK_MESSAGE_EVENTS] = settings.webhookMessageEvents
        this[ONBOARDING_DONE] = settings.onboardingDone
    }

    private companion object {
        val PORT = intPreferencesKey("port")
        val SEND_DELAY_MS = longPreferencesKey("send_delay_ms")
        val MMS_MAX_BYTES = intPreferencesKey("mms_max_bytes")
        val QUEUE_CAPACITY = intPreferencesKey("queue_capacity")
        val SUBSCRIPTION_ID = intPreferencesKey("subscription_id")
        val STOP_KEYWORDS = stringSetPreferencesKey("stop_keywords")
        val START_KEYWORDS = stringSetPreferencesKey("start_keywords")
        val STOP_CONFIRMATION_ENABLED = booleanPreferencesKey("stop_confirmation_enabled")
        val STOP_CONFIRMATION_TEXT = stringPreferencesKey("stop_confirmation_text")
        val START_CONFIRMATION_ENABLED = booleanPreferencesKey("start_confirmation_enabled")
        val START_CONFIRMATION_TEXT = stringPreferencesKey("start_confirmation_text")
        val ALLOW_IGNORE_OPT_OUT = booleanPreferencesKey("allow_ignore_opt_out")
        val EXPOSE_DOCS = booleanPreferencesKey("expose_docs")
        val WEBHOOK_URL = stringPreferencesKey("webhook_url")
        val WEBHOOK_OPT_OUT_EVENTS = booleanPreferencesKey("webhook_opt_out_events")
        val WEBHOOK_MESSAGE_EVENTS = booleanPreferencesKey("webhook_message_events")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
    }
}
