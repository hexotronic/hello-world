package app.flowpilot.model

import kotlinx.serialization.Serializable

/** Root object of a stored or exported flow file. */
@Serializable
data class FlowDocument(
    val format: String = FORMAT,
    val schemaVersion: Int = FlowMigrator.CURRENT_SCHEMA_VERSION,
    val exportedBy: String? = null,
    val flow: Flow,
) {
    companion object {
        const val FORMAT = "flowpilot.flow"
    }
}
