package pro.ktf.smsgateway.inbound

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pro.ktf.smsgateway.data.db.QueuePriority
import pro.ktf.smsgateway.data.settings.Settings
import pro.ktf.smsgateway.messaging.MessageKind
import pro.ktf.smsgateway.messaging.NewMessage
import pro.ktf.smsgateway.messaging.OptedOutException

class KeywordConfirmationSenderTest {
    private val queued = mutableListOf<NewMessage>()
    private var settings = Settings()
    private var now = 0L
    private var refuse = false
    private val sender = KeywordConfirmationSender(
        { if (refuse) throw OptedOutException() else queued += it },
        { settings },
        { now },
    )

    @Test
    fun `STOP and START confirmations`() = runTest {
        assertTrue(sender.confirm("+33600000001", KeywordType.STOP))
        assertTrue(sender.confirm("+33600000001", KeywordType.START))

        val (stop, start) = queued
        assertEquals(Settings.DEFAULT_STOP_CONFIRMATION, stop.text)
        assertEquals(KeywordConfirmationSender.OPTOUT_REFERENCE, stop.reference)
        assertTrue("the STOP confirmation skips the opt-out check", stop.ignoreOptOut)
        assertEquals(Settings.DEFAULT_START_CONFIRMATION, start.text)
        assertEquals(KeywordConfirmationSender.OPTIN_REFERENCE, start.reference)
        assertFalse("the START confirmation goes through the opt-out check", start.ignoreOptOut)
        queued.forEach {
            assertEquals(QueuePriority.HIGH, it.priority)
            assertEquals(MessageKind.SYSTEM, it.kind)
            assertFalse(it.deliveryReport)
        }
    }

    @Test
    fun `at most one confirmation per number and per type every 24 hours`() = runTest {
        assertTrue(sender.confirm("+33600000001", KeywordType.STOP))
        now += 3_600_000
        assertTrue("other type", sender.confirm("+33600000001", KeywordType.START))
        assertTrue("other number", sender.confirm("+33600000002", KeywordType.STOP))
        assertFalse(sender.confirm("+33600000001", KeywordType.STOP))
        assertFalse(sender.confirm("+33600000001", KeywordType.START))

        now = 24 * 3_600_000L
        assertTrue("24 h after the first STOP confirmation", sender.confirm("+33600000001", KeywordType.STOP))
        assertFalse("START was confirmed 23 h ago", sender.confirm("+33600000001", KeywordType.START))
        assertEquals(4, queued.size)
    }

    @Test
    fun `turned off or blank text sends nothing`() = runTest {
        settings = Settings(stopConfirmationEnabled = false, startConfirmationText = " ")
        assertFalse(sender.confirm("+33600000001", KeywordType.STOP))
        assertFalse(sender.confirm("+33600000001", KeywordType.START))
        assertTrue(queued.isEmpty())
    }

    @Test
    fun `a confirmation refused by the queue does not count`() = runTest {
        refuse = true
        assertFalse(sender.confirm("+33600000001", KeywordType.START))
        refuse = false
        assertTrue(sender.confirm("+33600000001", KeywordType.START))
    }

    @Test
    fun `texts must fit in one GSM-7 SMS`() {
        assertNull(KeywordConfirmationSender.validateText(Settings.DEFAULT_STOP_CONFIRMATION))
        assertNull(KeywordConfirmationSender.validateText(Settings.DEFAULT_START_CONFIRMATION))
        assertNull(KeywordConfirmationSender.validateText("Vous etes desinscrit. Répondez START pour vous réinscrire."))
        assertNull(KeywordConfirmationSender.validateText("a".repeat(160)))
        assertNotNull(KeywordConfirmationSender.validateText("a".repeat(161)))
        assertNotNull(KeywordConfirmationSender.validateText("{}".repeat(41))) // escaped characters count twice
        assertNotNull(KeywordConfirmationSender.validateText("Désinscrit ✅"))
        assertNotNull(KeywordConfirmationSender.validateText("ç ô"))
        assertNotNull(KeywordConfirmationSender.validateText("  "))
    }
}
