package pro.ktf.smsgateway.di

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pro.ktf.smsgateway.R
import pro.ktf.smsgateway.api.ApiDependencies
import pro.ktf.smsgateway.api.docs.AndroidDocsAssets
import pro.ktf.smsgateway.api.docs.OpenApiSpec
import pro.ktf.smsgateway.api.routes.DocsConfig
import pro.ktf.smsgateway.data.db.AppDatabase
import pro.ktf.smsgateway.data.settings.AesGcmCipher
import pro.ktf.smsgateway.data.settings.SecretStore
import pro.ktf.smsgateway.data.settings.SettingsRepository
import pro.ktf.smsgateway.data.settings.androidKeystoreKey
import pro.ktf.smsgateway.api.routes.MessagingDependencies
import pro.ktf.smsgateway.data.db.OptOutStatus
import pro.ktf.smsgateway.data.phone.PhoneNormalizer
import pro.ktf.smsgateway.inbound.InboundHandler
import pro.ktf.smsgateway.inbound.KeywordConfirmationSender
import pro.ktf.smsgateway.inbound.OptOutRepository
import pro.ktf.smsgateway.messaging.AndroidDeviceState
import pro.ktf.smsgateway.messaging.AndroidImageCodec
import pro.ktf.smsgateway.messaging.MediaFiles
import pro.ktf.smsgateway.messaging.MediaProcessor
import pro.ktf.smsgateway.messaging.MessageStatusCache
import pro.ktf.smsgateway.messaging.MmsSender
import pro.ktf.smsgateway.messaging.OkHttpMediaFetcher
import pro.ktf.smsgateway.messaging.QueueManager
import pro.ktf.smsgateway.messaging.QueueProgressTracker
import pro.ktf.smsgateway.messaging.SmsSender
import pro.ktf.smsgateway.messaging.TelephonyMessageSender
import pro.ktf.smsgateway.prototype.AndroidPrototypeBackend
import pro.ktf.smsgateway.prototype.EventLog
import pro.ktf.smsgateway.security.ApiKeyManager
import pro.ktf.smsgateway.security.TlsCertificateManager
import pro.ktf.smsgateway.service.NetworkMonitor
import pro.ktf.smsgateway.service.SimInfo
import pro.ktf.smsgateway.inbound.OptOutCsv
import pro.ktf.smsgateway.util.Ulid
import pro.ktf.smsgateway.webhook.MessageWebhookEvents
import pro.ktf.smsgateway.webhook.OkHttpWebhookTransport
import pro.ktf.smsgateway.webhook.WebhookConfig
import pro.ktf.smsgateway.webhook.WebhookDelivery
import pro.ktf.smsgateway.webhook.WebhookDispatcher
import pro.ktf.smsgateway.webhook.WebhookEventType
import pro.ktf.smsgateway.webhook.WebhookScheduler
import pro.ktf.smsgateway.webhook.webhookPayload
import pro.ktf.smsgateway.webhook.webhookPingMessage
import java.io.File

data class ServerState(
    val running: Boolean = false,
    val port: Int? = null,
    /** Time for Netty to start, in ms. */
    val startupMs: Long? = null,
    val startedAtMillis: Long? = null,
    val error: String? = null,
)

private val Context.settingsDataStore by preferencesDataStore("settings")
private val Context.secretsDataStore by preferencesDataStore("secrets")

