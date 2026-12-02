package pro.ktf.smsgateway.api

import io.ktor.http.HttpStatusCode
import kotlinx.serialization.Serializable

/** Body of every error response: `{ "error": { "code": "…", "message": "…" } }`. */
@Serializable
data class ErrorBody(val error: ErrorDetail)

@Serializable
data class ErrorDetail(val code: String, val message: String)

/** Thrown by route handlers; turned into the common error format by StatusPages. */
class ApiException(
    val status: HttpStatusCode,
    val code: String,
    override val message: String,
) : RuntimeException(message) {
    val body get() = ErrorBody(ErrorDetail(code, message))

    companion object {
        fun validation(message: String) = ApiException(HttpStatusCode.BadRequest, "validation_error", message)
        fun notFound(message: String = "Resource not found") = ApiException(HttpStatusCode.NotFound, "not_found", message)
    }
}
