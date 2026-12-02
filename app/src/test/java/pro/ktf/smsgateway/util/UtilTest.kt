package pro.ktf.smsgateway.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UlidTest {
    @Test
    fun `26 Crockford characters, sortable by time, unique`() {
        val a = Ulid.next(1_000)
        val b = Ulid.next(2_000)
        assertTrue(Regex("^[0-9A-HJKMNP-TV-Z]{26}$").matches(a))
        assertTrue(a < b)
        assertEquals("00000000Z8", a.take(10)) // 1000 ms = 31×32 + 8
        assertEquals(1000, List(1000) { Ulid.next(5) }.toSet().size)
    }
}

class SmsEncodingTest {
    @Test
    fun `GSM-7 segments`() {
        assertEquals(SmsLength("GSM7", 1, 160), SmsEncoding.measure("a".repeat(160)))
        assertEquals(SmsLength("GSM7", 2, 161), SmsEncoding.measure("a".repeat(161)))
        assertEquals(SmsLength("GSM7", 2, 306), SmsEncoding.measure("a".repeat(306)))
        assertEquals(SmsLength("GSM7", 3, 307), SmsEncoding.measure("a".repeat(307)))
        // French accents that exist in GSM-7, and extension characters counted twice.
        assertEquals("GSM7", SmsEncoding.measure("Rendez-vous confirmé à 10h, à demain. Ç é è ù ì ò").encoding)
        assertEquals(SmsLength("GSM7", 1, 5), SmsEncoding.measure("€x["))
        assertEquals(SmsLength("GSM7", 1, 160), SmsEncoding.measure("€".repeat(80)))
        assertEquals(SmsLength("GSM7", 2, 162), SmsEncoding.measure("€".repeat(81)))
    }

    @Test
    fun `any other character switches to UCS-2`() {
        assertEquals(SmsLength("UCS2", 1, 2), SmsEncoding.measure("ê!"))
        assertEquals(SmsLength("UCS2", 1, 70), SmsEncoding.measure("ô".repeat(70)))
        assertEquals(SmsLength("UCS2", 2, 71), SmsEncoding.measure("ô".repeat(71)))
        assertEquals(SmsLength("UCS2", 1, 2), SmsEncoding.measure("😀"))
    }
}
