package app.flowpilot.data

import app.flowpilot.model.Port
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/** In-memory DAO with the same ordering as the SQL query. */
internal class FakeFlowDao : FlowDao {
    val rows = MutableStateFlow<Map<String, FlowEntity>>(emptyMap())

    override fun observeSummaries(): Flow<List<FlowSummaryRow>> = rows.map { map ->
        map.values.sortedBy { it.title.lowercase() }.map { FlowSummaryRow(it.id, it.title, it.description, it.createdAt, it.modifiedAt) }
    }

    override suspend fun get(id: String) = rows.value[id]
    override fun observe(id: String): Flow<FlowEntity?> = rows.map { it[id] }
    override suspend fun upsert(entity: FlowEntity) { rows.value = rows.value + (entity.id to entity) }
    override suspend fun delete(id: String) { rows.value = rows.value - id }
    override suspend fun count() = rows.value.size
    override suspend fun all() = rows.value.values.sortedBy { it.title.lowercase() }
}

class FlowRepositoryTest {
    private var clock = Instant.parse("2026-12-09T20:00:00Z")
    private var ids = 0
    private val dao = FakeFlowDao()
    private val repo = FlowRepository(dao, now = { clock }, newId = { "id-${++ids}" })

    @Test
    fun `create stores a flow with a flow beginning`() = runTest {
        val flow = repo.create()
        assertEquals("Untitled", flow.title)
        assertEquals(listOf("flow.flow_beginning"), flow.blocks.map { it.type })
        assertEquals(2, flow.nextBlockNumber)
        assertEquals(clock, flow.createdAt)
        val loaded = repo.load(flow.id) as LoadedFlow.Ok
        assertEquals(flow, loaded.flow)
    }

    @Test
    fun `save updates list columns and keeps created time`() = runTest {
        val flow = repo.create("B")
        clock = clock.plusSeconds(60)
        val saved = repo.save(flow.copy(title = "A", description = "desc"))
        assertEquals(Instant.parse("2026-12-09T20:00:00Z"), saved.createdAt)
        assertEquals(clock, saved.modifiedAt)
        val summary = repo.observeSummaries().first().single()
        assertEquals("A", summary.title)
        assertEquals("desc", summary.description)
        assertEquals(clock, summary.modifiedAt)
    }

    @Test
    fun `saving only the view keeps the modified time`() = runTest {
        val flow = repo.create("B")
        clock = clock.plusSeconds(60)
        val saved = repo.save(flow.copy(editor = flow.editor.copy(zoom = 2.0, panX = 50.0, panY = 80.0)), touch = false)
        assertEquals(Instant.parse("2026-12-09T20:00:00Z"), saved.modifiedAt)
        assertEquals(Instant.parse("2026-12-09T20:00:00Z"), repo.observeSummaries().first().single().modifiedAt)
        val loaded = (repo.load(flow.id) as LoadedFlow.Ok).flow
        assertEquals(2.0, loaded.editor.zoom)
        assertEquals(50.0, loaded.editor.panX)
    }

    @Test
    fun `duplicate and delete`() = runTest {
        val flow = repo.create("Original")
        val withEdge = repo.save(flow.copy(blocks = flow.blocks.map { it.copy(exits = mapOf(Port.GO to 1)) }))
        val copy = repo.duplicate(withEdge.id)!!
        assertEquals("Original (copy)", copy.title)
        assertEquals(withEdge.blocks, copy.blocks)
        assertEquals(listOf("Original", "Original (copy)"), repo.observeSummaries().first().map { it.title })
        repo.delete(flow.id)
        assertNull(repo.load(flow.id))
        assertNull(repo.duplicate("missing"))
    }

    @Test
    fun `broken documents are reported`() = runTest {
        dao.upsert(FlowEntity("x", "Bad", "", "{oops", 1, 0, 0, 0))
        val loaded = repo.load("x")
        assertTrue(loaded is LoadedFlow.Broken)
    }
}
