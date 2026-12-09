package app.flowpilot.model

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File
import java.time.Instant

class FlowJsonTest {
    private val examples = File(System.getProperty("flowpilot.examples") ?: "../docs/examples")

    private fun example(name: String) = File(examples, name).readText()

    @Test
    fun `driving notifier example decodes`() {
        val doc = FlowJson.decode(example("driving_notifier.flow.json"))
        val flow = doc.flow
        assertEquals(1, doc.schemaVersion)
        assertEquals(14, flow.nextBlockNumber)
        val decision = flow.block(10)!!
        assertEquals("general.expression_decision", decision.type)
        assertEquals(ParamValue.Expr("valActivity = 1"), decision.params["formula"])
        assertEquals(mapOf(Port.YES to 4, Port.NO to 13), decision.exits)
        assertEquals("valActivity", flow.block(6)!!.outputVariable("currentActivity"))
        assertEquals(ParamValue.Fixed(JsonPrimitive(120)), flow.block(6)!!.params["detectionInterval"])
        assertTrue(FlowValidator.validate(flow).none { it.severity == FlowIssue.Severity.ERROR })
    }

    @Test
    fun `settings finder example decodes`() {
        val flow = FlowJson.decode(example("settings_finder.flow.json")).flow
        val forEach = flow.block(13)!!
        assertEquals(mapOf(Port.DO to 11), forEach.exits)
        assertEquals(mapOf(Port.NEW to 15, Port.OK to 13), flow.block(11)!!.exits)
        assertEquals(mapOf(Port.OK to 17, Port.FAIL to 21), flow.block(20)!!.exits)
        assertEquals(
            ParamValue.Fixed(JsonPrimitive("content://settings/{categoryName}")),
            flow.block(15)!!.params["contentUri"],
        )
        assertTrue(FlowValidator.validate(flow).isEmpty())
    }

    @Test
    fun `round trip keeps every field`() {
        for (name in listOf("driving_notifier.flow.json", "settings_finder.flow.json")) {
            val first = FlowJson.decode(example(name))
            val second = FlowJson.decode(FlowJson.encode(first))
            assertEquals(first, second, name)
        }
    }

    @Test
    fun `fixed values of all json kinds survive round trip`() {
        val block = Block(
            id = 1,
            type = "flow.flow_beginning",
            params = mapOf(
                "a" to ParamValue.Fixed.text("x"),
                "b" to ParamValue.Fixed.number(2.5),
                "c" to ParamValue.Fixed.bool(true),
                "d" to ParamValue.Fixed.NULL,
                "e" to ParamValue.Fixed(JsonArray(listOf(JsonPrimitive(1), JsonNull))),
            ),
        )
        val doc = FlowDocument(
            flow = Flow(
                id = "00000000-0000-4000-8000-000000000001",
                title = "t",
                createdAt = Instant.parse("2026-12-09T20:00:00Z"),
                blocks = listOf(block),
            ),
        )
        val text = FlowJson.encode(doc, pretty = false)
        assertTrue(text.contains("\"d\":{\"value\":null}"), text)
        assertEquals(doc, FlowJson.decode(text))
        assertEquals(2, doc.flow.nextBlockNumber)
    }

    @Test
    fun `rejects foreign or broken documents`() {
        assertThrows<FlowFormatException> { FlowJson.decode("[]") }
        assertThrows<FlowFormatException> { FlowJson.decode("{not json") }
        assertThrows<FlowFormatException> {
            FlowJson.decode("""{"format":"other","schemaVersion":1,"flow":{"id":"x","title":"t"}}""")
        }
        assertThrows<FlowFormatException> {
            FlowJson.decode("""{"format":"flowpilot.flow","schemaVersion":1,"flow":{"id":"x","title":"t","bogus":1}}""")
        }
        assertThrows<FlowFormatException> {
            FlowJson.decode(
                """{"format":"flowpilot.flow","schemaVersion":1,"flow":{"id":"x","title":"t",
                   "blocks":[{"id":1,"type":"a.b","params":{"p":{"expr":"1","value":2}}}]}}""",
            )
        }
        val newer = assertThrows<FlowFormatException> {
            FlowJson.decode("""{"format":"flowpilot.flow","schemaVersion":99,"flow":{"id":"x","title":"t"}}""")
        }
        assertTrue(newer.message!!.contains("99"))
    }
}
