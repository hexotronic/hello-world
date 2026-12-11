package app.flowpilot.data

import app.flowpilot.model.Block
import app.flowpilot.model.FlowFormatException
import app.flowpilot.model.FlowJson
import app.flowpilot.model.FlowValidator
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant

/** Phase 6: flow files, import, backup and restore. */
class FlowTransferTest {
    private val clock = Instant.parse("2026-12-11T10:00:00Z")
    private var ids = 0
    private val dao = FakeFlowDao()
    private val repo = FlowRepository(dao, now = { clock }, newId = { "id-${++ids}" })
    private val transfer = FlowTransfer(repo, "FlowPilot 0.12.0", now = { clock })

    private fun flowWithLog(title: String) = repo.newFlow(title).let { flow ->
        flow.copy(
            blocks = flow.blocks + Block(id = 2, type = "general.log_append", x = 0.0, y = 120.0),
            nextBlockNumber = 3,
        )
    }

    @Test
    fun `a shared flow imports as an equal flow`() = runTest {
        val flow = repo.save(flowWithLog("Morning"))
        val text = transfer.exportText(flow)
        assertTrue(text.contains("\"exportedBy\": \"FlowPilot 0.12.0\""))
        repo.delete(flow.id)

        val imported = transfer.import(text).flows.single()
        assertEquals(flow.id, imported.id) // free again, so kept
        assertEquals(flow.blocks, imported.blocks)
        assertEquals("Morning", imported.title)
    }

    @Test
    fun `importing a flow that is already there adds a copy with a new id`() = runTest {
        val flow = repo.save(flowWithLog("Morning"))
        val imported = transfer.import(transfer.exportText(flow)).flows.single()
        assertNotEquals(flow.id, imported.id)
        assertEquals(2, repo.all().size)
    }

    @Test
    fun `backup and restore keep ids, replace changed flows and keep the others`() = runTest {
        val a = repo.save(flowWithLog("A"))
        val b = repo.save(flowWithLog("B"))
        val backup = transfer.backupText()
        assertTrue(backup.contains("\"format\": \"flowpilot.backup\""))

        repo.save(a.copy(title = "A changed"))
        repo.delete(b.id)
        val c = repo.save(flowWithLog("C"))

        val result = transfer.restore(backup)
        assertEquals(listOf("A", "B"), result.flows.map { it.title })
        assertEquals(emptyList<String>(), result.failures)
        val titles = repo.all().map { (it as LoadedFlow.Ok).flow.title }
        assertEquals(listOf("A", "B", "C"), titles)
        assertEquals(c.id, (repo.all().last() as LoadedFlow.Ok).flow.id)
    }

    @Test
    fun `a backup with one broken flow restores the rest and names the broken one`() = runTest {
        repo.save(flowWithLog("Good"))
        val backup = transfer.backupText()
        val broken = backup.replace("\"flows\": [", "\"flows\": [\n{\"format\": \"flowpilot.flow\", \"schemaVersion\": 999, \"flow\": {\"id\": \"x\", \"title\": \"Future\"}},")
        val result = transfer.restore(broken)
        assertEquals(listOf("Good"), result.flows.map { it.title })
        assertEquals(1, result.failures.size)
        assertTrue(result.failures.single().startsWith("Future: "))
    }

    @Test
    fun `files of other apps and broken files are refused with a clear message`() = runTest {
        val binary = assertThrows<FlowFormatException> { transfer.import("\u0000\u0001AUTOMATE") }
        assertTrue(binary.message!!.contains("other apps"))
        assertThrows<FlowFormatException> { transfer.import("{\"format\": \"something\"}") }
        assertThrows<FlowFormatException> { transfer.import("{ not json") }
        assertEquals(0, repo.all().size)
    }

    @Test
    fun `restore of a single flow file works too`() = runTest {
        val flow = repo.save(flowWithLog("Solo"))
        val text = transfer.exportText(flow)
        repo.save(flow.copy(title = "Renamed"))
        transfer.restore(text)
        assertEquals("Solo", (repo.load(flow.id) as LoadedFlow.Ok).flow.title)
    }

    @Test
    fun `file names avoid characters file systems reject`() {
        assertEquals("Wi_Fi _ home_.flow.json", FlowTransfer.fileName("Wi/Fi : home?"))
        assertEquals("flow.flow.json", FlowTransfer.fileName("   "))
        assertEquals("FlowPilot backup 2026-12-11.json", FlowTransfer.backupFileName(clock))
    }

    @Test
    fun `the backup format parses back`() = runTest {
        repo.save(flowWithLog("A"))
        val file = FlowJson.decodeFile(transfer.backupText())
        assertTrue(file is app.flowpilot.model.FlowFile.Backup)
        assertEquals(FlowValidator.FLOW_BEGINNING_TYPE, (file as app.flowpilot.model.FlowFile.Backup).flows.single().blocks.first().type)
    }
}
