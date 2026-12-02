package pro.ktf.smsgateway.util

import java.security.SecureRandom

/** ULID: 48-bit millisecond timestamp + 80 random bits, Crockford base32 (26 chars, sortable by time). */
object Ulid {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private val random = SecureRandom()

    fun next(timeMillis: Long = System.currentTimeMillis()): String {
        val chars = CharArray(26)
        var time = timeMillis
        for (i in 9 downTo 0) {
            chars[i] = ALPHABET[(time and 31).toInt()]
            time = time ushr 5
        }
        val bytes = ByteArray(10).also { random.nextBytes(it) }
        // 80 bits → 16 base32 characters.
        var buffer = 0
        var bits = 0
        var index = 10
        for (byte in bytes) {
            buffer = (buffer shl 8) or (byte.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                chars[index++] = ALPHABET[(buffer ushr bits) and 31]
            }
        }
        return String(chars)
    }
}
