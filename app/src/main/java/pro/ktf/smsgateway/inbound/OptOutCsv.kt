package pro.ktf.smsgateway.inbound

import pro.ktf.smsgateway.data.db.OptOutEntity
import java.time.Instant

/** CSV export of the opt-out table (settings screen): RFC 4180, UTF-8, one line per number. */
object OptOutCsv {
    const val HEADER = "phone,status,keyword,source,updated_at"

    fun build(rows: List<OptOutEntity>): String = buildString {
        append(HEADER).append("\r\n")
        rows.forEach { row ->
            listOf(row.phone, row.status, row.keyword.orEmpty(), row.source, Instant.ofEpochMilli(row.updatedAt).toString())
                .joinTo(this, ",") { escape(it) }
            append("\r\n")
        }
    }

    private fun escape(value: String): String =
        if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + value.replace("\"", "\"\"") + "\"" else value
}
