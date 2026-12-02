package pro.ktf.smsgateway.ui

import pro.ktf.smsgateway.inbound.KeywordConfirmationSender

/** Display helpers. Numbers are never shown in full, message text never at all. */
object Format {
    /** `+33612345678` → `+33 6 •• •• 56 78`; other numbers keep their first 3 and last 4 characters. */
    fun maskedPhone(phone: String): String {
        if (phone.startsWith("+33") && phone.length == 12) {
            val d = phone.substring(3)
            return "+33 ${d[0]} •• •• ${d.substring(5, 7)} ${d.substring(7, 9)}"
        }
        if (phone.length <= 7) return phone.take(2) + "•••"
        return phone.take(3) + " ••• " + phone.takeLast(4)
    }

    /** `gw_abcdef…` → `gw_••••••••••••`. */
    fun maskedKey(key: String): String = key.substringBefore('_', "") + "_" + "•".repeat(12)

    /** Signal level 0..4 as bars. */
    fun signalBars(level: Int?): String = if (level == null) "" else "▂▄▆█".take(level.coerceIn(0, 4)).padEnd(4, '·')

    enum class Label { STOP_CONFIRMATION, START_CONFIRMATION }

    /** System messages get a label instead of their reference. */
    fun systemLabel(reference: String?): Label? = when (reference) {
        KeywordConfirmationSender.OPTOUT_REFERENCE -> Label.STOP_CONFIRMATION
        KeywordConfirmationSender.OPTIN_REFERENCE -> Label.START_CONFIRMATION
        else -> null
    }

    /** `opted_out` → `opted out`. */
    fun errorCode(code: String): String = code.replace('_', ' ')
}
