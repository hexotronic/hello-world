package app.flowpilot.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.flowpilot.editor.style.LocalNeon
import app.flowpilot.editor.style.Neon
import app.flowpilot.editor.style.NeonStyle
import app.flowpilot.editor.style.drawNeonDot
import app.flowpilot.editor.style.drawNeonPath
import app.flowpilot.editor.style.neonGlow
import app.flowpilot.editor.style.neonShape
import app.flowpilot.editor.style.neonTextShadow
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.Port
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pan and zoom of the flowchart. [offset] is in screen pixels. */
@Stable
class ViewportState {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    var viewSize by mutableStateOf(IntSize.Zero)
    internal var initialized = false

    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        val newScale = (scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
        offset = (offset - centroid) * (newScale / scale) + centroid + pan
        scale = newScale
    }

    /** Centers the view on [p] (flowchart dp). */
    fun centerOn(p: Pt, density: Float) {
        offset = Offset(viewSize.width / 2f - p.x * density * scale, viewSize.height / 2f - p.y * density * scale)
    }

    /** Centers the view on [p] unless it's already well visible. */
    fun reveal(p: Pt, density: Float) {
        if (viewSize == IntSize.Zero) return
        val x = p.x * density * scale + offset.x
        val y = p.y * density * scale + offset.y
        val margin = FlowLayout.BLOCK_WIDTH / 2 * density * scale
        if (x < margin || y < margin || x > viewSize.width - margin || y > viewSize.height - margin) centerOn(p, density)
    }

    /** Flowchart position (dp) shown at the center of the view. */
    fun center(density: Float): Pt = Pt(
        (viewSize.width / 2f - offset.x) / (scale * density),
        (viewSize.height / 2f - offset.y) / (scale * density),
    )

    /** Fits the given bounds into the view (never zooming in beyond 100 %). */
    fun fit(bounds: FloatArray?, density: Float) {
        if (bounds == null || viewSize == IntSize.Zero) return
        val w = (bounds[2] - bounds[0] + 96f) * density
        val h = (bounds[3] - bounds[1] + 96f) * density
        scale = min(1f, min(viewSize.width / w, viewSize.height / h)).coerceIn(MIN_SCALE, 1f)
        centerOn(Pt((bounds[0] + bounds[2]) / 2, (bounds[1] + bounds[3]) / 2), density)
    }

    companion object {
        const val MIN_SCALE = 0.3f
        const val MAX_SCALE = 2.5f
    }
}

@Composable
fun rememberViewportState(): ViewportState = remember { ViewportState() }

/** Runtime state of a block in the runtime view: fibers currently in it. */
enum class FiberActivity { RUNNING, WAITING, PAUSED }

data class BlockMarker(val fibers: Int, val activity: FiberActivity, val selected: Boolean = false)

/** A connection drag in progress: the exits being dragged, their loose end (flow dp, raw) and color. */
private data class ConnectionDrag(val sources: List<Pair<Int, Port>>, val end: Pt, val color: Color)

/**
 * The flowchart: dotted grid with a faint major grid, neon tiles with icon, number and summary,
 * glowing orthogonal edges and labelled ports (IN, OK, YES, NO, NEW …).
 *
 * Gestures (as in Automate, videos V8 to V10): a tap opens a block; a long press selects it
 * ([onBlockLongClick]); moving the finger after the long press drags the block, which turns
 * translucent while its connections follow. A quick swipe over a block pans the view. Holding an exit port, then dragging, creates its connection or moves it
 * to another block: the loose end snaps onto IN ports (point to point) with a light haptic tick;
 * dropping it on empty space deletes it. Holding and dragging an IN port picks up every connection
 * leading into the block. While dragging, the screen shows a contextual bar with DELETE: dropping
 * onto it (above the canvas) deletes the block or the connections. Near the edges the view scrolls
 * along; a block dropped left of or above everything makes the flowchart grow there.
 * [onConnectionDrag] / [onBlockDrag] report what is being dragged (null when the drag ends).
 *
 * [selection] blocks are filled and their connections drawn bold; while anything is selected the
 * ports cannot be dragged (Automate's selection mode does not edit connections).
 *
 * [markers] and [breakpoints] are shown by the runtime view; [editable] false disables all edits.
 */
