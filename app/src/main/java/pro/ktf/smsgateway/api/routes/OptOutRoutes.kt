package pro.ktf.smsgateway.api.routes

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import pro.ktf.smsgateway.api.ApiException
import pro.ktf.smsgateway.api.dto.OptOutItem
import pro.ktf.smsgateway.api.dto.OptOutPage
import pro.ktf.smsgateway.data.phone.PhoneNormalizer
import pro.ktf.smsgateway.inbound.OptOutCursor
import pro.ktf.smsgateway.inbound.OptOutRepository
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Base64

const val OPTOUT_DEFAULT_LIMIT = 500
const val OPTOUT_MAX_LIMIT = 5000

/** `GET /optout`, `PUT /optout/{phone}`, `DELETE /optout/{phone}` (mounted under `/v1`). */
fun Route.optOutRoutes(optOuts: OptOutRepository, phones: PhoneNormalizer) {
    get("/optout") {
        val params = call.request.queryParameters
        val since = params["since"]?.let(::parseInstant)
        val limit = params["limit"]?.let { it.toIntOrNull()?.takeIf { n -> n in 1..OPTOUT_MAX_LIMIT } }
            ?: if (params["limit"] == null) OPTOUT_DEFAULT_LIMIT else throw ApiException.validation("'limit' must be between 1 and $OPTOUT_MAX_LIMIT")
        val cursor = params["cursor"]?.let(::decodeCursor)

        val rows = optOuts.page(since?.toEpochMilli(), cursor, limit + 1)
        val page = rows.take(limit)
        val next = if (rows.size > limit) page.last().let { encodeCursor(OptOutCursor(it.updatedAt, it.phone)) } else null
        call.respond(
            OptOutPage(
                items = page.map { OptOutItem(it.phone, it.status, it.keyword, it.source, Instant.ofEpochMilli(it.updatedAt).toString()) },
                nextCursor = next,
            ),
        )
    }

    // Idempotent: 204 whether the number was already opted out or not; only a change emits an event.
    put("/optout/{phone}") {
        optOuts.optOutViaApi(phoneParameter(phones))
        call.respond(HttpStatusCode.NoContent)
    }

    delete("/optout/{phone}") {
        if (!optOuts.deleteViaApi(phoneParameter(phones))) throw ApiException.notFound("This number has not opted out")
        call.respond(HttpStatusCode.NoContent)
    }
}

private fun RoutingContext.phoneParameter(phones: PhoneNormalizer): String =
    phones.normalize(call.parameters["phone"].orEmpty()) ?: throw ApiException.validation("'phone' is not a valid phone number")

private fun parseInstant(value: String): Instant = try {
    Instant.parse(value)
} catch (_: DateTimeParseException) {
    try {
        OffsetDateTime.parse(value).toInstant()
    } catch (_: DateTimeParseException) {
        throw ApiException.validation("'since' must be an ISO-8601 date-time, e.g. 2026-12-02T09:30:00Z")
    }
}

private fun encodeCursor(cursor: OptOutCursor): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString("${cursor.updatedAt}:${cursor.phone}".toByteArray())

private fun decodeCursor(value: String): OptOutCursor {
    val decoded = runCatching { String(Base64.getUrlDecoder().decode(value)) }.getOrNull()
    val updatedAt = decoded?.substringBefore(':')?.toLongOrNull()
    val phone = decoded?.substringAfter(':', "")
    if (updatedAt == null || phone.isNullOrEmpty()) throw ApiException.validation("'cursor' is invalid: use 'nextCursor' from the previous page")
    return OptOutCursor(updatedAt, phone)
}
