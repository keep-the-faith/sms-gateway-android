package pro.ktf.smsgateway.api

import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.contentLength
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import pro.ktf.smsgateway.api.routes.DocsConfig
import pro.ktf.smsgateway.api.routes.MessagingDependencies
import pro.ktf.smsgateway.api.routes.docsRoutes
import pro.ktf.smsgateway.api.routes.healthRoutes
import pro.ktf.smsgateway.api.routes.messageRoutes
import pro.ktf.smsgateway.api.routes.optOutRoutes
import pro.ktf.smsgateway.inbound.OptOutRepository
import pro.ktf.smsgateway.prototype.PrototypeBackend
import pro.ktf.smsgateway.prototype.prototypeRoutes

/** Everything the HTTP layer needs from the app. Faked in host tests. */
class ApiDependencies(
    val verifyApiKey: (String) -> Boolean,
    val docs: DocsConfig,
    val messaging: MessagingDependencies,
    val optOuts: OptOutRepository,
    /** Phase 0 device checks (status, events, SMS burst), kept under `/proto` until they are done. */
    val prototype: PrototypeBackend? = null,
)

fun Application.gatewayModule(deps: ApiDependencies) {
    install(ContentNegotiation) { json(ApiJson) }
    install(ErrorPages)
    install(RequestLimits)

    routing {
        docsRoutes(deps.docs)
        route("/v1") {
            healthRoutes(deps.messaging) // public, for monitoring
            requireApiKey(deps.verifyApiKey) {
                messageRoutes(deps.messaging)
                optOutRoutes(deps.optOuts, deps.messaging.phones)
            }
        }
        deps.prototype?.let { backend ->
            route("/proto") {
                requireApiKey(deps.verifyApiKey) { prototypeRoutes(backend) }
            }
        }
    }
}

/** Common error format for every failure. */
private val ErrorPages = createApplicationPlugin("ErrorPages") {
    application.install(StatusPages) {
        exception<ApiException> { call, cause -> call.respond(cause.status, cause.body) }
        exception<BadRequestException> { call, cause ->
            val message = cause.cause?.message?.lineSequence()?.firstOrNull() ?: cause.message ?: "Invalid request"
            call.respond(HttpStatusCode.BadRequest, ErrorBody(ErrorDetail("validation_error", message)))
        }
        exception<IllegalArgumentException> { call, cause ->
            call.respond(HttpStatusCode.BadRequest, ErrorBody(ErrorDetail("validation_error", cause.message ?: "Invalid request")))
        }
        exception<Throwable> { call, cause ->
            call.application.environment.log.error("Unhandled error on ${call.request.local.uri}", cause)
            call.respond(HttpStatusCode.InternalServerError, ErrorBody(ErrorDetail("internal_error", "Unexpected error")))
        }
        status(HttpStatusCode.NotFound) { call, _ ->
            call.respond(HttpStatusCode.NotFound, ErrorBody(ErrorDetail("not_found", "Resource not found")))
        }
        status(HttpStatusCode.MethodNotAllowed) { call, _ ->
            call.respond(HttpStatusCode.MethodNotAllowed, ErrorBody(ErrorDetail("method_not_allowed", "Method not allowed")))
        }
    }
}

/** Rejects declared bodies over [MAX_REQUEST_BYTES] early ([receiveJson] also counts the bytes read) and sets `nosniff`. */
private val RequestLimits = createApplicationPlugin("RequestLimits") {
    onCall { call ->
        call.response.header("X-Content-Type-Options", "nosniff")
        val length = call.request.contentLength()
        if (length != null && length > MAX_REQUEST_BYTES) {
            throw payloadTooLarge()
        }
    }
}
