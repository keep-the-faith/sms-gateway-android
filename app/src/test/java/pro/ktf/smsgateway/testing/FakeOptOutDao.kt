package pro.ktf.smsgateway.testing

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import pro.ktf.smsgateway.data.db.OptOutDao
import pro.ktf.smsgateway.data.db.OptOutEntity
import pro.ktf.smsgateway.data.db.OptOutStatus

/** In-memory OptOutDao with the same semantics as the Room queries. */
class FakeOptOutDao : OptOutDao {
    private val rows = MutableStateFlow<Map<String, OptOutEntity>>(emptyMap())

    val all: Collection<OptOutEntity> get() = rows.value.values

    override suspend fun get(phone: String): OptOutEntity? = rows.value[phone]

    override suspend fun upsert(entity: OptOutEntity) = rows.update { it + (entity.phone to entity) }

    override fun observeOptedOutCount(): Flow<Int> = rows.map { map -> map.values.count { it.status == OptOutStatus.OPTED_OUT } }

    override suspend fun optedOutPage(afterUpdatedAt: Long, afterPhone: String, limit: Int): List<OptOutEntity> =
        page(afterUpdatedAt, afterPhone, limit) { it.status == OptOutStatus.OPTED_OUT }

    override suspend fun changesPage(since: Long, afterUpdatedAt: Long, afterPhone: String, limit: Int): List<OptOutEntity> =
        page(afterUpdatedAt, afterPhone, limit) { it.updatedAt > since }

    override suspend fun all(): List<OptOutEntity> = rows.value.values.sortedWith(compareBy<OptOutEntity> { it.updatedAt }.thenBy { it.phone })

    override suspend fun deleteOptedInBefore(before: Long): Int {
        val old = rows.value.values.filter { it.status == OptOutStatus.OPTED_IN && it.updatedAt < before }
        rows.update { map -> map - old.map { it.phone }.toSet() }
        return old.size
    }

    private fun page(afterUpdatedAt: Long, afterPhone: String, limit: Int, filter: (OptOutEntity) -> Boolean) =
        rows.value.values
            .filter(filter)
            .filter { it.updatedAt > afterUpdatedAt || (it.updatedAt == afterUpdatedAt && it.phone > afterPhone) }
            .sortedWith(compareBy<OptOutEntity> { it.updatedAt }.thenBy { it.phone })
            .take(limit)
}
