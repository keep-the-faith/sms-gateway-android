package pro.ktf.smsgateway.api

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.auth.AuthenticationChecked
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RouteSelector
import io.ktor.server.routing.RouteSelectorEvaluation
import io.ktor.server.routing.RoutingResolveContext

class ApiKeyAuthConfig {
    /** Constant-time check of the bearer token. */
    var verify: (String) -> Boolean = { false }
}

/** `Authorization: Bearer <api-key>` on every route of the scope it is installed in. */
val ApiKeyAuth = createRouteScopedPlugin("ApiKeyAuth", ::ApiKeyAuthConfig) {
    val verify = pluginConfig.verify
    on(AuthenticationChecked) { call ->
        val header = call.request.headers[HttpHeaders.Authorization]
        val token = header
            ?.takeIf { it.length > BEARER.length && it.regionMatches(0, BEARER, 0, BEARER.length, ignoreCase = true) }
            ?.substring(BEARER.length)
            ?.trim()
        if (token == null || !verify(token)) {
            call.response.header(HttpHeaders.WWWAuthenticate, "Bearer")
            call.respond(HttpStatusCode.Unauthorized, ErrorBody(ErrorDetail("unauthorized", "Missing or invalid API key")))
        }
    }
}

private const val BEARER = "Bearer "

/** Routes declared in [build] need the API key; sibling routes of the same path stay public. */
fun Route.requireApiKey(verify: (String) -> Boolean, build: Route.() -> Unit): Route =
    createChild(ApiKeySelector).apply {
        install(ApiKeyAuth) { this.verify = verify }
        build()
    }

/** Matches without consuming a path segment, like Ktor's `authenticate { }`. */
private object ApiKeySelector : RouteSelector() {
    override suspend fun evaluate(context: RoutingResolveContext, segmentIndex: Int) = RouteSelectorEvaluation.Transparent
    override fun toString() = "(api-key)"
}
