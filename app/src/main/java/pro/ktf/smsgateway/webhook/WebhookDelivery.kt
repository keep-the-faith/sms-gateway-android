package pro.ktf.smsgateway.webhook

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import pro.ktf.smsgateway.data.db.WebhookOutboxDao
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.min

/** One HTTP POST to the webhook. Returns the HTTP status, or null if the server could not be reached. */
fun interface WebhookTransport {
    suspend fun post(url: String, event: String, deliveryId: String, body: String, secret: String, timestampSeconds: Long): Int?
}

class OkHttpWebhookTransport(client: OkHttpClient = OkHttpClient()) : WebhookTransport {
    private val client = client.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    override suspend fun post(url: String, event: String, deliveryId: String, body: String, secret: String, timestampSeconds: Long): Int? =
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "sms-gateway")
                    .header("X-Gateway-Event", event)
                    .header("X-Gateway-Delivery", deliveryId)
                    .header("X-Gateway-Timestamp", timestampSeconds.toString())
                    .header("X-Gateway-Signature", WebhookSigner.sign(secret, timestampSeconds, body))
                    .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                client.newCall(request).execute().use { it.code }
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null // malformed URL
            }
        }
}

/**
 * Delivers the outbox: only the oldest pending event of each phone number is tried, so events
 * about one number arrive in order. A `2xx` deletes the event; anything else retries with an
 * exponential backoff (30 s, doubled, 1 h max); events are given up after 24 h.
 */
class WebhookDelivery(
    private val dao: WebhookOutboxDao,
    private val transport: WebhookTransport,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    /** Delivers everything that is due. Returns when the next attempt is due (epoch ms), or null if the outbox is empty. */
    suspend fun deliverDue(url: String?, secret: String?): Long? = mutex.withLock {
        dao.deleteCreatedBefore(clock() - MAX_AGE_MS)
        if (url.isNullOrBlank() || secret.isNullOrBlank()) {
            dao.deleteAll() // webhook turned off: nothing will ever be delivered
            return@withLock null
        }
        while (true) {
            val due = dao.deliverable(clock(), BATCH)
            if (due.isEmpty()) break
            for (event in due) {
                val code = transport.post(url, event.event, event.id, event.payload, secret, clock() / 1000)
                if (code != null && code in 200..299) {
                    dao.delete(event.seq)
                } else {
                    val attempts = event.attempts + 1
                    dao.reschedule(event.seq, attempts, clock() + backoff(attempts))
                }
            }
        }
        dao.nextAttemptAt()
    }

    companion object {
        const val MAX_AGE_MS = 24 * 3_600_000L
        private const val BATCH = 50

        /** 30 s, 1 min, 2 min, … 1 h max. */
        fun backoff(attempts: Int): Long = min(3_600_000L, 30_000L shl min(attempts - 1, 10))
    }
}
