package pro.ktf.smsgateway.api.routes

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pro.ktf.smsgateway.api.ApiException
import pro.ktf.smsgateway.api.ErrorDetail
import pro.ktf.smsgateway.api.dto.MediaInput
import pro.ktf.smsgateway.api.dto.MessageStatusResponse
import pro.ktf.smsgateway.api.dto.MmsAccepted
import pro.ktf.smsgateway.api.dto.MmsRequest
import pro.ktf.smsgateway.api.dto.SmsAccepted
import pro.ktf.smsgateway.api.dto.SmsRequest
import pro.ktf.smsgateway.api.receiveJson
import pro.ktf.smsgateway.data.phone.PhoneNormalizer
import pro.ktf.smsgateway.data.settings.Settings
import pro.ktf.smsgateway.messaging.DeviceState
import pro.ktf.smsgateway.messaging.Enqueued
import pro.ktf.smsgateway.messaging.ImageFormats
import pro.ktf.smsgateway.messaging.MediaException
import pro.ktf.smsgateway.messaging.MediaFetcher
import pro.ktf.smsgateway.messaging.MediaFiles
import pro.ktf.smsgateway.messaging.MediaProcessor
import pro.ktf.smsgateway.messaging.MessageState
import pro.ktf.smsgateway.messaging.MessageStatus
import pro.ktf.smsgateway.messaging.MessageType
import pro.ktf.smsgateway.messaging.NewMessage
import pro.ktf.smsgateway.messaging.OptedOutException
import pro.ktf.smsgateway.messaging.QueueFullException
import pro.ktf.smsgateway.messaging.QueueManager
import pro.ktf.smsgateway.util.SmsEncoding
import pro.ktf.smsgateway.util.Ulid
import java.io.File
import java.time.Instant
import java.util.Base64

class MessagingDependencies(
    val queue: QueueManager,
    val settings: () -> Settings,
    val phones: PhoneNormalizer,
    val media: MediaProcessor,
    val fetcher: MediaFetcher,
    val mediaFiles: MediaFiles,
    val device: DeviceState,
)

const val MAX_TEXT_CHARS = 1600
const val MAX_SUBJECT_CHARS = 100
const val MAX_REFERENCE_CHARS = 128
const val SYSTEM_REFERENCE_PREFIX = "system:"

/** `POST /sms`, `POST /mms`, `GET /messages/{id}` (mounted under `/v1`). */
fun Route.messageRoutes(deps: MessagingDependencies) {
    post("/sms") {
        val body = call.receiveJson<SmsRequest>()
        val settings = deps.settings()
        val to = deps.phone(body.to)
        val text = body.text?.takeIf { it.isNotEmpty() } ?: throw ApiException.validation("'text' is required")
        checkLength("text", text, MAX_TEXT_CHARS)
        val reference = checkReference(body.reference)
        checkIgnoreOptOut(body.ignoreOptOut, settings)
        deps.checkSim(settings)

        val length = SmsEncoding.measure(text)
        val message = NewMessage(
            type = MessageType.SMS,
            phone = to,
            text = text,
            reference = reference,
            deliveryReport = body.deliveryReport,
            ignoreOptOut = body.ignoreOptOut,
        )
        val enqueued = deps.queue.enqueueOrFail(message)
        call.respond(
            HttpStatusCode.Accepted,
            SmsAccepted(enqueued.id, reference, MessageState.QUEUED, to, length.segments, length.encoding, enqueued.queuePosition),
        )
    }

    post("/mms") {
        val body = call.receiveJson<MmsRequest>()
        val settings = deps.settings()
        val to = deps.phone(body.to)
        val subject = body.subject?.takeIf { it.isNotEmpty() }?.also { checkLength("subject", it, MAX_SUBJECT_CHARS) }
        val text = body.text?.takeIf { it.isNotEmpty() }?.also { checkLength("text", it, MAX_TEXT_CHARS) }
        val reference = checkReference(body.reference)
        checkIgnoreOptOut(body.ignoreOptOut, settings)
        val media = body.media ?: throw ApiException.validation("'media' is required")
        deps.checkSim(settings)

        val processed = try {
            val input = deps.readMedia(media)
            val textBytes = (subject.orEmpty() + text.orEmpty()).toByteArray(Charsets.UTF_8).size
            val budget = MediaProcessor.budget(deps.device.carrierMmsMaxBytes(settings.subscriptionId), settings.mmsMaxBytes, textBytes)
            withContext(Dispatchers.Default) { deps.media.process(input, budget) }
        } catch (e: MediaException) {
            throw e.toApiException()
        }

        val id = Ulid.next()
        val path = deps.mediaFiles.write(id, processed.bytes, processed.contentType)
        val enqueued = try {
            deps.queue.enqueueOrFail(
                NewMessage(
                    id = id,
                    type = MessageType.MMS,
                    phone = to,
                    text = text,
                    subject = subject,
                    mediaPath = path,
                    mediaContentType = processed.contentType,
                    reference = reference,
                    ignoreOptOut = body.ignoreOptOut,
                ),
            )
        } catch (e: Exception) {
            File(path).delete()
            throw e
        }
        call.respond(
            HttpStatusCode.Accepted,
            MmsAccepted(enqueued.id, reference, MessageState.QUEUED, to, enqueued.queuePosition, processed.bytes.size, processed.warnings),
        )
    }

    get("/messages/{id}") {
        val id = call.parameters["id"].orEmpty()
        val status = deps.queue.find(id) ?: throw ApiException.notFound("Message not found, or finished more than 24 hours ago")
        call.respond(status.toResponse())
    }
}

