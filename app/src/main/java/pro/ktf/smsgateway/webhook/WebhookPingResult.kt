package pro.ktf.smsgateway.webhook

import androidx.annotation.StringRes
import pro.ktf.smsgateway.R

/** Text of the webhook "Test" button for the HTTP status of the ping (null: server unreachable); `%d` is the status. */
@StringRes
fun webhookPingMessage(code: Int?): Int = when {
    code == null -> R.string.webhook_ping_unreachable
    code in 200..299 -> R.string.webhook_ping_ok
    code in 300..399 -> R.string.webhook_ping_redirect
    code == 401 || code == 403 -> R.string.webhook_ping_unauthorized
    code == 404 || code == 405 -> R.string.webhook_ping_not_found
    code in 500..599 -> R.string.webhook_ping_server_error
    else -> R.string.webhook_ping_refused
}
