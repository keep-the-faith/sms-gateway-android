package pro.ktf.smsgateway.webhook

import org.junit.Assert.assertEquals
import org.junit.Test
import pro.ktf.smsgateway.R

class WebhookPingResultTest {
    @Test
    fun `every status gets the message telling what to check`() {
        assertEquals(R.string.webhook_ping_unreachable, webhookPingMessage(null))
        assertEquals(R.string.webhook_ping_ok, webhookPingMessage(200))
        assertEquals(R.string.webhook_ping_ok, webhookPingMessage(204))
        assertEquals(R.string.webhook_ping_redirect, webhookPingMessage(301))
        assertEquals(R.string.webhook_ping_unauthorized, webhookPingMessage(401))
        assertEquals(R.string.webhook_ping_unauthorized, webhookPingMessage(403))
        assertEquals(R.string.webhook_ping_not_found, webhookPingMessage(404))
        assertEquals(R.string.webhook_ping_refused, webhookPingMessage(400))
        assertEquals(R.string.webhook_ping_server_error, webhookPingMessage(503))
    }
}
