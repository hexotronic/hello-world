package app.flowpilot.model

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/** Reading and writing of flow documents in the versioned JSON format. */
object FlowJson {
    private val json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = false
    }

    private val prettyJson = Json(json) {
        prettyPrint = true
        prettyPrintIndent = "  "
    }

    /** Parses [text], migrates it to the current schema version and decodes it. */
    fun decode(text: String, migrator: FlowMigrator = FlowMigrator()): FlowDocument {
        val element = try {
            json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            throw FlowFormatException("Invalid JSON: ${e.message}", e)
        }
        val root = element as? JsonObject ?: throw FlowFormatException("Flow document must be a JSON object")
        val migrated = migrator.migrate(root)
        return try {
            json.decodeFromJsonElement<FlowDocument>(migrated)
        } catch (e: SerializationException) {
            throw FlowFormatException("Invalid flow document: ${e.message}", e)
        } catch (e: IllegalArgumentException) {
            throw FlowFormatException("Invalid flow document: ${e.message}", e)
        }
    }

    fun encode(document: FlowDocument, pretty: Boolean = true): String =
        (if (pretty) prettyJson else json).encodeToString(FlowDocument.serializer(), document)
}
