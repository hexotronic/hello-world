package app.flowpilot.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class FlowMigratorTest {
    /** Fake migration chain 1 → 2 → 3 that renames "title" to "name" and then back. */
    private val toTwo = object : FlowMigration {
        override val fromVersion = 1
        override fun migrate(document: JsonObject): JsonObject {
            val flow = document.getValue("flow").jsonObject
            val newFlow = JsonObject(flow - "title" + ("name" to flow.getValue("title")))
            return JsonObject(document + ("schemaVersion" to JsonPrimitive(2)) + ("flow" to newFlow))
        }
    }
    private val toThree = object : FlowMigration {
        override val fromVersion = 2
        override fun migrate(document: JsonObject): JsonObject {
            val flow = document.getValue("flow").jsonObject
            val newFlow = JsonObject(flow - "name" + ("title" to flow.getValue("name")))
            return JsonObject(document + ("schemaVersion" to JsonPrimitive(3)) + ("flow" to newFlow))
        }
    }

    private fun doc(version: Int) = buildJsonObject {
        put("format", JsonPrimitive("flowpilot.flow"))
        put("schemaVersion", JsonPrimitive(version))
        put("flow", buildJsonObject { put("id", JsonPrimitive("x")); put("title", JsonPrimitive("T")) })
    }

    @Test
    fun `applies migrations in order`() {
        val migrator = FlowMigrator(listOf(toThree, toTwo), currentVersion = 3)
        val result = migrator.migrate(doc(1))
        assertEquals(3, result.getValue("schemaVersion").jsonPrimitive.int)
        assertEquals("T", result.getValue("flow").jsonObject.getValue("title").jsonPrimitive.content)
        // A version-2 document only runs the second step.
        val v2 = toTwo.migrate(doc(1))
        assertEquals(result, migrator.migrate(v2))
    }

    @Test
    fun `current version passes unchanged`() {
        assertEquals(doc(1), FlowMigrator().migrate(doc(1)))
    }

    @Test
    fun `missing step fails clearly`() {
        val migrator = FlowMigrator(listOf(toTwo), currentVersion = 3)
        val e = assertThrows<FlowFormatException> { migrator.migrate(doc(1)) }
        assertEquals("No migration from schema version 2 to 3", e.message)
    }

    @Test
    fun `step must bump the version`() {
        val broken = object : FlowMigration {
            override val fromVersion = 1
            override fun migrate(document: JsonObject) = document
        }
        assertThrows<FlowFormatException> { FlowMigrator(listOf(broken), currentVersion = 2).migrate(doc(1)) }
    }
}
