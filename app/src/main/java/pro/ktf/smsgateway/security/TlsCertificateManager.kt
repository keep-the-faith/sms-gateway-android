package pro.ktf.smsgateway.security

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import pro.ktf.smsgateway.data.settings.SecretStore
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64

/**
 * Owns the server certificate: generated on first launch, stored as a PKCS#12 file whose random
 * password is kept in the [SecretStore]. The Android Keystore is not used for the key itself
 * because Netty needs an exportable private key.
 */
class TlsCertificateManager(
    private val directory: File,
    private val secrets: SecretStore,
    private val ipAddresses: () -> List<String> = { emptyList() },
) {
    private val mutex = Mutex()
    private val _material = MutableStateFlow<TlsMaterial?>(null)

    /** Null until [init] has run; a new value after [regenerate]. */
    val material: StateFlow<TlsMaterial?> = _material

    private val file get() = File(directory, FILE_NAME)

    suspend fun init(): TlsMaterial = mutex.withLock {
        _material.value ?: (load() ?: create()).also { _material.value = it }
    }

    /** New key pair and certificate: every client must update its pin. */
    suspend fun regenerate(): TlsMaterial = mutex.withLock {
        create().also { _material.value = it }
    }

    /** Null if there is no usable certificate (missing file, lost password, corrupt file). */
    private suspend fun load(): TlsMaterial? = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext null
        val password = secrets.get(SecretStore.TLS_PASSWORD)?.toCharArray() ?: return@withContext null
        runCatching {
            val keyStore = KeyStore.getInstance("PKCS12")
            file.inputStream().use { keyStore.load(it, password) }
            val certificate = keyStore.getCertificate(SelfSignedCertificate.KEY_ALIAS) as X509Certificate
            TlsMaterial(keyStore, password, certificate)
        }.getOrNull()
    }

    private suspend fun create(): TlsMaterial = withContext(Dispatchers.IO) {
        val password = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
            .toCharArray()
        val material = SelfSignedCertificate.generate(password, ipAddresses())
        directory.mkdirs()
        val tmp = File(directory, "$FILE_NAME.tmp")
        tmp.outputStream().use { material.keyStore.store(it, password) }
        // Password first: if the process dies in between, the old file is unreadable and gets replaced.
        secrets.put(SecretStore.TLS_PASSWORD, String(password))
        check(tmp.renameTo(file)) { "Cannot write $file" }
        material
    }

    private companion object {
        const val FILE_NAME = "gateway.p12"
    }
}
