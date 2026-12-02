package pro.ktf.smsgateway.security

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pro.ktf.smsgateway.testing.testSecretStore

class ApiKeyManagerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `generated on first launch, then reloaded`() = runBlocking {
        val secrets = testSecretStore(tmp.root)
        val key = ApiKeyManager(secrets).init()
        assertTrue(key, Regex("^gw_[A-Za-z0-9_-]{43}$").matches(key))
        assertEquals(key, ApiKeyManager(secrets).init())
    }

    @Test
    fun `verify, and regenerate invalidates the old key`() = runBlocking {
        val manager = ApiKeyManager(testSecretStore(tmp.root))
        assertFalse("no key before init", manager.verify("gw_anything"))
        val old = manager.init()
        assertTrue(manager.verify(old))
        assertFalse(manager.verify(old.dropLast(1)))
        assertFalse(manager.verify(""))

        val new = manager.regenerate()
        assertNotEquals(old, new)
        assertFalse(manager.verify(old))
        assertTrue(manager.verify(new))
    }
}
