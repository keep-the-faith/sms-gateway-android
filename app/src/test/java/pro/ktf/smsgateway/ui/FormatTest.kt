package pro.ktf.smsgateway.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pro.ktf.smsgateway.data.db.OptOutEntity
import pro.ktf.smsgateway.inbound.KeywordConfirmationSender
import pro.ktf.smsgateway.inbound.OptOutCsv

class FormatTest {
    @Test
    fun `phones are masked`() {
        assertEquals("+33 6 •• •• 56 78", Format.maskedPhone("+33612345678"))
        assertEquals("+44 ••• 0123", Format.maskedPhone("+447700900123"))
        assertEquals("+3•••", Format.maskedPhone("+3361"))
    }

    @Test
    fun `key, signal and labels`() {
        assertEquals("gw_••••••••••••", Format.maskedKey("gw_abcdefghijklmnop"))
        assertEquals("whsec_••••••••••••", Format.maskedKey("whsec_abc"))
        assertEquals("▂▄▆·", Format.signalBars(3))
        assertEquals("····", Format.signalBars(0))
        assertEquals("", Format.signalBars(null))
        assertEquals(Format.Label.STOP_CONFIRMATION, Format.systemLabel(KeywordConfirmationSender.OPTOUT_REFERENCE))
        assertEquals(Format.Label.START_CONFIRMATION, Format.systemLabel(KeywordConfirmationSender.OPTIN_REFERENCE))
        assertNull(Format.systemLabel("appt-1"))
        assertEquals("opted out", Format.errorCode("opted_out"))
    }

    @Test
    fun `opt-out CSV`() {
        val csv = OptOutCsv.build(
            listOf(
                OptOutEntity("+33600000001", "opted_out", "STOP", "sms", 0),
                OptOutEntity("+33600000002", "opted_in", null, "api", 1_000),
                OptOutEntity("+33600000003", "opted_out", "A,\"B\"", "mms", 2_000),
            ),
        )
        assertEquals(
            "phone,status,keyword,source,updated_at\r\n" +
                "+33600000001,opted_out,STOP,sms,1970-01-01T00:00:00Z\r\n" +
                "+33600000002,opted_in,,api,1970-01-01T00:00:01Z\r\n" +
                "+33600000003,opted_out,\"A,\"\"B\"\"\",mms,1970-01-01T00:00:02Z\r\n",
            csv,
        )
    }
}
