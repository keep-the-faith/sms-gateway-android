package pro.ktf.smsgateway.inbound

import java.text.Normalizer

enum class KeywordType { STOP, START }

/** [word] is the keyword as configured (normalized), e.g. `STOP`. */
data class Keyword(val type: KeywordType, val word: String)

/**
 * Looks at the **first word** of a message: trimmed, accents and punctuation removed, upper case.
 * Every other message is ignored. STOP wins if a word is in both lists.
 */
object KeywordParser {
    fun parse(body: String, stopKeywords: Set<String>, startKeywords: Set<String>): Keyword? {
        val first = words(body).firstOrNull() ?: return null
        if (stopKeywords.any { normalize(it) == first }) return Keyword(KeywordType.STOP, first)
        if (startKeywords.any { normalize(it) == first }) return Keyword(KeywordType.START, first)
        return null
    }

    /** Same normalization as messages, for keywords typed in the settings. */
    fun normalize(word: String): String = words(word).firstOrNull().orEmpty()

    private fun words(text: String): List<String> =
        Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .uppercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotEmpty() }
}
