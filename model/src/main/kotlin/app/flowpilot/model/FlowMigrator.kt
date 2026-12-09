package app.flowpilot.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** One step that lifts a document from [fromVersion] to `fromVersion + 1`. */
interface FlowMigration {
    val fromVersion: Int
    fun migrate(document: JsonObject): JsonObject
}

class FlowFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Upgrades raw flow documents to [currentVersion] step by step before they are decoded.
 * Documents newer than [currentVersion] are rejected with a clear message instead of being
 * silently truncated.
 */
class FlowMigrator(
    migrations: List<FlowMigration> = BUILT_IN,
    val currentVersion: Int = CURRENT_SCHEMA_VERSION,
) {
    private val byFrom: Map<Int, FlowMigration> = migrations.associateBy { it.fromVersion }

    init {
        require(migrations.size == byFrom.size) { "Duplicate migration for the same source version" }
    }

    fun migrate(document: JsonObject): JsonObject {
        val format = (document["format"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (format != FlowDocument.FORMAT) {
            throw FlowFormatException("Not a FlowPilot flow (format='${format ?: "missing"}')")
        }
        val version = document["schemaVersion"]?.jsonPrimitive?.intOrNull
            ?: throw FlowFormatException("Missing or invalid schemaVersion")
        if (version > currentVersion) {
            throw FlowFormatException(
                "Flow uses schema version $version, this app supports up to $currentVersion. Update the app.",
            )
        }
        if (version < 1) throw FlowFormatException("Invalid schemaVersion $version")

        var current = document
        for (from in version until currentVersion) {
            val step = byFrom[from]
                ?: throw FlowFormatException("No migration from schema version $from to ${from + 1}")
            current = step.migrate(current)
            val reached = current["schemaVersion"]?.jsonPrimitive?.intOrNull
            if (reached != from + 1) {
                throw FlowFormatException("Migration from $from produced schemaVersion $reached instead of ${from + 1}")
            }
        }
        return current
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1

        /** Built-in migrations. Empty while only schema version 1 exists. */
        val BUILT_IN: List<FlowMigration> = emptyList()
    }
}
