package pro.ktf.smsgateway.data.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pro.ktf.smsgateway.testing.testDataStore

class SettingsRepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `defaults match the plan`() = runBlocking {
        val settings = SettingsRepository(testDataStore(tmp.root, "settings"), scope).current()
        assertEquals(8443, settings.port)
        assertEquals(5_000L, settings.sendDelayMs)
        assertEquals(setOf("STOP"), settings.stopKeywords)
        assertEquals(setOf("START"), settings.startKeywords)
        assertEquals(false, settings.allowIgnoreOptOut)
        assertEquals(true, settings.exposeDocs)
        assertNull(settings.webhookUrl)
    }

    @Test
    fun `updates are persisted and invalid values rejected`() = runBlocking {
        val repository = SettingsRepository(testDataStore(tmp.root, "settings"), scope)
        repository.update { it.copy(port = 9443, webhookUrl = "https://example.test/hook", stopKeywords = setOf("STOP", "ARRET")) }
        val updated = repository.current()
        assertEquals(9443, updated.port)
        assertEquals("https://example.test/hook", updated.webhookUrl)
        assertEquals(setOf("STOP", "ARRET"), updated.stopKeywords)

        repository.update { it.copy(webhookUrl = null) }
        assertNull(repository.current().webhookUrl)

        assertThrows(IllegalArgumentException::class.java) { runBlocking { repository.update { it.copy(port = 80) } } }
        assertEquals(9443, repository.current().port)
    }
}
