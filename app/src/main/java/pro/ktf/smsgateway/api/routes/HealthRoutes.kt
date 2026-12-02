package pro.ktf.smsgateway.api.routes

import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import pro.ktf.smsgateway.api.ApiException
import pro.ktf.smsgateway.messaging.MessageType
import pro.ktf.smsgateway.messaging.SmsNetworkState

/**
 * `GET /healthz` (mounted under `/v1`, no API key): plain `OK` when the SMS network is usable, `503` otherwise.
 * With `?type=mms`, mobile data must be on too.
 */
fun Route.healthRoutes(deps: MessagingDependencies) {
    get("/healthz") {
        val type = call.request.queryParameters["type"] ?: MessageType.SMS
        if (type != MessageType.SMS && type != MessageType.MMS) throw ApiException.validation("'type' must be 'sms' or 'mms'")
        val subscriptionId = deps.settings().subscriptionId
        val state = deps.device.smsNetwork(subscriptionId)
        val message = when (state) {
            SmsNetworkState.READY -> null
            SmsNetworkState.SIM_UNAVAILABLE -> "The SIM card is missing or not ready"
            SmsNetworkState.RADIO_OFF -> "The phone radio is off (airplane mode?)"
            SmsNetworkState.NO_SERVICE -> "The SIM is not registered on a mobile network"
        }
        if (message != null) throw ApiException(HttpStatusCode.ServiceUnavailable, state.code, message)
        if (type == MessageType.MMS && !deps.device.mobileDataEnabled(subscriptionId)) {
            throw ApiException(HttpStatusCode.ServiceUnavailable, "mobile_data_off", "Mobile data is off: MMS cannot be sent")
        }
        call.respondText("OK")
    }
}
