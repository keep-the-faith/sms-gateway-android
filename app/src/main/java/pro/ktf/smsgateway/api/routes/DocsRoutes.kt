package pro.ktf.smsgateway.api.routes

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.host
import io.ktor.server.request.port
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import pro.ktf.smsgateway.api.ApiException
import pro.ktf.smsgateway.api.docs.DocsAssets
import pro.ktf.smsgateway.api.docs.OpenApiSpec

class DocsConfig(
    val spec: OpenApiSpec,
    val assets: DocsAssets,
    /** "Expose API docs" setting: when false, every docs route returns 404. */
    val enabled: () -> Boolean,
)

/** `GET /`, `/openapi.yaml`, `/openapi.json`, `/docs/…`: no authentication. */
fun Route.docsRoutes(config: DocsConfig) {
    fun ApplicationCall.checkEnabled() {
        if (!config.enabled()) throw ApiException.notFound()
        response.header("Content-Security-Policy", CSP)
        response.header("Referrer-Policy", "no-referrer")
    }

    get("/") {
        call.checkEnabled()
        val html = config.assets.read("index.html") ?: throw ApiException.notFound()
        call.respondBytes(html, ContentType.Text.Html.withCharset(Charsets.UTF_8))
    }
    get("/openapi.yaml") {
        call.checkEnabled()
        call.respondText(config.spec.yaml(call.serverUrl()), YAML)
    }
    get("/openapi.json") {
        call.checkEnabled()
        call.respondText(config.spec.json(call.serverUrl()), ContentType.Application.Json)
    }
    get("/docs/{path...}") {
        call.checkEnabled()
        val path = call.parameters.getAll("path").orEmpty()
        if (path.isEmpty() || path.any { it.isEmpty() || it == "." || it == ".." }) throw ApiException.notFound()
        val name = path.joinToString("/")
        val bytes = config.assets.read("docs/$name") ?: throw ApiException.notFound()
        call.response.header(HttpHeaders.CacheControl, "max-age=3600")
        call.respondBytes(bytes, contentTypeOf(name))
    }
}

/** Address the client used (Host header), so "Try it out" targets the same gateway. */
private fun ApplicationCall.serverUrl(): String {
    val host = request.host().ifEmpty { request.origin.localAddress }
    return "https://$host:${request.port()}"
}

private fun contentTypeOf(name: String): ContentType = when (name.substringAfterLast('.').lowercase()) {
    "js" -> ContentType.Text.JavaScript.withCharset(Charsets.UTF_8)
    "css" -> ContentType.Text.CSS.withCharset(Charsets.UTF_8)
    "png" -> ContentType.Image.PNG
    "html" -> ContentType.Text.Html.withCharset(Charsets.UTF_8)
    else -> ContentType.Text.Plain.withCharset(Charsets.UTF_8)
}

private val YAML = ContentType("application", "yaml").withCharset(Charsets.UTF_8)

// Swagger UI sets inline styles; everything else is served by the gateway itself.
private const val CSP =
    "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; script-src 'self'; " +
        "connect-src 'self'; frame-ancestors 'none'"
