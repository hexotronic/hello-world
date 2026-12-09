package app.flowpilot.ui.list

import app.flowpilot.data.FlowSummary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant

class ArrangeFlowsTest {
    private fun s(id: String, title: String, created: Long, modified: Long, description: String = "") =
        FlowSummary(id, title, description, Instant.ofEpochSecond(created), Instant.ofEpochSecond(modified))

    private val flows = listOf(
        s("a", "beta", created = 1, modified = 30),
        s("b", "Alpha", created = 3, modified = 10, description = "wifi toggle"),
        s("c", "gamma", created = 2, modified = 20),
    )

    @Test
    fun `sort by title ignores case`() {
        assertEquals(listOf("b", "a", "c"), arrangeFlows(flows, emptyMap(), "", FlowSort.TITLE).map { it.summary.id })
    }

    @Test
    fun `sort by modified and created newest first`() {
        assertEquals(listOf("a", "c", "b"), arrangeFlows(flows, emptyMap(), "", FlowSort.MODIFIED).map { it.summary.id })
        assertEquals(listOf("b", "c", "a"), arrangeFlows(flows, emptyMap(), "", FlowSort.CREATED).map { it.summary.id })
    }

    @Test
    fun `search matches title and description`() {
        assertEquals(listOf("b"), arrangeFlows(flows, emptyMap(), "WIFI", FlowSort.TITLE).map { it.summary.id })
        assertEquals(listOf("c"), arrangeFlows(flows, emptyMap(), " gam ", FlowSort.TITLE).map { it.summary.id })
    }

    @Test
    fun `running fibers are attached`() {
        val items = arrangeFlows(flows, mapOf("c" to 2), "", FlowSort.TITLE)
        assertEquals(2, items.single { it.summary.id == "c" }.runningFibers)
        assertEquals(0, items.single { it.summary.id == "a" }.runningFibers)
    }
}
