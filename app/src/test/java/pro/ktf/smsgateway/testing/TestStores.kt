package pro.ktf.smsgateway.testing

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import pro.ktf.smsgateway.data.settings.AesGcmCipher
import pro.ktf.smsgateway.data.settings.SecretStore
import java.io.File
import javax.crypto.KeyGenerator

/** File-backed Preferences DataStore for host tests (one per file and per test). */
fun testDataStore(directory: File, name: String): DataStore<Preferences> =
    PreferenceDataStoreFactory.create(scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) {
        File(directory, "$name.preferences_pb")
    }

/** Same AES-GCM code as on the phone, with a software key instead of the Android Keystore. */
fun softwareCipher(): AesGcmCipher {
    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    return AesGcmCipher { key }
}

fun testSecretStore(directory: File): SecretStore = SecretStore(testDataStore(directory, "secrets"), softwareCipher())
