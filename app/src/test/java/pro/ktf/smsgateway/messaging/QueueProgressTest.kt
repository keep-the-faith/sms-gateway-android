package pro.ktf.smsgateway.messaging

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueProgressTest {
    private var now = 0L
    private val tracker = QueueProgressTracker({ now })

    private fun status(id: String, state: String) = MessageStatus(id, null, "sms", "+33600000001", state, null, 1, 0, now)

    @Test
    fun `counts the batch, a delivery report does not count twice`() {
        tracker.onPending(3)
        assertEquals(QueueProgress(pending = 3), tracker.state.value)

        tracker.onPending(2)
        tracker.onStatusChange(status("a", MessageState.SENT))
        tracker.onPending(1)
        tracker.onStatusChange(status("b", MessageState.FAILED))
        tracker.onStatusChange(status("a", MessageState.DELIVERED))
        tracker.onStatusChange(status("a", MessageState.FAILED)) // negative delivery report after sent
        tracker.onStatusChange(status("c", MessageState.SENDING))

        val state = tracker.state.value
        assertEquals(QueueProgress(pending = 1, done = 2, failed = 1), state)
        assertEquals(3, state.total)
        assertEquals(2f / 3, state.fraction, 0.001f)
    }

    @Test
    fun `a new batch starts only after 60 s of empty queue`() {
        tracker.onPending(1)
        tracker.onStatusChange(status("a", MessageState.SENT))
        tracker.onPending(0)
        assertEquals("last batch stays visible", QueueProgress(pending = 0, done = 1), tracker.state.value)

        now += 59_000
        tracker.onPending(1)
        assertEquals("same batch", QueueProgress(pending = 1, done = 1), tracker.state.value)
        tracker.onStatusChange(status("b", MessageState.SENT))
        tracker.onPending(0)

        now += 60_000
        tracker.onPending(0) // still empty: the empty time keeps counting from the first 0
        tracker.onPending(2)
        assertEquals(QueueProgress(pending = 2), tracker.state.value)
        assertEquals(0f, QueueProgress().fraction)
    }
}
