package pro.ktf.smsgateway.webhook

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** `X-Gateway-Signature: sha256=<hex HMAC-SHA256(secret, timestamp + "." + body)>`. */
object WebhookSigner {
    fun sign(secret: String, timestamp: Long, body: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256")) }
        val digest = mac.doFinal("$timestamp.$body".toByteArray(Charsets.UTF_8))
        return "sha256=" + digest.joinToString("") { "%02x".format(it) }
    }
}
