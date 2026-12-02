package pro.ktf.smsgateway.data.phone

import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil

/**
 * Normalizes phone numbers to E.164, so that an opt-out matches whatever format is received
 * (`06 12 34 56 78`, `+33612345678`, `0033 6…`). National numbers use [defaultRegion].
 */
class PhoneNormalizer(private val defaultRegion: String = "FR") {
    private val util = PhoneNumberUtil.getInstance()

    /** E.164 number, or null if [input] cannot be a phone number. */
    fun normalize(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty() || trimmed.length > 32) return null
        return try {
            val number = util.parse(trimmed, defaultRegion)
            if (util.isPossibleNumber(number)) util.format(number, PhoneNumberUtil.PhoneNumberFormat.E164) else null
        } catch (_: NumberParseException) {
            null
        }
    }
}
