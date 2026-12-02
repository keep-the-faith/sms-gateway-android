package pro.ktf.smsgateway.api

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

val ApiJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

const val MAX_REQUEST_BYTES = 15L * 1024 * 1024

/**
 * Reads a JSON body, counting the bytes actually received (a missing or false `Content-Length`
 * does not bypass the 15 MB limit), with readable validation errors.
 */
suspend inline fun <reified T> ApplicationCall.receiveJson(): T {
    val bytes = receiveChannel().readBuffer(MAX_REQUEST_BYTES + 1).readByteArray()
    if (bytes.size > MAX_REQUEST_BYTES) throw payloadTooLarge()
    if (bytes.isEmpty()) throw ApiException.validation("Request body is empty: send a JSON object")
    return try {
        ApiJson.decodeFromString<T>(bytes.decodeToString())
    } catch (e: SerializationException) {
        throw ApiException.validation("Invalid JSON: ${e.message?.lineSequence()?.firstOrNull() ?: "malformed body"}")
    } catch (e: IllegalArgumentException) {
        throw ApiException.validation(e.message ?: "Invalid request")
    }
}

fun payloadTooLarge() = ApiException(HttpStatusCode.PayloadTooLarge, "payload_too_large", "Request body is larger than 15 MB")
