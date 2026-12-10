package app.flowpilot.ui.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import app.flowpilot.editor.EditorState
import app.flowpilot.editor.FlowEdits
import app.flowpilot.editor.FlowLayout
import app.flowpilot.editor.FlowchartCanvas
import app.flowpilot.editor.Pt
import app.flowpilot.editor.ViewportState
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.Port
import app.flowpilot.ui.theme.FlowPilotTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Canvas gestures with real touch sequences: connecting (hold a port, drag to an IN port, lift) and
 * the block gestures of the selection mode (tap, long press, long press + move).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ConnectGestureTest {
    @get:Rule
    val compose = createComposeRule()

    private val registry = BlockRegistry.core()
    private val start = Flow(
        id = "f",
        title = "t",
        blocks = listOf(
            Block(1, "flow.flow_beginning", x = 48.0, y = 24.0),
            Block(2, "flow.log_append", x = 48.0, y = 220.0),
        ),
    )

    private lateinit var viewport: ViewportState
    private val connects = mutableListOf<Triple<Int, Port, Int>>()
    private var density = 1f
    private val events = mutableListOf<String>()

    private fun setUp(initial: Flow = start, selection: Set<Int> = emptySet()) {
        compose.setContent {
            FlowPilotTheme {
                var flow by remember { mutableStateOf(initial) }
                viewport = remember { ViewportState() }
                density = androidx.compose.ui.platform.LocalDensity.current.density
                FlowchartCanvas(
                    state = EditorState(flow, false, false, emptyMap(), emptyList()),
                    registry = registry,
                    viewport = viewport,
                    highlightedBlock = null,
                    onBlockClick = { events += "click $it" },
                    onBlockLongClick = { events += "long $it" },
                    onMoveBlock = { id, x, y -> events += "move $id $x $y" },
                    onConnect = { from, port, to ->
                        connects += Triple(from, port, to)
                        flow = FlowEdits.connect(flow, from, port, to)
                    },
                    onDisconnect = { f, port -> events += "disconnect $f $port" },
                    onConnectionDrag = { n -> events += "drag $n" },
                    onRetarget = { target, to -> events += "retarget $target $to" },
                    onBlockDrag = { events += "block $it" },
                    selection = selection,
                    modifier = Modifier.testTag("canvas"),
                )
            }
        }
        compose.waitForIdle()
    }

    private fun screen(p: Pt) = Offset(p.x * density * viewport.scale + viewport.offset.x, p.y * density * viewport.scale + viewport.offset.y)

    /**
     * Touch sequence with a manual clock: the auto-scroll runs every frame while dragging, so
     * Compose never gets idle on its own.
     */
    private fun drag(from: Offset, to: Offset, holdMillis: Long = 700) {
        val canvas = compose.onNodeWithTag("canvas")
        compose.mainClock.autoAdvance = false
        canvas.performTouchInput { down(from) }
        compose.mainClock.advanceTimeBy(holdMillis)
        val steps = 20
        for (i in 1..steps) {
            canvas.performTouchInput {
                advanceEventTime(16)
                moveTo(from + (to - from) * (i / steps.toFloat()))
            }
            compose.mainClock.advanceTimeBy(16)
        }
        canvas.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(100)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun holdingAPortAndDraggingToAnInPortConnects() {
        setUp()
        val source = start.blocks[0]
        val target = start.blocks[1]
        drag(screen(FlowLayout.outPort(source, Port.GO)), screen(FlowLayout.inPort(target)))
        assertEquals(listOf(Triple(1, Port.GO, 2)), connects)
        assertEquals(listOf("drag 1", "drag null"), events)
    }

    @Test
    fun aQuickSwipeOverAPortOnlyPans() {
        setUp()
        val before = viewport.offset
        drag(screen(FlowLayout.outPort(start.blocks[0], Port.GO)), screen(FlowLayout.inPort(start.blocks[1])), holdMillis = 0)
        assertEquals(emptyList<Triple<Int, Port, Int>>(), connects)
        assertEquals(true, viewport.offset != before)
    }

    @Test
    fun droppingOntoTheTargetBlockConnects() {
        setUp()
        val source = start.blocks[0]
        val target = start.blocks[1]
        val middle = Pt(target.x.toFloat() + FlowLayout.BLOCK_WIDTH / 2, target.y.toFloat() + FlowLayout.BLOCK_HEIGHT / 2)
        drag(screen(FlowLayout.outPort(source, Port.GO)), screen(middle))
        assertEquals(listOf(Triple(1, Port.GO, 2)), connects)
    }

    @Test
    fun holdingTheInPortPicksUpItsConnections() {
        setUp(FlowEdits.connect(start, 1, Port.GO, 2))
        val target = start.blocks[1]
        val from = FlowLayout.inPort(target)
        drag(screen(from), screen(Pt(from.x + 200f, from.y + 150f)))
        assertEquals(listOf("drag 1", "drag null", "retarget 2 null"), events)
    }

    private fun middle(b: Block) = Pt(b.x.toFloat() + FlowLayout.BLOCK_WIDTH / 2, b.y.toFloat() + FlowLayout.BLOCK_HEIGHT / 2)

    private fun press(at: Offset, holdMillis: Long) {
        val canvas = compose.onNodeWithTag("canvas")
        compose.mainClock.autoAdvance = false
        canvas.performTouchInput { down(at) }
        compose.mainClock.advanceTimeBy(holdMillis)
        canvas.performTouchInput { advanceEventTime(holdMillis); up() }
        compose.mainClock.advanceTimeBy(100)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun tappingABlockOpensIt() {
        setUp()
        press(screen(middle(start.blocks[1])), holdMillis = 50)
        assertEquals(listOf("click 2"), events)
    }

    @Test
    fun aLongPressSelectsWithoutMoving() {
        setUp()
        press(screen(middle(start.blocks[1])), holdMillis = 800)
        assertEquals(listOf("long 2"), events)
    }

    @Test
    fun aLongPressThenMovingDragsTheBlock() {
        setUp()
        val from = middle(start.blocks[1])
        drag(screen(from), screen(Pt(from.x + 120f, from.y + 96f)))
        assertEquals(listOf("long 2", "block 2", "block null"), events.filter { !it.startsWith("move") })
        val move = events.single { it.startsWith("move 2") }.split(" ")
        assertEquals(168.0, move[2].toDouble(), 1.0)
        assertEquals(316.0, move[3].toDouble(), 1.0)
    }

    @Test
    fun aQuickSwipeOverABlockOnlyPans() {
        setUp()
        val before = viewport.offset
        val from = middle(start.blocks[1])
        drag(screen(from), screen(Pt(from.x + 120f, from.y + 96f)), holdMillis = 0)
        assertEquals(emptyList<String>(), events)
        assertEquals(true, viewport.offset != before)
    }

    @Test
    fun portsCannotBeDraggedWhileBlocksAreSelected() {
        setUp(selection = setOf(2))
        drag(screen(FlowLayout.outPort(start.blocks[0], Port.GO)), screen(FlowLayout.inPort(start.blocks[1])))
        assertEquals(emptyList<Triple<Int, Port, Int>>(), connects)
    }
}
