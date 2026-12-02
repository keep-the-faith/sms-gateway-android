package pro.ktf.smsgateway.prototype

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.time.Instant

/** In-memory log of prototype events, shown on screen and served by `GET /proto/events`. */
class EventLog(private val capacity: Int = 200) {
    private val _entries = MutableStateFlow<List<EventEntry>>(emptyList())
    val entries: StateFlow<List<EventEntry>> = _entries

    fun add(type: String, message: String) {
        Log.i(TAG, "$type: $message")
        val entry = EventEntry(Instant.now().toString(), type, message)
        _entries.update { (listOf(entry) + it).take(capacity) }
    }

    private companion object {
        const val TAG = "GatewayProto"
    }
}

/** `+33612345678` → `+336••••5678`. Numbers are never shown in full on screen or in logs. */
fun maskPhone(phone: String?): String {
    if (phone.isNullOrEmpty()) return "?"
    if (phone.length <= 8) return phone.take(2) + "••••"
    return phone.take(4) + "••••" + phone.takeLast(4)
}
