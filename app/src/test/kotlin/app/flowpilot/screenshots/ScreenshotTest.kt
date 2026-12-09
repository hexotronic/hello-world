package app.flowpilot.screenshots

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createComposeRule
import app.flowpilot.data.FlowSummary
import app.flowpilot.editor.BlockEditorDialog
import app.flowpilot.editor.BlockPickerDialog
import app.flowpilot.editor.FlowEditorActions
import app.flowpilot.editor.FlowEditorController
import app.flowpilot.editor.FlowEditorScreen
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import app.flowpilot.ui.detail.DetailContent
import app.flowpilot.ui.detail.FlowDetailScreen
import app.flowpilot.ui.detail.FlowDetailState
import app.flowpilot.ui.list.FlowListItem
import app.flowpilot.ui.list.FlowListScreen
import app.flowpilot.ui.list.FlowListState
import app.flowpilot.ui.list.FlowSort
import app.flowpilot.ui.theme.FlowPilotTheme
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/**
 * Renders the main screens with sample data (light and dark) so the UI can be reviewed without a
 * device. Images: app/build/outputs/roborazzi/.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val registry = BlockRegistry.core()
    private val out = "build/outputs/roborazzi"

    private fun shot(name: String, dark: Boolean = false, dialog: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent { FlowPilotTheme(darkTheme = dark, dynamicColor = false) { content() } }
        compose.waitForIdle()
        if (dialog) captureScreenRoboImage("$out/$name.png") else compose.onRoot().captureRoboImage("$out/$name.png")
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onRoot() =
        onNode(androidx.compose.ui.test.isRoot())

    private val demo = Flow(
        id = "demo",
        title = "Count to three",
        description = "Logs a counter three times with a short delay.",
        blocks = listOf(
            Block(1, "flow.flow_beginning", x = 48.0, y = 24.0, exits = mapOf(Port.GO to 2)),
            Block(2, "general.variable_set", x = 48.0, y = 144.0, outputs = mapOf("variable" to "items"),
                params = mapOf("value" to ParamValue.Expr("[1, 2, 3]")), exits = mapOf(Port.OK to 3)),
            Block(3, "general.for_each", x = 48.0, y = 264.0, outputs = mapOf("entryValue" to "n"),
                params = mapOf("container" to ParamValue.Expr("items")), exits = mapOf(Port.DO to 4, Port.OK to 6)),
            Block(4, "flow.log_append", x = 240.0, y = 264.0,
                params = mapOf("message" to ParamValue.Fixed.text("Count {n}")), exits = mapOf(Port.OK to 5)),
            Block(5, "date_time.delay", x = 240.0, y = 384.0,
                params = mapOf("duration" to ParamValue.Fixed.number(1)), exits = mapOf(Port.OK to 3)),
            Block(6, "general.expression_decision", x = 48.0, y = 504.0,
                params = mapOf("formula" to ParamValue.Expr("#items = 3")), exits = mapOf(Port.YES to 7)),
            Block(7, "flow.fiber_stop", x = 48.0, y = 624.0),
        ),
    )

    private val summaries = listOf(
        FlowSummary("demo", "Count to three", "Logs a counter three times with a short delay.", Instant.EPOCH, Instant.EPOCH),
        FlowSummary("b", "Battery saver", "Turns off sync when the battery is low", Instant.EPOCH, Instant.EPOCH),
        FlowSummary("c", "Untitled", "", Instant.EPOCH, Instant.EPOCH),
    )

    private val listState = FlowListState(
        loading = false,
        items = summaries.mapIndexed { i, s -> FlowListItem(s, if (i == 0) 1 else 0) },
        totalCount = 3,
        sort = FlowSort.TITLE,
    )

    private val detailState = FlowDetailState(
        content = DetailContent.Ready(demo),
        runningFibers = 1,
        log = listOf(
            "12-09 10:15:00.120 I 1@1: Flow beginning",
            "12-09 10:15:00.131 I 1@4: Count 1",
            "12-09 10:15:01.140 I 1@4: Count 2",
            "12-09 10:15:02.150 W 1@5: Delay took longer than expected",
            "12-09 10:15:02.151 F 1@7: Stopped by failure",
        ),
    )

    private object NoActions : FlowEditorActions {
        override fun undo() = Unit
        override fun redo() = Unit
        override fun addBlock(type: String, x: Double, y: Double): Int? = null
        override fun moveBlock(id: Int, x: Double, y: Double) = Unit
        override fun connect(from: Int, port: Port, to: Int) = Unit
        override fun disconnect(from: Int, port: Port) = Unit
        override fun updateBlock(block: Block) = Unit
        override fun deleteBlock(id: Int) = Unit
        override fun duplicateBlock(id: Int) = Unit
        override fun renameVariable(from: String, to: String) = Unit
        override fun setProperties(title: String, description: String) = Unit
        override fun setLocked(locked: Boolean) = Unit
    }

    @Test
    fun flowList() = shot("flow_list") { FlowListScreen(listState, {}, {}, {}, {}) }

    @Test
    fun flowListDark() = shot("flow_list_dark", dark = true) { FlowListScreen(listState, {}, {}, {}, {}) }

    @Test
    fun flowDetail() = shot("flow_detail") {
        FlowDetailScreen(detailState, SnackbarHostState(), {}, {}, {}, {}, {}, { _, _ -> }, {}, {})
    }

    @Test
    fun flowEditor() = shot("flow_editor") {
        FlowEditorScreen(FlowEditorController(demo, registry).state.value, registry, NoActions, onBack = {})
    }

    @Test
    fun flowEditorDark() = shot("flow_editor_dark", dark = true) {
        FlowEditorScreen(FlowEditorController(demo, registry).state.value, registry, NoActions, onBack = {})
    }

    @Test
    fun flowDetailDark() = shot("flow_detail_dark", dark = true) {
        FlowDetailScreen(detailState, SnackbarHostState(), {}, {}, {}, {}, {}, { _, _ -> }, {}, {})
    }

    @Test
    fun blockPickerDark() = shot("block_picker_dark", dark = true, dialog = true) {
        BlockPickerDialog(registry, onPick = {}, onDismiss = {})
    }

    @Test
    fun blockEditorDark() = shot("block_editor_dark", dark = true, dialog = true) {
        val block = demo.block(3)!!
        BlockEditorDialog(block, registry[block.type], listOf("items", "n"), emptyList(), false, {}, {})
    }

    @Test
    fun flowEditorHighlighted() = shot("flow_editor_dark_error", dark = true) {
        val broken = demo.copy(blocks = demo.blocks.map { if (it.id == 6) it.copy(params = mapOf("formula" to ParamValue.Expr("#items ="))) else it })
        FlowEditorScreen(FlowEditorController(broken, registry).state.value, registry, NoActions, onBack = {})
    }

    @Test
    fun blockPicker() = shot("block_picker", dialog = true) {
        BlockPickerDialog(registry, onPick = {}, onDismiss = {})
    }

    @Test
    fun blockEditor() = shot("block_editor", dialog = true) {
        val block = demo.block(3)!!
        BlockEditorDialog(
            block = block,
            definition = registry[block.type],
            variables = listOf("items", "n"),
            issues = emptyList(),
            readOnly = false,
            onSave = {},
            onDismiss = {},
        )
    }

    @Test
    fun delayEditor() = shot("block_editor_delay", dialog = true) {
        val block = demo.block(5)!!
        BlockEditorDialog(block, registry[block.type], listOf("items", "n"), emptyList(), false, {}, {})
    }
}
