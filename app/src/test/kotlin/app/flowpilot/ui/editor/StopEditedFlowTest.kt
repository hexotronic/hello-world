package app.flowpilot.ui.editor

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.flowpilot.data.FlowDao
import app.flowpilot.data.FlowEntity
import app.flowpilot.data.FlowRepository
import app.flowpilot.data.FlowSummaryRow
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.FlowEngine
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import app.flowpilot.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A running flow stops when it is changed in the editor, but not when blocks are only moved. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class StopEditedFlowTest {
    private object Dao : FlowDao {
        val rows = mutableMapOf<String, FlowEntity>()
        override fun observeSummaries() = emptyFlow<List<FlowSummaryRow>>()
        override suspend fun get(id: String) = rows[id]
        override fun observe(id: String) = emptyFlow<FlowEntity?>()
        override suspend fun upsert(entity: FlowEntity) { rows[entity.id] = entity }
        override suspend fun delete(id: String) { rows.remove(id) }
        override suspend fun all() = rows.values.toList()
        override suspend fun count() = rows.size
    }

    private val delay = Block(2, "date_time.delay", x = 48.0, y = 144.0, params = mapOf("duration" to ParamValue.Fixed.number(100_000)))
    private val flow = Flow(
        id = "f", title = "Runs",
        blocks = listOf(Block(1, "flow.flow_beginning", x = 48.0, y = 24.0, exits = mapOf(Port.GO to 2)), delay),
    )

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `changing a block stops the running flow, moving one does not`() {
        val dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        runTest(dispatcher) {
            val scope = CoroutineScope(SupervisorJob() + dispatcher)
            val registry = BlockRegistry.core()
            val engine = FlowEngine(registry, scope, dispatcher)
            val repository = FlowRepository(Dao)
            repository.save(flow)
            engine.start(flow)
            val viewModel = FlowEditorViewModel(
                "f", repository, registry, scope, AppSettings(ApplicationProvider.getApplicationContext<Context>()), engine,
                app.flowpilot.assistant.AssistantSettings(ApplicationProvider.getApplicationContext()),
                app.flowpilot.assistant.VoiceSettings(ApplicationProvider.getApplicationContext()),
            )
            advanceTimeBy(1_000)
            assertTrue(engine.isRunning("f"))

            viewModel.moveBlock(2, 240.0, 144.0)
            advanceTimeBy(2_000)
            assertTrue(engine.isRunning("f"))

            viewModel.updateBlock(delay.copy(x = 240.0, params = mapOf("duration" to ParamValue.Fixed.number(5))))
            advanceTimeBy(2_000)
            assertFalse(engine.isRunning("f"))
            scope.cancel()
        }
    }
}
