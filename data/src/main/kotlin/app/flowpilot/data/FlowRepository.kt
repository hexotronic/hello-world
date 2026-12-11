package app.flowpilot.data

import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.FlowDocument
import app.flowpilot.model.FlowFormatException
import app.flowpilot.model.FlowJson
import app.flowpilot.model.FlowValidator
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow as CoFlow

/** Entry of the flow list. */
data class FlowSummary(
    val id: String,
    val title: String,
    val description: String,
    val createdAt: Instant,
    val modifiedAt: Instant,
)

/** Result of loading a stored flow; a document that cannot be read is reported, not dropped. */
sealed interface LoadedFlow {
    data class Ok(val flow: Flow) : LoadedFlow
    data class Broken(val id: String, val message: String) : LoadedFlow
}

/**
 * Stores flows as JSON documents. All writes go through [save], which keeps the list columns in
 * sync with the document and stamps the modification time.
 */
class FlowRepository(
    private val dao: FlowDao,
    private val now: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    fun observeSummaries(): CoFlow<List<FlowSummary>> = dao.observeSummaries().map { rows ->
        rows.map { FlowSummary(it.id, it.title, it.description, Instant.ofEpochMilli(it.createdAt), Instant.ofEpochMilli(it.modifiedAt)) }
    }

    fun observe(id: String): CoFlow<LoadedFlow?> = dao.observe(id).map { it?.let(::decode) }

    suspend fun load(id: String): LoadedFlow? = dao.get(id)?.let(::decode)

    /**
     * Saves [flow]; returns the stored version. [touch] = false keeps the modification time (only
     * the editor's zoom and position changed).
     */
    suspend fun save(flow: Flow, touch: Boolean = true): Flow {
        val time = now()
        val modified = if (touch) time else flow.modifiedAt ?: time
        val stored = flow.copy(createdAt = flow.createdAt ?: time, modifiedAt = modified)
        val existing = dao.get(flow.id)
        dao.upsert(
            FlowEntity(
                id = stored.id,
                title = stored.title,
                description = stored.description,
                json = FlowJson.encode(FlowDocument(flow = stored), pretty = false),
                schemaVersion = FlowDocument(flow = stored).schemaVersion,
                sortOrder = existing?.sortOrder ?: 0,
                createdAt = stored.createdAt!!.toEpochMilli(),
                modifiedAt = modified.toEpochMilli(),
            ),
        )
        return stored
    }

    /** Creates an empty flow containing only a Flow beginning block, as Automate does. */
    suspend fun create(title: String = UNTITLED): Flow = save(newFlow(title))

    fun newFlow(title: String = UNTITLED): Flow = Flow(
        id = newId(),
        title = title,
        blocks = listOf(Block(id = 1, type = FlowValidator.FLOW_BEGINNING_TYPE, x = 0.0, y = 0.0)),
        nextBlockNumber = 2,
    )

    /** Copies a flow under a new id; the title gets a " (copy)" suffix. */
    suspend fun duplicate(id: String): Flow? {
        val original = (load(id) as? LoadedFlow.Ok)?.flow ?: return null
        return save(original.copy(id = newId(), title = "${original.title} (copy)", createdAt = null))
    }

    suspend fun delete(id: String) = dao.delete(id)

    /** Every stored flow, readable or not, sorted by title. */
    suspend fun all(): List<LoadedFlow> = dao.all().map(::decode)

    /** The raw document of a flow that can't be read, so a backup keeps it as it is. */
    suspend fun rawJson(id: String): String? = dao.get(id)?.json

    suspend fun exists(id: String): Boolean = dao.get(id) != null

    /** A fresh id, for imported flows whose id is taken. */
    fun freshId(): String = newId()

    private fun decode(entity: FlowEntity): LoadedFlow = try {
        LoadedFlow.Ok(FlowJson.decode(entity.json).flow)
    } catch (e: FlowFormatException) {
        LoadedFlow.Broken(entity.id, e.message ?: "Unreadable flow")
    }

    companion object {
        const val UNTITLED = "Untitled"
    }
}