@Composable
fun FlowchartCanvas(
    state: EditorState,
    registry: BlockRegistry,
    viewport: ViewportState,
    highlightedBlock: Int?,
    onBlockClick: (Int) -> Unit,
    onBlockLongClick: (Int) -> Unit,
    onMoveBlock: (Int, Double, Double) -> Unit,
    onConnect: (Int, Port, Int) -> Unit,
    onDisconnect: (Int, Port) -> Unit,
    modifier: Modifier = Modifier,
    onRetarget: (Int, Int?) -> Unit = { _, _ -> },
    onConnectionDrag: (Int?) -> Unit = {},
    onBlockDrag: (Int?) -> Unit = {},
    onDeleteBlock: (Int) -> Unit = {},
    markers: Map<Int, BlockMarker> = emptyMap(),
    breakpoints: Set<Int> = emptySet(),
    editable: Boolean = true,
    selection: Set<Int> = emptySet(),
) {
    val density = LocalDensity.current.density
    val neon = LocalNeon.current
    val flow = state.flow
    val currentFlow by rememberUpdatedState(flow)
    val labels = rememberTextMeasurer()
    /** Finger position of the current drag (flow dp, without [shift]); null = no drag. */
    var pointer by remember { mutableStateOf<Pt?>(null) }
    /** How far the view scrolled by itself during the current drag (flow dp). */
    var shift by remember { mutableStateOf(Pt(0f, 0f)) }
    /** Block being dragged and its displacement (flow dp, without [shift]). */
    var moving by remember { mutableStateOf<Pair<Int, Pt>?>(null) }
    var connection by remember { mutableStateOf<ConnectionDrag?>(null) }
    /** Block whose IN port the dragged connection end snapped onto. */
    var snapTarget by remember { mutableStateOf<Int?>(null) }
    val haptics = LocalHapticFeedback.current
    val colors = MaterialTheme.colorScheme
    // lighter slate canvas with a clearly visible grid; tiles are darker so they stand out
    val dotColor = if (neon.dark) Neon.CanvasLine.copy(alpha = 0.95f) else colors.outline.copy(alpha = 0.45f)
    val majorColor = if (neon.dark) Neon.CanvasLine.copy(alpha = 0.6f) else colors.primary.copy(alpha = 0.06f)
    val background = if (neon.dark) {
        Brush.radialGradient(listOf(Neon.Canvas, Neon.CanvasEdge), radius = 1800f)
    } else {
        Brush.radialGradient(listOf(colors.surfaceContainer, colors.background), radius = 1600f)
    }

    fun shifted(p: Pt) = Pt(p.x + shift.x, p.y + shift.y)

    /** True if [p] (flow dp) lies above the canvas, i.e. on the contextual bar with DELETE. */
    fun onBar(p: Pt) = p.y * density * viewport.scale + viewport.offset.y < 0f

    fun endDrag() {
        pointer = null
        shift = Pt(0f, 0f)
        snapTarget = null
    }

    /** Snaps the loose end onto the nearest IN port, with a light tick each time it lands on one. */
    fun snap(end: Pt, exclude: Int?) {
        val target = FlowLayout.dropTarget(currentFlow, shifted(end), exclude)?.id
        if (target != snapTarget) {
            if (target != null) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            snapTarget = target
        }
    }

    LaunchedEffect(viewport.viewSize) {
        if (!viewport.initialized && viewport.viewSize != IntSize.Zero) {
            val saved = flow.editor
            if (saved.zoom != 1.0 || saved.panX != 0.0 || saved.panY != 0.0) {
                // where the flow was left the last time
                viewport.scale = saved.zoom.toFloat().coerceIn(ViewportState.MIN_SCALE, ViewportState.MAX_SCALE)
                viewport.centerOn(Pt(saved.panX.toFloat(), saved.panY.toFloat()), density)
            } else {
                viewport.fit(FlowLayout.bounds(flow), density)
            }
            viewport.initialized = true
        }
    }

    // scroll along while a drag is near an edge of the view
    val dragging = pointer != null
    LaunchedEffect(dragging) {
        if (!dragging) return@LaunchedEffect
        val edge = 40f * density
        val speed = 10f * density
        while (true) {
            withFrameNanos { }
            val p = pointer?.let(::shifted) ?: break
            val vx = p.x * density * viewport.scale + viewport.offset.x
            val vy = p.y * density * viewport.scale + viewport.offset.y
            val w = viewport.viewSize.width.toFloat()
            val h = viewport.viewSize.height.toFloat()
            val dx = when {
                vx < edge -> speed
                vx > w - edge -> -speed
                else -> 0f
            }
            val dy = when {
                vy < 0f -> 0f // over the contextual bar: that's the DELETE target
                vy < edge -> speed
                vy > h - edge -> -speed
                else -> 0f
            }
            if (dx != 0f || dy != 0f) {
                viewport.offset += Offset(dx, dy)
                val f = density * viewport.scale
                shift = Pt(shift.x - dx / f, shift.y - dy / f)
            }
        }
    }

    /** The way of a dragged [block] on the background grid: it jumps from line to line instead of sliding. */
    fun onGrid(block: Block, d: Pt): Pt = shifted(d).let {
        Pt((FlowEdits.snapFree(block.x + it.x) - block.x).toFloat(), (FlowEdits.snapFree(block.y + it.y) - block.y).toFloat())
    }

    val gridStep = moving?.let { (id, d) -> flow.block(id)?.let { onGrid(it, d) } }
    // a light tick for each grid line, not for the place where the drag begins
    var lastStep by remember { mutableStateOf<Pt?>(null) }
    LaunchedEffect(gridStep) {
        if (gridStep != null && lastStep != null) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        lastStep = gridStep
    }

    // the flow as shown: the dragged block at its current place
    val shown = moving?.let { (id, _) ->
        val total = gridStep ?: Pt(0f, 0f)
        flow.copy(blocks = flow.blocks.map { if (it.id == id) it.copy(x = it.x + total.x, y = it.y + total.y) else it })
    } ?: flow
    val hidden = connection?.sources?.toSet().orEmpty()

    Box(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewport.viewSize = it }
            .background(background)
            .drawBehind { drawGrid(viewport, dotColor, majorColor) }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoom, _ -> viewport.transform(centroid, pan, zoom) }
            },
    ) {
        val content = FlowLayout.contentSize(shown)
        Box(
            Modifier
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .size(content.x.dp, content.y.dp)
                .graphicsLayer {
                    scaleX = viewport.scale
                    scaleY = viewport.scale
                    translationX = viewport.offset.x
                    translationY = viewport.offset.y
                    transformOrigin = TransformOrigin(0f, 0f)
                }
                .drawBehind {
                    drawEdges(shown, neon, hidden, selection)
                    val drag = connection ?: return@drawBehind
                    val end = snapTarget?.let { shown.block(it) }?.let(FlowLayout::inPort) ?: shifted(drag.end)
                    for ((from, port) in drag.sources) {
                        val source = shown.block(from) ?: continue
                        val points = FlowLayout.routeTo(source, port, end).map { Offset(it.x * density, it.y * density) }
                        val path = Path().apply {
                            moveTo(points[0].x, points[0].y)
                            for (q in points.drop(1)) lineTo(q.x, q.y)
                        }
                        drawNeonPath(path, EditorColors.port(port, neon.dark), 2.5f * density, neon.glow)
                    }
                    // the loose end follows the finger as an IN port
                    drawPort(labels, Offset(end.x * density, end.y * density), "IN", drag.color, true, neon, colors.background)
                },
        ) {
            val inColor = EditorColors.inPort(neon.dark)
            for (block in flow.blocks) {
                key(block.id) {
                    val displacement = moving?.takeIf { it.first == block.id }?.let { gridStep }
                    BlockNode(
                        block = block,
                        registry = registry,
                        hasIssues = state.issues[block.id]?.isNotEmpty() == true,
                        highlighted = block.id == highlightedBlock,
                        selected = block.id in selection,
                        locked = state.locked || !editable,
                        portsLocked = state.locked || !editable || selection.isNotEmpty(),
                        marker = markers[block.id],
                        breakpoint = block.id in breakpoints,
                        displacement = displacement,
                        labels = labels,
                        onClick = { onBlockClick(block.id) },
                        onLongClick = { onBlockLongClick(block.id) },
                        onDrag = { delta, finger ->
                            if (moving == null) onBlockDrag(block.id)
                            moving = block.id to delta
                            pointer = finger
                        },
                        onDragEnd = { cancelled ->
                            val d = moving?.second?.let(::shifted)
                            val finger = pointer?.let(::shifted)
                            moving = null
                            endDrag()
                            onBlockDrag(null)
                            val b = currentFlow.block(block.id)
                            if (!cancelled && d != null && b != null && finger != null) {
                                if (onBar(finger)) {
                                    onDeleteBlock(block.id)
                                } else {
                                    val x = b.x + d.x
                                    val y = b.y + d.y
                                    val (sx, sy) = FlowEdits.moveShift(x, y)
                                    onMoveBlock(block.id, x, y)
                                    // the flowchart grew to the left/top: keep the view where it was
                                    if (sx > 0 || sy > 0) {
                                        viewport.offset -= Offset(sx.toFloat(), sy.toFloat()) * (density * viewport.scale)
                                    }
                                }
                            }
                        },
                        onPortDrag = { port, current, color ->
                            if (current == null) {
                                connection = null
                                endDrag()
                                onConnectionDrag(null)
                            } else {
                                if (connection == null) {
                                    haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                    onConnectionDrag(1)
                                }
                                connection = ConnectionDrag(listOf(block.id to port), current, color)
                                pointer = current
                                snap(current, null)
                            }
                        },
                        onPortDrop = { port, raw ->
                            val point = shifted(raw)
                            connection = null
                            endDrag()
                            onConnectionDrag(null)
                            val target = FlowLayout.dropTarget(currentFlow, point)
                            when {
                                onBar(point) || target == null -> onDisconnect(block.id, port)
                                else -> {
                                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                    onConnect(block.id, port, target.id)
                                }
                            }
                        },
                        onInDrag = { current ->
                            val sources = FlowEdits.incoming(currentFlow, block.id)
                            if (current == null || sources.isEmpty()) {
                                connection = null
                                endDrag()
                                onConnectionDrag(null)
                            } else {
                                if (connection == null) {
                                    haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                    onConnectionDrag(sources.size)
                                }
                                connection = ConnectionDrag(sources, current, inColor)
                                pointer = current
                                snap(current, block.id)
                            }
                        },
                        onInDrop = { raw ->
                            val point = shifted(raw)
                            val had = FlowEdits.incoming(currentFlow, block.id).isNotEmpty()
                            connection = null
                            endDrag()
                            onConnectionDrag(null)
                            if (had) {
                                val target = FlowLayout.dropTarget(currentFlow, point)
                                when {
                                    onBar(point) || target == null -> onRetarget(block.id, null)
                                    target.id != block.id -> {
                                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                        onRetarget(block.id, target.id)
                                    }
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

/** A port circle with its label (IN, OK, YES …) inside; connected (filled) ports have dark labels. */
private fun DrawScope.drawPort(
    labels: TextMeasurer,
    center: Offset,
    label: String,
    color: Color,
    filled: Boolean,
    neon: NeonStyle,
    hole: Color,
) {
    drawNeonDot(center, FlowLayout.PORT_RADIUS * density, color, neon.glow, filled, hole)
    val size = when {
        label.length >= 3 -> 5.6f
        else -> 6.8f
    }
    val layout = labels.measure(
        label,
        TextStyle(
            color = if (filled) hole else color,
            fontSize = (size / fontScale).sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.2).sp,
        ),
    )
    drawText(layout, topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f))
}

private fun DrawScope.drawGrid(viewport: ViewportState, dot: Color, major: Color) {
    val step = FlowLayout.GRID * density * viewport.scale
    if (step < 6f) return
    // faint major grid every 5 cells
    val majorStep = step * 5
    var mx = viewport.offset.x.mod(majorStep)
    while (mx < size.width) {
        drawLine(major, Offset(mx, 0f), Offset(mx, size.height), strokeWidth = density)
        mx += majorStep
    }
    var my = viewport.offset.y.mod(majorStep)
    while (my < size.height) {
        drawLine(major, Offset(0f, my), Offset(size.width, my), strokeWidth = density)
        my += majorStep
    }
    val radius = max(0.8f, 1.1f * density * viewport.scale)
    var x = viewport.offset.x.mod(step)
    while (x < size.width) {
        var y = viewport.offset.y.mod(step)
        while (y < size.height) {
            drawCircle(dot, radius, Offset(x, y))
            y += step
        }
        x += step
    }
}

private fun DrawScope.drawEdges(flow: Flow, neon: NeonStyle, hidden: Set<Pair<Int, Port>>, selection: Set<Int>) {
    for (block in flow.blocks) {
        for ((port, targetId) in block.exits) {
            if ((block.id to port) in hidden) continue
            val target = flow.block(targetId) ?: continue
            // connections of selected blocks are drawn bold (Automate video V10)
            val width = if (block.id in selection || targetId in selection) 4f else 2.2f
            val points = FlowLayout.route(block, port, target).map { Offset(it.x * density, it.y * density) }
            val color = EditorColors.port(port, neon.dark)
            val path = Path().apply {
                moveTo(points[0].x, points[0].y)
                for (p in points.drop(1)) lineTo(p.x, p.y)
            }
            drawNeonPath(path, color, width * density, neon.glow)
            // chevron pointing down into the IN port
            val tip = Offset(points.last().x, points.last().y - FlowLayout.PORT_RADIUS * density)
            val a = 5f * density
            val head = Path().apply {
                moveTo(tip.x - a, tip.y - a * 1.2f)
                lineTo(tip.x, tip.y)
                lineTo(tip.x + a, tip.y - a * 1.2f)
            }
            drawNeonPath(head, color, width * density, neon.glow)
        }
    }
}

private val PORT_TOUCH = 28.dp
private const val PAD = 14f // room around a block for its ports (dp)

@Composable
private fun BlockNode(
    block: Block,
    registry: BlockRegistry,
    hasIssues: Boolean,
    highlighted: Boolean,
    selected: Boolean,
    /** No moving the block. */
    locked: Boolean,
    /** No dragging its ports. */
    portsLocked: Boolean,
    marker: BlockMarker?,
    breakpoint: Boolean,
    /** Displacement while the block is dragged (flow dp); null = not dragged. */
    displacement: Pt?,
    labels: TextMeasurer,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    /** Block drag: displacement and finger position (flow dp). */
    onDrag: (Pt, Pt) -> Unit,
    /** Block drag ended; true if cancelled. */
    onDragEnd: (Boolean) -> Unit,
    onPortDrag: (Port, Pt?, Color) -> Unit,
    onPortDrop: (Port, Pt) -> Unit,
    onInDrag: (Pt?) -> Unit,
    onInDrop: (Pt) -> Unit,
) {
    val definition = registry[block.type]
    val density = LocalDensity.current.density
    val neon = LocalNeon.current
    val drag = displacement?.let { Offset(it.x * density, it.y * density) } ?: Offset.Zero
    val currentBlock by rememberUpdatedState(block)
    val colors = MaterialTheme.colorScheme
    val category = definition?.category
    val accent = when {
        definition == null || hasIssues -> colors.error
        else -> EditorColors.category(category!!, neon.dark)
    }
    val markerColor = marker?.let { EditorColors.activity(it.activity) }
    val frame = when {
        markerColor != null -> markerColor
        highlighted || selected -> colors.primary
        else -> accent
    }
    val emphasized = highlighted || selected || marker != null
    val currentClick by rememberUpdatedState(onClick)
    val currentLongClick by rememberUpdatedState(onLongClick)
    val haptics = LocalHapticFeedback.current
    val shape = neonShape(12.dp)
    val glow = neon.glow * when {
        marker?.selected == true -> 2.0f
        emphasized -> 1.6f
        hasIssues || definition == null -> 1.1f
        else -> 0.55f
    }

    Box(
        Modifier
            .offset {
                IntOffset(
                    ((block.x - PAD) * density + drag.x).roundToInt(),
                    ((block.y - PAD) * density + drag.y).roundToInt(),
                )
            }
            .size((FlowLayout.BLOCK_WIDTH + 2 * PAD).dp, (FlowLayout.BLOCK_HEIGHT + 2 * PAD).dp)
            // translucent while dragged, as in Automate (video V9)
            .graphicsLayer { alpha = if (displacement != null) 0.5f else 1f },
    ) {
        Box(
            Modifier
                .offset(PAD.dp, PAD.dp)
                .size(FlowLayout.BLOCK_WIDTH.dp, FlowLayout.BLOCK_HEIGHT.dp)
                .neonGlow(frame, shape, glow, if (emphasized) 14.dp else 9.dp)
                .clip(shape)
                .background(
                    Brush.verticalGradient(
                        if (neon.dark) {
                            listOf(Neon.TileHigh, Neon.Tile)
                        } else {
                            listOf(colors.surfaceContainerHigh, colors.surfaceContainer)
                        },
                    ),
                )
                .drawBehind {
                    // a selected block is filled with the primary color (Automate: blue)
                    if (selected) drawRect(colors.primary.copy(alpha = if (neon.dark) 0.30f else 0.22f))
                    // tinted top band, like light falling on the tile
                    drawRect(
                        Brush.verticalGradient(
                            listOf(accent.copy(alpha = if (neon.dark) 0.16f else 0.10f), Color.Transparent),
                            endY = size.height * 0.6f,
                        ),
                    )
                }
                .border(if (emphasized) 2.dp else 1.dp, frame.copy(alpha = if (emphasized) 1f else 0.8f), shape)
                .semantics {
                    onClick { currentClick(); true }
                    onLongClick { currentLongClick(); true }
                }
                .pointerInput(block.id, locked) {
                    // one detector for tap, long press (select) and long press + move (drag)
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val slop = viewConfiguration.touchSlop
                        var tapped = false
                        val pressed = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                                if (event.changes.size > 1) return@withTimeoutOrNull false // pinch: the view zooms
                                if (change.changedToUp()) {
                                    change.consume()
                                    tapped = true
                                    return@withTimeoutOrNull false
                                }
                                if (change.changedToUpIgnoreConsumed() || change.isConsumed) return@withTimeoutOrNull false
                                // a quick swipe pans the view
                                if ((change.position - down.position).getDistance() > slop) return@withTimeoutOrNull false
                                if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) {
                                    return@withTimeoutOrNull false
                                }
                            }
                            @Suppress("UNREACHABLE_CODE")
                            false
                        }
                        if (tapped) currentClick()
                        if (pressed != null) return@awaitEachGesture
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        currentLongClick()
                        if (locked) return@awaitEachGesture
                        val start = currentBlock
                        val origin = down.position
                        var moved = false
                        var delta = Pt(0f, 0f)
                        var finger = Pt(start.x.toFloat() + origin.x / density, start.y.toFloat() + origin.y / density)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null || change.changedToUpIgnoreConsumed()) {
                                if (moved) onDragEnd(change == null)
                                break
                            }
                            if (moved) {
                                val amount = change.positionChange()
                                delta = Pt(delta.x + amount.x / density, delta.y + amount.y / density)
                                finger = Pt(finger.x + amount.x / density, finger.y + amount.y / density)
                            } else {
                                // the move starts once the finger leaves the long-press spot
                                val total = change.position - origin
                                if (total.getDistance() <= slop) continue
                                moved = true
                                delta = Pt(total.x / density, total.y / density)
                                finger = Pt(finger.x + delta.x, finger.y + delta.y)
                            }
                            change.consume()
                            onDrag(delta, finger)
                        }
                    }
                },
        ) {
            Text(
                text = block.id.toString(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    shadow = neonTextShadow(accent, neon.glow * 0.8f, 10f),
                ),
                color = accent,
                modifier = Modifier.padding(start = 7.dp, top = 4.dp),
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    BlockIcons.of(block.type, category),
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = blockLabel(definition, block),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 13.sp),
                    color = colors.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }

        // IN port: drag it to move or delete all incoming connections. Flow beginning has none.
        if (definition?.hasInput != false) {
            PortDot(
                centerX = PAD + FlowLayout.BLOCK_WIDTH / 2,
                centerY = PAD,
                color = EditorColors.inPort(neon.dark),
                filled = false,
                label = "IN",
                labels = labels,
                modifier = Modifier.pointerInput(block.id, portsLocked) {
                    if (portsLocked) return@pointerInput
                    var current = Pt(0f, 0f)
                    // hold, then drag (as the user asked): a quick swipe still pans the view
                    detectDragGesturesAfterLongPress(
                        onDragStart = {
                            current = FlowLayout.inPort(currentBlock)
                            onInDrag(current)
                        },
                        onDragEnd = { onInDrop(current) },
                        onDragCancel = { onInDrag(null) },
                    ) { change, amount ->
                        change.consume()
                        current = Pt(current.x + amount.x / density, current.y + amount.y / density)
                        onInDrag(current)
                    }
                },
            )
        }
        if (breakpoint) {
            // breakpoint: red dot on the free left edge of the tile
            Box(
                Modifier
                    .offset((PAD - 6).dp, (PAD + FlowLayout.BLOCK_HEIGHT / 2 - 6).dp)
                    .size(12.dp)
                    .drawBehind { drawNeonDot(center, 5f * density, colors.error, neon.glow, true, colors.error) },
            )
        }
        if (marker != null && markerColor != null) {
            // fiber badge on the top-left corner
            Text(
                text = if (marker.fibers > 1) "${marker.fibers}" else "●",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    shadow = neonTextShadow(markerColor, neon.glow, 12f),
                ),
                color = markerColor,
                modifier = Modifier.offset((PAD + FlowLayout.BLOCK_WIDTH - 22).dp, (PAD + 3).dp),
            )
        }
        for (port in definition?.ports ?: emptyList()) {
            val connected = block.exits.containsKey(port)
            val (cx, cy) = when (FlowLayout.sideOf(port)) {
                FlowLayout.Side.BOTTOM -> PAD + FlowLayout.BLOCK_WIDTH / 2 to PAD + FlowLayout.BLOCK_HEIGHT
                else -> PAD + FlowLayout.BLOCK_WIDTH to PAD + FlowLayout.BLOCK_HEIGHT / 2
            }
            val color = EditorColors.port(port, neon.dark)
            PortDot(
                centerX = cx,
                centerY = cy,
                color = color,
                filled = connected,
                label = port.name,
                labels = labels,
                modifier = Modifier.pointerInput(block.id, port, portsLocked) {
                    if (portsLocked) return@pointerInput
                    var current = Pt(0f, 0f)
                    detectDragGesturesAfterLongPress(
                        onDragStart = {
                            current = FlowLayout.outPort(currentBlock, port)
                            onPortDrag(port, current, color)
                        },
                        onDragEnd = { onPortDrop(port, current) },
                        onDragCancel = { onPortDrag(port, null, color) },
                    ) { change, amount ->
                        change.consume()
                        current = Pt(current.x + amount.x / density, current.y + amount.y / density)
                        onPortDrag(port, current, color)
                    }
                },
            )
        }
    }
}

