package pro.ktf.smsgateway.messaging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MmsResponseStatusTest {
    @Test
    fun `only 0x80 is ok`() {
        assertEquals("ok", mmsResponseStatusName(0x80))
        assertEquals("mms_service_denied", mmsResponseStatusName(0xE1))
        assertEquals("mms_service_denied", mmsResponseStatusName(0x82))
        assertEquals("mms_lack_of_prepaid", mmsResponseStatusName(0xEB))
        assertEquals("mms_rejected", mmsResponseStatusName(0xE0))
        assertEquals("mms_rejected", mmsResponseStatusName(0x81))
    }

    @Test
    fun `carrier transient failures are retried, refusals are not`() {
        assertEquals("mms_carrier_transient", mmsResponseStatusName(0xC3))
        assertTrue(SendErrors.isTransient(mmsResponseStatusName(0xC0)))
        assertFalse(SendErrors.isTransient(mmsResponseStatusName(0xE1)))
    }
}