private fun MessagingDependencies.phone(input: String?): String {
    if (input.isNullOrBlank()) throw ApiException.validation("'to' is required")
    return phones.normalize(input) ?: throw ApiException.validation("'to' is not a valid phone number")
}

private fun checkLength(field: String, value: String, max: Int) {
    if (value.codePointCount(0, value.length) > max) throw ApiException.validation("'$field' must be at most $max characters")
}

private fun checkReference(reference: String?): String? {
    if (reference == null) return null
    checkLength("reference", reference, MAX_REFERENCE_CHARS)
    if (reference.startsWith(SYSTEM_REFERENCE_PREFIX)) {
        throw ApiException.validation("'reference' cannot start with '$SYSTEM_REFERENCE_PREFIX' (reserved for the gateway)")
    }
    return reference
}

private fun checkIgnoreOptOut(requested: Boolean, settings: Settings) {
    if (requested && !settings.allowIgnoreOptOut) {
        throw ApiException(
            HttpStatusCode.Forbidden,
            "ignore_optout_disabled",
            "'ignoreOptOut' is not allowed: turn on \"Allow ignoreOptOut\" in the gateway settings",
        )
    }
}

private fun MessagingDependencies.checkSim(settings: Settings) {
    if (!device.simReady(settings.subscriptionId)) {
        throw ApiException(HttpStatusCode.ServiceUnavailable, "sim_unavailable", "The SIM card is missing or not ready")
    }
}

private suspend fun MessagingDependencies.readMedia(media: MediaInput): ByteArray = when {
    media.data != null && media.url != null ->
        throw ApiException.validation("'media' must contain either 'data' or 'url', not both")
    media.data != null -> {
        val contentType = media.contentType?.lowercase()
            ?: throw ApiException.validation("'media.contentType' is required with 'media.data'")
        if (contentType !in ImageFormats.ACCEPTED) {
            throw MediaException(MediaException.Reason.UNSUPPORTED_TYPE, "Unsupported 'media.contentType': use image/jpeg, image/png, image/webp, image/gif or image/heic")
        }
        // Base64 grows data by 4/3: reject early instead of decoding a huge string.
        if (media.data.length > MediaProcessor.MAX_INPUT_BYTES / 3 * 4 + 4) {
            throw MediaException(MediaException.Reason.INPUT_TOO_LARGE, "Image is larger than 10 MB")
        }
        try {
            Base64.getDecoder().decode(media.data.filterNot { it.isWhitespace() }) // strict, line breaks allowed
        } catch (_: IllegalArgumentException) {
            throw ApiException.validation("'media.data' is not valid base64")
        }
    }
    media.url != null -> fetcher.fetch(media.url)
    else -> throw ApiException.validation("'media' must contain 'data' or 'url'")
}

private suspend fun QueueManager.enqueueOrFail(message: NewMessage): Enqueued = try {
    enqueue(message)
} catch (_: OptedOutException) {
    throw ApiException(HttpStatusCode.Conflict, "opted_out", "Recipient has opted out")
} catch (_: QueueFullException) {
    throw ApiException(HttpStatusCode.TooManyRequests, "queue_full", "The send queue is full: try again later")
}

private fun MediaException.toApiException(): ApiException = when (reason) {
    MediaException.Reason.INPUT_TOO_LARGE -> ApiException(HttpStatusCode.PayloadTooLarge, "media_input_too_large", message.orEmpty())
    MediaException.Reason.UNSUPPORTED_TYPE -> ApiException(HttpStatusCode.UnprocessableEntity, "media_unsupported_type", message.orEmpty())
    MediaException.Reason.INVALID -> ApiException(HttpStatusCode.UnprocessableEntity, "media_invalid", message.orEmpty())
    MediaException.Reason.TOO_LARGE -> ApiException(HttpStatusCode.UnprocessableEntity, "media_too_large", message.orEmpty())
    MediaException.Reason.DOWNLOAD_FAILED -> ApiException(HttpStatusCode.UnprocessableEntity, "media_download_failed", message.orEmpty())
}

private fun MessageStatus.toResponse() = MessageStatusResponse(
    id = id,
    reference = reference,
    type = type,
    to = to,
    status = status,
    error = error?.let { ErrorDetail(it.code, it.message) },
    attempts = attempts,
    createdAt = Instant.ofEpochMilli(createdAt).toString(),
    updatedAt = Instant.ofEpochMilli(updatedAt).toString(),
)
