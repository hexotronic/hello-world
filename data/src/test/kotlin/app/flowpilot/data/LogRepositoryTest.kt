package app.flowpilot.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** In-memory DAO with the semantics of the SQL queries. */
private class FakeLogDao : LogDao {
    val rows = MutableStateFlow<List<LogEntity>>(emptyList())
    private var nextId = 1L

    override suspend fun insert(rows: List<LogEntity>) {
        this.rows.value = this.rows.value + rows.map { it.copy(id = nextId++) }
    }

    override fun observe(flowId: String, limit: Int): Flow<List<LogEntity>> =
        rows.map { all -> all.filter { it.flowId == flowId }.takeLast(limit) }

    override suspend fun latest(flowId: String, limit: Int) = observe(flowId, limit).first()

    override suspend fun clear(flowId: String) {
        rows.value = rows.value.filter { it.flowId != flowId }
    }

    override suspend fun trim(flowId: String, keep: Int) {
        val keepIds = rows.value.filter { it.flowId == flowId }.takeLast(keep).map { it.id }.toSet()
        rows.value = rows.value.filter { it.flowId != flowId || it.id in keepIds }
    }

    override suspend fun count(flowId: String) = rows.value.count { it.flowId == flowId }
}

class LogRepositoryTest {
    private val dao = FakeLogDao()
    private val repo = LogRepository(dao, keepPerFlow = 3)

    private fun row(flow: String, i: Int) = LogEntity(flowId = flow, time = i.toLong(), level = "I", fiberId = 1, blockId = i, message = "m$i")

    @Test
    fun `append keeps the newest lines per flow`() = runTest {
        repo.append((1..5).map { row("a", it) } + row("b", 9))
        assertEquals(listOf("m3", "m4", "m5"), repo.latest("a").map { it.message })
        assertEquals(listOf("m9"), repo.observe("b").first().map { it.message })
        assertEquals('I', repo.latest("b").single().level)
    }

    @Test
    fun `clear removes only one flow`() = runTest {
        repo.append(listOf(row("a", 1), row("b", 2)))
        repo.clear("a")
        assertEquals(0, dao.count("a"))
        assertEquals(1, dao.count("b"))
    }
}
