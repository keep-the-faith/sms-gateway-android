package pro.ktf.smsgateway.prototype

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import pro.ktf.smsgateway.api.ApiException

/*
 * Phase 0 prototype API, kept for the device checks still to run (status, events, SmsUsageMonitor
 * burst). Sending goes through /v1/sms and /v1/mms. Remove once phase 0 is validated.
 */

@Serializable
data class BurstRequest(
    val to: String,
    val count: Int,
    val text: String = "Gateway burst test",
    val intervalMs: Long = 0,
    val perMessageTimeoutMs: Long = 20_000,
)

@Serializable
data class BurstItem(val index: Int, val status: String, val error: String? = null, val durationMs: Long, val at: String)

@Serializable
data class BurstStatus(val running: Boolean, val requested: Int, val startedAt: String, val items: List<BurstItem>)

@Serializable
data class EventEntry(val at: String, val type: String, val message: String)

/** What the prototype routes need from the device. Faked in host tests. */
interface PrototypeBackend {
    fun status(): JsonObject
    /** Throws an [ApiException] (409) if a burst is already running. */
    fun startBurst(request: BurstRequest): BurstStatus
    fun burst(): BurstStatus?
    fun events(): List<EventEntry>
}

/** Mounted under `/proto` by the API module, behind the API key. */
fun Route.prototypeRoutes(backend: PrototypeBackend) {
    get("/status") { call.respond(backend.status()) }
    get("/events") { call.respond(backend.events()) }
    post("/sms/burst") {
        val request = call.receive<BurstRequest>()
        require(request.to.isNotBlank()) { "'to' is required" }
        require(request.count in 1..500) { "'count' must be 1 to 500" }
        call.respond(HttpStatusCode.Accepted, backend.startBurst(request))
    }
    get("/sms/burst") {
        call.respond(backend.burst() ?: throw ApiException.notFound("No burst started yet"))
    }
}
