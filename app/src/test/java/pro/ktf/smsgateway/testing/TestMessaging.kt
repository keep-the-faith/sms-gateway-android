package pro.ktf.smsgateway.testing

import pro.ktf.smsgateway.api.ApiDependencies
import pro.ktf.smsgateway.api.routes.DocsConfig
import pro.ktf.smsgateway.api.routes.MessagingDependencies
import pro.ktf.smsgateway.data.db.OptOutStatus
import pro.ktf.smsgateway.data.phone.PhoneNormalizer
import pro.ktf.smsgateway.data.settings.Settings
import pro.ktf.smsgateway.inbound.KeywordConfirmationSender
import pro.ktf.smsgateway.inbound.OptOutRepository
import pro.ktf.smsgateway.messaging.DeviceState
import pro.ktf.smsgateway.messaging.MediaException
import pro.ktf.smsgateway.messaging.MediaFiles
import pro.ktf.smsgateway.messaging.MediaProcessor
import pro.ktf.smsgateway.messaging.MessageStatusCache
import pro.ktf.smsgateway.messaging.QueueManager
import pro.ktf.smsgateway.messaging.SendOutcome
import pro.ktf.smsgateway.messaging.SmsNetworkState
import pro.ktf.smsgateway.prototype.PrototypeBackend
import pro.ktf.smsgateway.webhook.WebhookDispatcher
import java.io.File

/** Messaging and opt-out stack with in-memory fakes; the queue worker is not started unless a test runs it. */
class TestMessaging(mediaDirectory: File) {
    val dao = FakeQueueDao()
    val optOutDao = FakeOptOutDao()
    val outbox = FakeWebhookOutboxDao()
    var settings = Settings(webhookUrl = "https://hooks.example.com/gateway")
    var simReady = true
    var smsNetwork = SmsNetworkState.READY
    var mobileData = true
    var carrierMmsLimit: Int? = 600_000
    val codec = FakeImageCodec()
    val downloads = mutableMapOf<String, ByteArray>()
    val statuses = MessageStatusCache()
    val mediaDirectory = File(mediaDirectory, "media")

    val queue = QueueManager(dao, { optOutDao.get(it)?.status == OptOutStatus.OPTED_OUT }, { SendOutcome.Sent }, statuses, { settings })
    val webhooks = WebhookDispatcher(outbox, { settings }, {})
    val optOuts = OptOutRepository(optOutDao, webhooks, KeywordConfirmationSender({ queue.enqueue(it) }, { settings }))

    val deps = MessagingDependencies(
        queue = queue,
        settings = { settings },
        phones = PhoneNormalizer(),
        media = MediaProcessor(codec),
        fetcher = { url -> downloads[url] ?: throw MediaException(MediaException.Reason.DOWNLOAD_FAILED, "Could not download 'media.url': HTTP 404") },
        mediaFiles = MediaFiles(this.mediaDirectory),
        device = object : DeviceState {
            override fun simReady(subscriptionId: Int) = simReady
            override fun smsNetwork(subscriptionId: Int) = smsNetwork
            override fun mobileDataEnabled(subscriptionId: Int) = mobileData
            override fun carrierMmsMaxBytes(subscriptionId: Int) = carrierMmsLimit
        },
    )

    fun api(verifyApiKey: (String) -> Boolean, docs: DocsConfig, prototype: PrototypeBackend? = null) =
        ApiDependencies(verifyApiKey, docs, deps, optOuts, prototype)
}