/** Manual dependency container, one per process. */
class AppContainer(private val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val events = EventLog()
    val serverState = MutableStateFlow(ServerState())

    val database by lazy { AppDatabase.create(context) }
    val settings = SettingsRepository(context.settingsDataStore, scope)
    private val secrets = SecretStore(
        context.secretsDataStore,
        AesGcmCipher(lazy { androidKeystoreKey(KEYSTORE_ALIAS) }::value),
    )
    val apiKeys = ApiKeyManager(secrets)
    val network = NetworkMonitor(context).apply { start() }
    val tls = TlsCertificateManager(File(context.noBackupFilesDir, "tls"), secrets) { network.addresses.value }

    val statusCache = MessageStatusCache()
    val device = AndroidDeviceState(context)
    val simInfo = SimInfo(context)
    val mediaFiles = MediaFiles(File(context.noBackupFilesDir, "media"))
    private val phones = PhoneNormalizer()
    val smsSender: SmsSender by lazy {
        SmsSender(context, events) { id, delivered -> scope.launch { queue.onDeliveryReport(id, delivered) } }
    }
    val mmsSender by lazy { MmsSender(context, events) }

    private val webhookScheduler = WebhookScheduler(context)
    val webhookConfig = WebhookConfig(settings, secrets)
    private val webhookTransport = OkHttpWebhookTransport()
    val webhookDelivery by lazy { WebhookDelivery(database.webhookOutboxDao(), webhookTransport) }
    private val webhooks by lazy {
        WebhookDispatcher(database.webhookOutboxDao(), { settings.state.value }, webhookScheduler::deliverNow)
    }

    /** Batch progress for the screen, fed by the queue size and the status changes. */
    val queueProgress: QueueProgressTracker by lazy {
        QueueProgressTracker().also { tracker ->
            scope.launch { database.queueDao().observeCount().collect(tracker::onPending) }
        }
    }

    val queue: QueueManager by lazy {
        val optOutDao = database.optOutDao()
        val messageEvents = MessageWebhookEvents(webhooks)
        val progress = queueProgress
        QueueManager(
            dao = database.queueDao(),
            optOuts = { phone -> optOutDao.get(phone)?.status == OptOutStatus.OPTED_OUT },
            sender = TelephonyMessageSender(smsSender, mmsSender) { settings.state.value },
            statuses = statusCache,
            settings = { settings.state.value },
            onStatusChange = { status ->
                progress.onStatusChange(status)
                messageEvents.onStatusChange(status)
            },
        )
    }

    val optOuts by lazy {
        val confirmations = KeywordConfirmationSender({ queue.enqueue(it) }, { settings.state.value })
        OptOutRepository(database.optOutDao(), webhooks, confirmations)
    }
    val inbound by lazy { InboundHandler(phones, optOuts, { settings.state.value }, events) }

    val apiDependencies by lazy {
        ApiDependencies(
            verifyApiKey = apiKeys::verify,
            docs = DocsConfig(OpenApiSpec.fromResources(), AndroidDocsAssets(context.assets)) { settings.state.value.exposeDocs },
            messaging = MessagingDependencies(
                queue = queue,
                settings = { settings.state.value },
                phones = phones,
                media = MediaProcessor(AndroidImageCodec()),
                fetcher = OkHttpMediaFetcher(),
                mediaFiles = mediaFiles,
                device = device,
            ),
            optOuts = optOuts,
            prototype = AndroidPrototypeBackend(context, this),
        )
    }

    private val initMutex = Mutex()

    /** Loads or creates the API key and the certificate (first launch). Safe to call many times. */
    suspend fun initialize() = initMutex.withLock {
        removePhase0Leftovers()
        apiKeys.init()
        tls.init()
        val queued = database.queueDao().observeAll().first()
        mediaFiles.deleteOrphans(queued.mapNotNull { it.mediaPath }.toSet())
        webhookScheduler.scheduleCleanup()
        webhookScheduler.deliverNow() // events left in the outbox by a previous run
    }

    /** Webhook "Test" button: sends a `ping` event and returns the result, with what to check when it failed. */
    suspend fun pingWebhook(): String {
        val url = settings.current().webhookUrl ?: return context.getString(R.string.webhook_ping_no_url)
        val secret = webhookConfig.secret() ?: return context.getString(R.string.webhook_ping_no_secret)
        val now = System.currentTimeMillis()
        val id = Ulid.next(now)
        val code = webhookTransport.post(url, WebhookEventType.PING, id, webhookPayload(id, WebhookEventType.PING, now) {}, secret, now / 1000)
        return context.getString(webhookPingMessage(code), code)
    }

    /** Settings screen: every opt-out row as CSV. */
    suspend fun optOutsCsv(): String = OptOutCsv.build(database.optOutDao().all())

    private fun removePhase0Leftovers() {
        context.deleteSharedPreferences("prototype")
        File(context.filesDir, "gateway.p12").delete()
    }

    private companion object {
        const val KEYSTORE_ALIAS = "gateway_secrets"
    }
}
