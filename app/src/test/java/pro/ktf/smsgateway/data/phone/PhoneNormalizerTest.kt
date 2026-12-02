package pro.ktf.smsgateway.data.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneNormalizerTest {
    private val normalizer = PhoneNormalizer()

    @Test
    fun `French formats all give the same E164 number`() {
        listOf("+33612345678", "0612345678", "06 12 34 56 78", "06.12.34.56.78", "0033 6 12 34 56 78", "+33 (0)6 12 34 56 78")
            .forEach { assertEquals(it, "+33612345678", normalizer.normalize(it)) }
    }

    @Test
    fun `foreign numbers keep their country`() {
        assertEquals("+447911123456", normalizer.normalize("+44 7911 123456"))
        assertEquals("+32470123456", normalizer.normalize("+32 470 12 34 56"))
    }

    @Test
    fun `not a phone number`() {
        listOf("", "   ", "hello", "123", "+33", "06123456789012345678", "x".repeat(40)).forEach {
            assertNull(it, normalizer.normalize(it))
        }
    }
}