@Composable
private fun PortDot(
    centerX: Float,
    centerY: Float,
    color: Color,
    filled: Boolean,
    label: String,
    labels: TextMeasurer,
    modifier: Modifier = Modifier,
) {
    val half = PORT_TOUCH.value / 2
    val neon = LocalNeon.current
    val hole = MaterialTheme.colorScheme.background
    // the gesture modifier goes after offset and size, so the touch area lies on the port itself
    Box(
        Modifier
            .offset((centerX - half).dp, (centerY - half).dp)
            .size(PORT_TOUCH)
            .then(modifier)
            .drawBehind { drawPort(labels, center, label, color, filled, neon, hole) },
    )
}

/**
 * Text of a block in the flowchart: its summary; a decision that waits (proceed other than the
 * first mode) reads "When media playing …" instead of "Media playing? …" (video V12).
 */
internal fun blockLabel(definition: BlockDefinition?, block: Block): String {
    val summary = definition?.summary(block) ?: return block.type
    val name = definition.displayName
    val waits = definition.kind == BlockKind.DECISION && definition.proceedModes.size > 1 &&
        block.proceed != null && block.proceed != definition.proceedModes.first().id
    if (!waits || !summary.startsWith(name)) return summary
    val plain = name.removeSuffix("?")
    // lower-case the first word unless it is an abbreviation such as "NFC" or "Wi-Fi"
    val firstWord = plain.substringBefore(' ')
    val lowered = if (firstWord.drop(1).none { it.isUpperCase() }) plain.replaceFirstChar { it.lowercaseChar() } else plain
    return "When $lowered" + summary.substring(name.length)
}
