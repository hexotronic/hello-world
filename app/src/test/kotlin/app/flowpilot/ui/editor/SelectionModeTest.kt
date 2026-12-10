package app.flowpilot.ui.editor

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import app.flowpilot.editor.BlockClipboard
import app.flowpilot.editor.FlowEditorActions
import app.flowpilot.editor.FlowEditorController
import app.flowpilot.editor.FlowEditorScreen
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.ParamValue
import app.flowpilot.model.Port
import app.flowpilot.ui.theme.FlowPilotTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The editor's selection mode (Automate video V10): long press, top bar, copy, paste, delete. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class SelectionModeTest {
    @get:Rule
    val compose = createComposeRule()

    private val registry = BlockRegistry.core()
    private val flow = Flow(
        id = "f",
        title = "Selection",
        blocks = listOf(
            Block(1, "flow.flow_beginning", x = 48.0, y = 24.0, exits = mapOf(Port.GO to 2)),
            Block(2, "flow.log_append", x = 48.0, y = 144.0,
                params = mapOf("message" to ParamValue.Fixed.text("Hello")), exits = mapOf(Port.OK to 3)),
            Block(3, "date_time.delay", x = 48.0, y = 264.0, params = mapOf("duration" to ParamValue.Fixed.number(1))),
        ),
    )
    private lateinit var controller: FlowEditorController

    /** The editor actions backed by a real controller, as the app's ViewModel does it. */
    private inner class Actions : FlowEditorActions {
        override fun undo() = controller.undo()
        override fun redo() = controller.redo()
        override fun addBlock(type: String, x: Double, y: Double) = controller.addBlock(type, x, y)
        override fun moveBlock(id: Int, x: Double, y: Double) = controller.moveBlock(id, x, y)
        override fun connect(from: Int, port: Port, to: Int) = controller.connect(from, port, to)
        override fun disconnect(from: Int, port: Port) = controller.disconnect(from, port)
        override fun retargetIncoming(target: Int, newTarget: Int?) = controller.retargetIncoming(target, newTarget)
        override fun updateBlock(block: Block) = controller.updateBlock(block)
        override fun deleteBlock(id: Int) = controller.deleteBlock(id)
        override fun duplicateBlock(id: Int) = controller.duplicateBlock(id)
        override fun deleteBlocks(ids: Set<Int>) = controller.deleteBlocks(ids)
        override fun pasteBlocks(blocks: List<Block>, x: Double, y: Double) = controller.pasteBlocks(blocks, x, y)
        override fun renameVariable(from: String, to: String) = controller.renameVariable(from, to)
        override fun setProperties(title: String, description: String) = controller.setProperties(title, description)
        override fun setLocked(locked: Boolean) = controller.setLocked(locked)
    }

    @Before
    fun setUp() {
        BlockClipboard.blocks = emptyList()
        controller = FlowEditorController(flow, registry)
        compose.setContent {
            FlowPilotTheme {
                val state by controller.state.collectAsState()
                FlowEditorScreen(state, registry, Actions(), onBack = {})
            }
        }
        compose.waitForIdle()
    }

    private fun block(id: Int) = compose.onNodeWithText(id.toString(), useUnmergedTree = true)

    @Test
    fun aLongPressStartsTheSelectionAndTapsAddOrRemoveBlocks() {
        block(2).performTouchInput { longClick() }
        compose.onNodeWithText("1 block").assertIsDisplayed()
        block(3).performClick()
        compose.onNodeWithText("2 blocks").assertIsDisplayed()
        compose.onNode(isRoot()).captureRoboImage("build/outputs/roborazzi/flow_editor_selection.png")
        block(2).performClick()
        compose.onNodeWithText("1 block").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear selection").performClick()
        compose.onNodeWithText("Selection").assertIsDisplayed()
    }

    @Test
    fun selectAllPicksEveryBlock() {
        block(1).performTouchInput { longClick() }
        compose.onNodeWithContentDescription("Select").performClick()
        compose.onNodeWithText("All").performClick()
        compose.onNodeWithText("3 blocks").assertIsDisplayed()
    }

    @Test
    fun copyThenPasteAddsTheBlocksWithTheirInnerConnection() {
        block(2).performTouchInput { longClick() }
        block(3).performClick()
        compose.onNodeWithContentDescription("Copy").performClick()
        compose.onNodeWithText("Copied 2 blocks").assertIsDisplayed()
        assertEquals(listOf(2, 3), BlockClipboard.blocks.map { it.id })
        // copying leaves the selection mode
        compose.onNodeWithText("Selection").assertIsDisplayed()

        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Paste").performClick()
        val blocks = controller.state.value.flow.blocks
        assertEquals(listOf(1, 2, 3, 4, 5), blocks.map { it.id })
        assertEquals(mapOf(Port.OK to 5), blocks[3].exits)
        compose.onNodeWithText("Pasted 2 blocks").assertIsDisplayed()
        // the pasted blocks are selected
        compose.onNodeWithText("2 blocks").assertIsDisplayed()
    }

    @Test
    fun deleteRemovesTheSelectedBlocksAndUndoBringsThemBack() {
        block(2).performTouchInput { longClick() }
        block(3).performClick()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf(1), controller.state.value.flow.blocks.map { it.id })
        compose.onNodeWithText("Deleted 2 blocks").assertIsDisplayed()
        compose.onNodeWithText("Undo").performClick()
        assertEquals(listOf(1, 2, 3), controller.state.value.flow.blocks.map { it.id })
    }
}
