package pro.ktf.smsgateway.api.dto

import kotlinx.serialization.Serializable

@Serializable
data class OptOutItem(
    val phone: String,
    val status: String,
    val keyword: String?,
    val source: String,
    val updatedAt: String,
)

@Serializable
data class OptOutPage(val items: List<OptOutItem>, val nextCursor: String?)
