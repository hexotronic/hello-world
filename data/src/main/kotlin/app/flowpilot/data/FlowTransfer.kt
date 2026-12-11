package app.flowpilot.data

import app.flowpilot.model.Flow
import app.flowpilot.model.FlowBackup
import app.flowpilot.model.FlowDocument
import app.flowpilot.model.FlowFile
import app.flowpilot.model.FlowFormatException
import app.flowpilot.model.FlowJson
import java.time.Instant

/** Flows read from a file: the stored copies, and what couldn't be read. */
data class TransferResult(val flows: List<Flow>, val failures: List<String> = emptyList())

/**
 * Sharing, exporting and importing single flows, and backups of all flows (Phase 6, RESEARCH §20).
 * Files are the readable JSON of [FlowDocument] / [FlowBackup].
 */
class FlowTransfer(
    private val repository: FlowRepository,
    private val createdBy: String,
    private val now: () -> Instant = Instant::now,
) {
    /** The file text of one flow. */
    fun exportText(flow: Flow): String = FlowJson.encode(FlowDocument(exportedBy = createdBy, flow = flow))

    /**
     * Adds the flows of a flow file or a backup as flows of their own: a flow keeps its id (so
     * Flow start blocks of a backup still find each other) unless a stored flow has it already.
     * Imported flows don't start.
     */
    suspend fun import(text: String): TransferResult {
        val (flows, failures) = read(text)
        val stored = flows.map { flow ->
            val id = if (repository.exists(flow.id)) repository.freshId() else flow.id
            repository.save(flow.copy(id = id, createdAt = null))
        }
        return TransferResult(stored, failures)
    }

    /** The backup text of every stored flow; unreadable flows go in as they are stored. */
    suspend fun backupText(): String {
        val flows = repository.all().mapNotNull { loaded ->
            when (loaded) {
                is LoadedFlow.Ok -> FlowJson.toJsonObject(FlowDocument(flow = loaded.flow))
                is LoadedFlow.Broken -> repository.rawJson(loaded.id)?.let(FlowJson::rawObject)
            }
        }
        return FlowJson.encodeBackup(FlowBackup(createdBy = createdBy, createdAt = now(), flows = flows))
    }

    /**
     * Restores a backup (or a single flow file): flows with the id of a stored flow replace it,
     * the others are added. Flows that aren't in the backup stay.
     */
    suspend fun restore(text: String): TransferResult {
        val (flows, failures) = read(text)
        val stored = flows.map { flow -> repository.save(flow) }
        return TransferResult(stored, failures)
    }

    private fun read(text: String): Pair<List<Flow>, List<String>> = when (val file = FlowJson.decodeFile(text)) {
        is FlowFile.Single -> listOf(file.document.flow) to emptyList()
        is FlowFile.Backup -> {
            if (file.flows.isEmpty() && file.failures.isNotEmpty()) throw FlowFormatException(file.failures.first())
            file.flows to file.failures
        }
    }

    companion object {
        const val EXTENSION = ".flow.json"
        const val MIME = "application/json"

        /** A file name from a title: characters file systems reject become "_". */
        fun fileName(title: String, extension: String = EXTENSION): String {
            val base = title.trim().replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").take(80).ifBlank { "flow" }
            return base + extension
        }

        fun backupFileName(at: Instant): String =
            "FlowPilot backup " + at.toString().take(10) + ".json"
    }
}
