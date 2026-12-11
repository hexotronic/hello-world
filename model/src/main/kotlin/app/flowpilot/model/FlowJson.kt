package app.flowpilot.model

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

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
    fun decode(text: String, migrator: FlowMigrator = FlowMigrator()): FlowDocument = decode(parse(text), migrator)

    private fun parse(text: String): JsonObject {
        if (!text.trimStart().startsWith("{")) {
            // Automate's .flo files are binary; say so instead of a parser message
            throw FlowFormatException("Not a FlowPilot file (flows of other apps, like Automate's .flo files, use another format)")
        }
        val element = try {
            json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            throw FlowFormatException("Invalid JSON: ${e.message}", e)
        }
        return element as? JsonObject ?: throw FlowFormatException("Flow document must be a JSON object")
    }

    /** A flow file or a backup, told apart by its `format`. */
    fun decodeFile(text: String, migrator: FlowMigrator = FlowMigrator()): FlowFile {
        val root = parse(text)
        val format = (root["format"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (format != FlowBackup.FORMAT) return FlowFile.Single(decode(root, migrator))
        val backup = try {
            json.decodeFromJsonElement<FlowBackup>(root)
        } catch (e: SerializationException) {
            throw FlowFormatException("Invalid backup: ${e.message}", e)
        } catch (e: IllegalArgumentException) {
            throw FlowFormatException("Invalid backup: ${e.message}", e)
        }
        if (backup.version > FlowBackup.VERSION) {
            throw FlowFormatException("Backup version ${backup.version} is newer than this app supports (${FlowBackup.VERSION}). Update the app.")
        }
        val flows = ArrayList<Flow>()
        val failures = ArrayList<String>()
        backup.flows.forEachIndexed { i, element ->
            try {
                flows += decode(element, migrator).flow
            } catch (e: FlowFormatException) {
                val title = (element["flow"] as? JsonObject)?.get("title")?.let { (it as? JsonPrimitive)?.content }
                failures += "${title ?: "Flow ${i + 1}"}: ${e.message}"
            }
        }
        return FlowFile.Backup(flows, failures)
    }

    fun encodeBackup(backup: FlowBackup, pretty: Boolean = true): String =
        (if (pretty) prettyJson else json).encodeToString(FlowBackup.serializer(), backup)

    /** [document] as a JSON object, for [FlowBackup.flows]. */
    fun toJsonObject(document: FlowDocument): JsonObject = json.encodeToJsonElement(document).jsonObject

    /** [text] as a JSON object without any checks; null if it isn't one. */
    fun rawObject(text: String): JsonObject? = try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    }

    private fun decode(root: JsonObject, migrator: FlowMigrator): FlowDocument {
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
