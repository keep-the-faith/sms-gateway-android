package pro.ktf.smsgateway.data.settings

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pro.ktf.smsgateway.testing.softwareCipher
import pro.ktf.smsgateway.testing.testDataStore

class SecretStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `round trip, never stored in clear`() = runBlocking {
        val dataStore = testDataStore(tmp.root, "secrets")
        val store = SecretStore(dataStore, softwareCipher())
        assertNull(store.get("api_key"))

        store.put("api_key", "gw_secret-value")
        assertEquals("gw_secret-value", store.get("api_key"))
        assertFalse(dataStore.data.first().asMap().values.any { it.toString().contains("secret-value") })

        store.remove("api_key")
        assertNull(store.get("api_key"))
    }

    @Test
    fun `value encrypted with another key reads as absent`() = runBlocking {
        val dataStore = testDataStore(tmp.root, "secrets")
        SecretStore(dataStore, softwareCipher()).put("api_key", "gw_x")
        assertNull(SecretStore(dataStore, softwareCipher()).get("api_key"))
    }

    @Test
    fun `AES-GCM uses a fresh IV for each encryption`() {
        val cipher = softwareCipher()
        val a = cipher.encrypt("same".toByteArray())
        val b = cipher.encrypt("same".toByteArray())
        assertFalse(a.contentEquals(b))
        assertArrayEquals("same".toByteArray(), cipher.decrypt(a))
    }
}
