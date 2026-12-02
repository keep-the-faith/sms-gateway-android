package pro.ktf.smsgateway.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pro.ktf.smsgateway.data.settings.Settings
import pro.ktf.smsgateway.ui.SettingsForm.Field

class SettingsFormTest {
    private val defaults = SettingsForm.from(Settings())

    @Test
    fun `defaults round-trip unchanged`() {
        assertTrue(defaults.validate().isEmpty())
        assertEquals("5", defaults.sendDelaySeconds)
        assertEquals("300", defaults.mmsMaxKb)
        assertEquals(Settings(), defaults.applyTo(Settings()))
    }

    @Test
    fun `numbers are parsed and range-checked`() {
        val form = defaults.copy(port = " 9443 ", sendDelaySeconds = "1,5", mmsMaxKb = "600", queueCapacity = "50")
        assertTrue(form.validate().isEmpty())
        val applied = form.applyTo(Settings())
        assertEquals(9443, applied.port)
        assertEquals(1_500L, applied.sendDelayMs)
        assertEquals(600_000, applied.mmsMaxBytes)
        assertEquals(50, applied.queueCapacity)

        val bad = defaults.copy(port = "80", sendDelaySeconds = "-1", mmsMaxKb = "10", queueCapacity = "0").validate()
        assertEquals(setOf(Field.PORT, Field.SEND_DELAY, Field.MMS_MAX, Field.QUEUE_CAPACITY), bad.keys)
        assertEquals(setOf(Field.PORT), defaults.copy(port = "abc").validate().keys)
    }

    @Test
    fun `keywords are normalized and cannot be in both lists`() {
        assertEquals(setOf("STOP", "ARRET", "DESINSCRIRE"), SettingsForm.keywords("stop, arrêt;  Désinscrire,,"))
        val form = defaults.copy(stopKeywords = "STOP, fin", startKeywords = "START, Fin")
        assertEquals(setOf(Field.START_KEYWORDS), form.validate().keys)
        assertEquals(setOf(Field.STOP_KEYWORDS), defaults.copy(stopKeywords = " , ").validate().keys)
    }

    @Test
    fun `confirmation texts are checked only when turned on`() {
        val emoji = defaults.copy(stopConfirmationText = "Unsubscribed ✅")
        assertEquals(setOf(Field.STOP_TEXT), emoji.validate().keys)
        assertTrue(emoji.copy(stopConfirmationEnabled = false).validate().isEmpty())
        assertEquals(setOf(Field.START_TEXT), defaults.copy(startConfirmationText = "a".repeat(161)).validate().keys)
    }

    @Test
    fun `webhook URL`() {
        assertTrue(defaults.copy(webhookUrl = "https://hooks.example.com/sms").validate().isEmpty())
        assertTrue(defaults.copy(webhookUrl = "  ").validate().isEmpty())
        assertEquals(null, defaults.copy(webhookUrl = "  ").webhookUrlOrNull)
        listOf("hooks.example.com", "ftp://example.com", "https://").forEach {
            assertEquals(it, setOf(Field.WEBHOOK_URL), defaults.copy(webhookUrl = it).validate().keys)
        }
        assertTrue(defaults.copy(webhookUrl = "http://10.0.0.2/hook").webhookInsecure)
        assertFalse(defaults.copy(webhookUrl = "https://10.0.0.2/hook").webhookInsecure)
    }

    @Test
    fun `applyTo keeps the webhook URL and the onboarding flag`() {
        val saved = Settings(webhookUrl = "https://a.example", onboardingDone = true)
        val applied = defaults.copy(webhookUrl = "https://b.example").applyTo(saved)
        assertEquals("https://a.example", applied.webhookUrl)
        assertTrue(applied.onboardingDone)
    }
}
