package pro.ktf.smsgateway.inbound

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pro.ktf.smsgateway.data.db.OptOutStatus
import pro.ktf.smsgateway.data.phone.PhoneNormalizer
import pro.ktf.smsgateway.testing.TestMessaging

/** Opt-out rules (plan §6) through the real repository, confirmation sender and queue, with in-memory DAOs. */
class OptOutRepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val app by lazy { TestMessaging(tmp.root) }
    private val inbound by lazy { InboundHandler(PhoneNormalizer(), app.optOuts, { app.settings }, null) }
    private val phone = "+33612345678"

    private fun events() = app.outbox.all.map { Json.parseToJsonElement(it.payload).jsonObject }
    private fun JsonObject.event() = getValue("event").jsonPrimitive.content
    private fun JsonObject.data() = getValue("data").jsonObject
    private fun queuedReferences() = app.dao.all.map { it.reference }

    @Test
    fun `STOP opts out once, emits optout_created before queuing the confirmation`() = runTest {
        inbound.handle("0612345678", "Stop.", OptOutSource.SMS)
        assertTrue(app.optOuts.isOptedOut(phone))
        val row = app.optOutDao.get(phone)!!
        assertEquals("STOP", row.keyword)
        assertEquals("sms", row.source)

        val event = events().single()
        assertEquals("optout.created", event.event())
        assertEquals(phone, event.data().getValue("phone").jsonPrimitive.content)
        assertEquals("STOP", event.data().getValue("keyword").jsonPrimitive.content)
        assertEquals("sms", event.data().getValue("source").jsonPrimitive.content)
        assertEquals(phone, app.outbox.all.single().orderingKey)
        assertEquals(listOf(KeywordConfirmationSender.OPTOUT_REFERENCE), queuedReferences())

        inbound.handle(phone, "STOP", OptOutSource.MMS)
        assertEquals("a second STOP changes nothing", 1, events().size)
        assertEquals(1, app.dao.all.size)
        assertEquals("sms", app.optOutDao.get(phone)!!.source)
    }

    @Test
    fun `START from a number that never opted out does nothing`() = runTest {
        inbound.handle(phone, "START", OptOutSource.SMS)
        assertEquals(null, app.optOutDao.get(phone))
        assertTrue(events().isEmpty())
        assertTrue(app.dao.all.isEmpty())
    }

    @Test
    fun `STOP, START, STOP within minutes - status follows, one confirmation of each type`() = runTest {
        inbound.handle(phone, "STOP", OptOutSource.SMS)
        inbound.handle(phone, "start", OptOutSource.MMS)
        assertFalse(app.optOuts.isOptedOut(phone))
        inbound.handle(phone, "STOP", OptOutSource.SMS)
        assertTrue(app.optOuts.isOptedOut(phone))

        assertEquals(listOf("optout.created", "optout.deleted", "optout.created"), events().map { it.event() })
        assertEquals("mms", events()[1].data().getValue("source").jsonPrimitive.content)
        assertEquals(
            listOf(KeywordConfirmationSender.OPTOUT_REFERENCE, KeywordConfirmationSender.OPTIN_REFERENCE),
            queuedReferences(),
        )
    }

    @Test
    fun `DELETE opts in without texting the person`() = runTest {
        assertFalse("not opted out yet", app.optOuts.deleteViaApi(phone))
        inbound.handle(phone, "STOP", OptOutSource.SMS)
        assertTrue(app.optOuts.deleteViaApi(phone))
        assertFalse(app.optOuts.deleteViaApi(phone))

        val row = app.optOutDao.get(phone)!!
        assertEquals(OptOutStatus.OPTED_IN, row.status)
        assertEquals(OptOutSource.API, row.source)
        assertEquals(null, row.keyword)
        val deleted = events().last()
        assertEquals("optout.deleted", deleted.event())
        assertEquals(JsonNull, deleted.data().getValue("keyword"))
        assertEquals("api", deleted.data().getValue("source").jsonPrimitive.content)
        assertEquals("only the STOP confirmation", listOf(KeywordConfirmationSender.OPTOUT_REFERENCE), queuedReferences())
    }

    @Test
    fun `PUT opts out without texting the person, once`() = runTest {
        assertTrue(app.optOuts.optOutViaApi(phone))
        assertFalse("already opted out: nothing changes", app.optOuts.optOutViaApi(phone))
        assertTrue(app.optOuts.isOptedOut(phone))

        val row = app.optOutDao.get(phone)!!
        assertEquals(OptOutStatus.OPTED_OUT, row.status)
        assertEquals(OptOutSource.API, row.source)
        assertEquals(null, row.keyword)
        val created = events().single()
        assertEquals("optout.created", created.event())
        assertEquals(JsonNull, created.data().getValue("keyword"))
        assertEquals("api", created.data().getValue("source").jsonPrimitive.content)
        assertTrue("no confirmation SMS", queuedReferences().isEmpty())

        // A STOP by SMS afterwards changes nothing either; START still works.
        inbound.handle(phone, "STOP", OptOutSource.SMS)
        assertEquals(1, events().size)
        inbound.handle(phone, "START", OptOutSource.SMS)
        assertEquals(listOf("optout.created", "optout.deleted"), events().map { it.event() })
        assertEquals(listOf(KeywordConfirmationSender.OPTIN_REFERENCE), queuedReferences())
    }

    @Test
    fun `other messages and alphanumeric senders are ignored`() = runTest {
        inbound.handle(phone, "Hello, please stop", OptOutSource.SMS)
        inbound.handle("ORANGE", "STOP", OptOutSource.SMS)
        inbound.handle(null, "STOP", OptOutSource.SMS)
        assertTrue(app.optOutDao.all.isEmpty())
        assertTrue(events().isEmpty())
    }

    @Test
    fun `opt-out events follow the webhook settings`() = runTest {
        app.settings = app.settings.copy(webhookOptOutEvents = false)
        inbound.handle(phone, "STOP", OptOutSource.SMS)
        assertTrue(events().isEmpty())
        assertTrue("the opt-out itself is stored", app.optOuts.isOptedOut(phone))
    }
}
