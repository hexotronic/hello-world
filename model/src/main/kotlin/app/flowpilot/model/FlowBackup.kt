package app.flowpilot.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * A backup of all flows (Settings → Back up flows). Each flow keeps its own schema version, so a
 * backup from an older app version migrates flow by flow and one broken flow doesn't spoil the rest.
 */
@Serializable
data class FlowBackup(
    val format: String = FORMAT,
    val version: Int = VERSION,
    val createdBy: String? = null,
    @Serializable(with = InstantSerializer::class)
    val createdAt: java.time.Instant? = null,
    val flows: List<JsonObject> = emptyList(),
) {
    companion object {
        const val FORMAT = "flowpilot.backup"
        const val VERSION = 1
    }
}

/** What a file held: one flow, or a backup with the flows that could be read and the reasons for the rest. */
sealed interface FlowFile {
    data class Single(val document: FlowDocument) : FlowFile
    data class Backup(val flows: List<Flow>, val failures: List<String>) : FlowFile
}
