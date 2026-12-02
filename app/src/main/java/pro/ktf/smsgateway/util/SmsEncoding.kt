package pro.ktf.smsgateway.util

/** How a text is sent: GSM 03.38 7-bit when every character allows it, UCS-2 otherwise. */
data class SmsLength(val encoding: String, val segments: Int, val units: Int)

object SmsEncoding {
    const val GSM7 = "GSM7"
    const val UCS2 = "UCS2"

    private const val BASIC =
        "@£\$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞ\u001BÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?" +
            "¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà"

    /** Extension table: each of these takes 2 septets (escape + character). */
    private const val EXTENSION = "\u000C^{}\\[~]|€"

    fun measure(text: String): SmsLength {
        var septets = 0
        for (char in text) {
            septets += when {
                BASIC.indexOf(char) >= 0 -> 1
                EXTENSION.indexOf(char) >= 0 -> 2
                else -> return ucs2(text)
            }
        }
        val segments = if (septets <= 160) 1 else (septets + 152) / 153
        return SmsLength(GSM7, segments, septets)
    }

    private fun ucs2(text: String): SmsLength {
        val units = text.length // UTF-16 code units
        val segments = if (units <= 70) 1 else (units + 66) / 67
        return SmsLength(UCS2, segments, units)
    }
}
