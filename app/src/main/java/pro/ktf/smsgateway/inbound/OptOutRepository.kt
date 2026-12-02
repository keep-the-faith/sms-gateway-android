package pro.ktf.smsgateway.inbound

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import pro.ktf.smsgateway.data.db.OptOutDao
import pro.ktf.smsgateway.data.db.OptOutEntity
import pro.ktf.smsgateway.data.db.OptOutStatus
import pro.ktf.smsgateway.webhook.WebhookEmitter
import pro.ktf.smsgateway.webhook.WebhookEventType
import java.time.Instant

object OptOutSource {
    const val SMS = "sms"
    const val MMS = "mms"
    const val API = "api"
}

/**
 * Opt-out rules: only a change of status emits an event and a confirmation, the event is always
 * stored before the confirmation is queued, and API changes (`PUT` / `DELETE`) never text the person.
 */
class OptOutRepository(
    private val dao: OptOutDao,
    private val webhooks: WebhookEmitter,
    private val confirmations: KeywordConfirmationSender,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    suspend fun isOptedOut(phone: String): Boolean = dao.get(phone)?.status == OptOutStatus.OPTED_OUT

    /** A STOP or START received by SMS or MMS. Returns true if the status changed. */
    suspend fun onKeyword(phone: String, keyword: Keyword, source: String): Boolean {
        val changed = mutex.withLock {
            val current = dao.get(phone)
            val now = clock()
            when (keyword.type) {
                KeywordType.STOP -> {
                    if (current?.status == OptOutStatus.OPTED_OUT) return@withLock false
                    dao.upsert(OptOutEntity(phone, OptOutStatus.OPTED_OUT, keyword.word, source, now))
                    webhooks.emit(WebhookEventType.OPTOUT_CREATED, phone) {
                        put("phone", phone)
                        put("keyword", keyword.word)
                        put("source", source)
                        put("receivedAt", Instant.ofEpochMilli(now).toString())
                    }
                }
                KeywordType.START -> {
                    if (current?.status != OptOutStatus.OPTED_OUT) return@withLock false
                    dao.upsert(OptOutEntity(phone, OptOutStatus.OPTED_IN, keyword.word, source, now))
                    webhooks.emit(WebhookEventType.OPTOUT_DELETED, phone) {
                        put("phone", phone)
                        put("keyword", keyword.word)
                        put("source", source)
                        put("deletedAt", Instant.ofEpochMilli(now).toString())
                    }
                }
            }
            true
        }
        if (changed) confirmations.confirm(phone, keyword.type)
        return changed
    }

    /** `PUT /v1/optout/{phone}`. False if the number was already opted out (nothing changes). */
    suspend fun optOutViaApi(phone: String): Boolean = mutex.withLock {
        if (dao.get(phone)?.status == OptOutStatus.OPTED_OUT) return@withLock false
        val now = clock()
        dao.upsert(OptOutEntity(phone, OptOutStatus.OPTED_OUT, null, OptOutSource.API, now))
        webhooks.emit(WebhookEventType.OPTOUT_CREATED, phone) {
            put("phone", phone)
            put("keyword", JsonNull)
            put("source", OptOutSource.API)
            put("receivedAt", Instant.ofEpochMilli(now).toString())
        }
        true
    }

    /** `DELETE /v1/optout/{phone}`. False if the number was not opted out. */
    suspend fun deleteViaApi(phone: String): Boolean = mutex.withLock {
        if (dao.get(phone)?.status != OptOutStatus.OPTED_OUT) return@withLock false
        val now = clock()
        dao.upsert(OptOutEntity(phone, OptOutStatus.OPTED_IN, null, OptOutSource.API, now))
        webhooks.emit(WebhookEventType.OPTOUT_DELETED, phone) {
            put("phone", phone)
            put("keyword", JsonNull)
            put("source", OptOutSource.API)
            put("deletedAt", Instant.ofEpochMilli(now).toString())
        }
        true
    }

    /** Keyset page: opted-out numbers, or every change after [since]. */
    suspend fun page(since: Long?, after: OptOutCursor?, limit: Int): List<OptOutEntity> {
        val afterUpdatedAt = after?.updatedAt ?: Long.MIN_VALUE
        val afterPhone = after?.phone.orEmpty()
        return if (since == null) {
            dao.optedOutPage(afterUpdatedAt, afterPhone, limit)
        } else {
            dao.changesPage(since, afterUpdatedAt, afterPhone, limit)
        }
    }
}

/** Position after the last item of a page. */
data class OptOutCursor(val updatedAt: Long, val phone: String)
