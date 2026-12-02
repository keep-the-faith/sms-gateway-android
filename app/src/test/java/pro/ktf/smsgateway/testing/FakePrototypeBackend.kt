package pro.ktf.smsgateway.testing

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import pro.ktf.smsgateway.prototype.BurstRequest
import pro.ktf.smsgateway.prototype.BurstStatus
import pro.ktf.smsgateway.prototype.EventEntry
import pro.ktf.smsgateway.prototype.PrototypeBackend

object FakePrototypeBackend : PrototypeBackend {
    override fun status(): JsonObject = buildJsonObject { put("fake", true) }
    override fun startBurst(request: BurstRequest) = BurstStatus(true, request.count, "now", emptyList())
    override fun burst(): BurstStatus? = null
    override fun events(): List<EventEntry> = emptyList()
}
