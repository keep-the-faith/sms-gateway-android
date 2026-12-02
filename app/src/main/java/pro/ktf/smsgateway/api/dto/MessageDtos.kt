package pro.ktf.smsgateway.api.dto

import kotlinx.serialization.Serializable
import pro.ktf.smsgateway.api.ErrorDetail

// Required fields are nullable here so that a missing field gets a clear validation message.

@Serializable
data class SmsRequest(
    val to: String? = null,
    val text: String? = null,
    val reference: String? = null,
    val deliveryReport: Boolean = false,
    val ignoreOptOut: Boolean = false,
)

@Serializable
data class MediaInput(
    val contentType: String? = null,
    /** Base64. */
    val data: String? = null,
    val url: String? = null,
)

@Serializable
data class MmsRequest(
    val to: String? = null,
    val subject: String? = null,
    val text: String? = null,
    val media: MediaInput? = null,
    val reference: String? = null,
    val ignoreOptOut: Boolean = false,
)

@Serializable
data class SmsAccepted(
    val id: String,
    val reference: String?,
    val status: String,
    val to: String,
    val segments: Int,
    val encoding: String,
    val queuePosition: Int,
)

@Serializable
data class MmsAccepted(
    val id: String,
    val reference: String?,
    val status: String,
    val to: String,
    val queuePosition: Int,
    val mediaBytes: Int,
    val warnings: List<String>,
)

@Serializable
data class MessageStatusResponse(
    val id: String,
    val reference: String?,
    val type: String,
    val to: String,
    val status: String,
    val error: ErrorDetail?,
    val attempts: Int,
    val createdAt: String,
    val updatedAt: String,
)
