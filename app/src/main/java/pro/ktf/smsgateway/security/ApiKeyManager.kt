package pro.ktf.smsgateway.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pro.ktf.smsgateway.data.settings.SecretStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** The bearer API key: `gw_` + 32 random bytes (base64url), stored encrypted. */
class ApiKeyManager(private val secrets: SecretStore) {
    private val mutex = Mutex()
    private val _apiKey = MutableStateFlow<String?>(null)

    /** Null until [init] has run. */
    val apiKey: StateFlow<String?> = _apiKey

    /** Loads the key, or generates it on first launch. */
    suspend fun init(): String = mutex.withLock {
        _apiKey.value ?: (secrets.get(SecretStore.API_KEY) ?: newKey().also { secrets.put(SecretStore.API_KEY, it) })
            .also { _apiKey.value = it }
    }

    /** Replaces the key: the old one stops working immediately. */
    suspend fun regenerate(): String = mutex.withLock {
        newKey().also {
            secrets.put(SecretStore.API_KEY, it)
            _apiKey.value = it
        }
    }

    /** Constant-time comparison. Always false before [init]. */
    fun verify(token: String): Boolean {
        val expected = _apiKey.value ?: return false
        return MessageDigest.isEqual(token.toByteArray(), expected.toByteArray())
    }

    companion object {
        const val PREFIX = "gw_"

        fun newKey(): String {
            val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
            return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }
}
