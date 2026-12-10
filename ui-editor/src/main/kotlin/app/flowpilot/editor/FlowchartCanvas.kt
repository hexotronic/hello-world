package app.flowpilot.editor

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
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

/**
 * The flowchart: dotted grid with a faint major grid, neon tiles with icon, number and summary,
 * glowing orthogonal edges.
 *
 * Gestures (as in Automate, RESEARCH.md §12.2): blocks are moved by dragging. Dragging an exit port
 * creates its connection or moves it to another block; dropping it on empty space deletes it.
 * Dragging an IN port picks up every connection leading into the block and moves them together
 * (or deletes them). [onConnectionDrag] reports the number of connections being dragged (null
 * when the drag ends) so the screen can show its contextual bar.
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
    markers: Map<Int, BlockMarker> = emptyMap(),
    breakpoints: Set<Int> = emptySet(),
    editable: Boolean = true,
) {
    val density = LocalDensity.current.density
    val neon = LocalNeon.current
    val flow = state.flow
    val currentFlow by rememberUpdatedState(flow)
    var dragLines by remember { mutableStateOf<List<Pair<Pt, Pt>>>(emptyList()) }
    var dragColor by remember { mutableStateOf(Color.Unspecified) }
    val colors = MaterialTheme.colorScheme
    // lighter slate canvas with a clearly visible grid; tiles are darker so they stand out
    val dotColor = if (neon.dark) Neon.CanvasLine.copy(alpha = 0.95f) else colors.outline.copy(alpha = 0.45f)
    val majorColor = if (neon.dark) Neon.CanvasLine.copy(alpha = 0.6f) else colors.primary.copy(alpha = 0.06f)
    val background = if (neon.dark) {
        Brush.radialGradient(listOf(Neon.Canvas, Neon.CanvasEdge), radius = 1800f)
    } else {
        Brush.radialGradient(listOf(colors.surfaceContainer, colors.background), radius = 1600f)
    }

    LaunchedEffect(viewport.viewSize) {
        if (!viewport.initialized && viewport.viewSize != IntSize.Zero) {
            viewport.fit(FlowLayout.bounds(flow), density)
            viewport.initialized = true
        }
    }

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
        val content = FlowLayout.contentSize(flow)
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
                    drawEdges(flow, neon)
                    for ((a, b) in dragLines) {
                        val path = Path().apply {
                            moveTo(a.x * density, a.y * density)
                            lineTo(b.x * density, b.y * density)
                        }
                        drawNeonPath(path, dragColor, 2.5f * density, neon.glow, dashed = true)
                    }
                    // the loose end follows the finger like a port bubble
                    dragLines.firstOrNull()?.let { (_, end) ->
                        drawNeonDot(
                            Offset(end.x * density, end.y * density),
                            FlowLayout.PORT_RADIUS * 1.4f * density, dragColor, neon.glow, true, dragColor,
                        )
                    }
                },
        ) {
            val inColor = EditorColors.inPort(neon.dark)
            for (block in flow.blocks) {
                key(block.id) {
                    BlockNode(
                        block = block,
                        registry = registry,
                        hasIssues = state.issues[block.id]?.isNotEmpty() == true,
                        highlighted = block.id == highlightedBlock,
                        locked = state.locked || !editable,
                        marker = markers[block.id],
                        breakpoint = block.id in breakpoints,
                        onClick = { onBlockClick(block.id) },
                        onLongClick = { onBlockLongClick(block.id) },
                        onMove = { x, y -> onMoveBlock(block.id, x, y) },
                        onPortDrag = { _, start, current, color ->
                            dragColor = color
                            dragLines = if (current == null) emptyList() else listOf(start to current)
                            onConnectionDrag(if (current == null) null else 1)
                        },
                        onPortDrop = { port, point ->
                            dragLines = emptyList()
                            onConnectionDrag(null)
                            val target = FlowLayout.blockAt(currentFlow, point)
                            if (target != null) onConnect(block.id, port, target.id) else onDisconnect(block.id, port)
                        },
                        onInDrag = { current ->
                            val sources = FlowEdits.incoming(currentFlow, block.id)
                            if (current == null || sources.isEmpty()) {
                                dragLines = emptyList()
                                onConnectionDrag(null)
                            } else {
                                dragColor = inColor
                                dragLines = sources.mapNotNull { (from, port) ->
                                    currentFlow.block(from)?.let { FlowLayout.outPort(it, port) to current }
                                }
                                onConnectionDrag(sources.size)
                            }
                        },
                        onInDrop = { point ->
                            val had = FlowEdits.incoming(currentFlow, block.id).isNotEmpty()
                            dragLines = emptyList()
                            onConnectionDrag(null)
                            if (had) {
                                val target = FlowLayout.blockAt(currentFlow, point)
                                when {
                                    target == null -> onRetarget(block.id, null)
                                    target.id != block.id -> onRetarget(block.id, target.id)
                                }
                            }
                        },
                    )
                }
            }
        }
    }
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

private fun DrawScope.drawEdges(flow: Flow, neon: NeonStyle) {
    for (block in flow.blocks) {
        for ((port, targetId) in block.exits) {
            val target = flow.block(targetId) ?: continue
            val points = FlowLayout.route(block, port, target).map { Offset(it.x * density, it.y * density) }
            val color = EditorColors.port(port, neon.dark)
            val path = Path().apply {
                moveTo(points[0].x, points[0].y)
                for (p in points.drop(1)) lineTo(p.x, p.y)
            }
            drawNeonPath(path, color, 2.2f * density, neon.glow)
            // chevron pointing down into the IN port
            val tip = Offset(points.last().x, points.last().y - FlowLayout.PORT_RADIUS * density)
            val a = 5f * density
            val head = Path().apply {
                moveTo(tip.x - a, tip.y - a * 1.2f)
                lineTo(tip.x, tip.y)
                lineTo(tip.x + a, tip.y - a * 1.2f)
            }
            drawNeonPath(head, color, 2.2f * density, neon.glow)
        }
    }
}

private val PORT_TOUCH = 28.dp
private const val PAD = 14f // room around a block for its ports (dp)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BlockNode(
    block: Block,
    registry: BlockRegistry,
    hasIssues: Boolean,
    highlighted: Boolean,
    locked: Boolean,
    marker: BlockMarker?,
    breakpoint: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMove: (Double, Double) -> Unit,
    onPortDrag: (Port, Pt, Pt?, Color) -> Unit,
    onPortDrop: (Port, Pt) -> Unit,
    onInDrag: (Pt?) -> Unit,
    onInDrop: (Pt) -> Unit,
) {
    val definition = registry[block.type]
    val density = LocalDensity.current.density
    val neon = LocalNeon.current
    var drag by remember { mutableStateOf(Offset.Zero) }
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
        highlighted -> colors.primary
        else -> accent
    }
    val emphasized = highlighted || marker != null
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
            .size((FlowLayout.BLOCK_WIDTH + 2 * PAD).dp, (FlowLayout.BLOCK_HEIGHT + 2 * PAD).dp),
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
                    // tinted top band, like light falling on the tile
                    drawRect(
                        Brush.verticalGradient(
                            listOf(accent.copy(alpha = if (neon.dark) 0.16f else 0.10f), Color.Transparent),
                            endY = size.height * 0.6f,
                        ),
                    )
                }
                .border(if (emphasized) 2.dp else 1.dp, frame.copy(alpha = if (emphasized) 1f else 0.8f), shape)
                .pointerInput(block.id, locked) {
                    if (locked) return@pointerInput
                    detectDragGestures(
                        onDragEnd = {
                            val b = currentBlock
                            onMove(b.x + drag.x / density, b.y + drag.y / density)
                            drag = Offset.Zero
                        },
                        onDragCancel = { drag = Offset.Zero },
                    ) { change, amount ->
                        change.consume()
                        drag += amount
                    }
                }
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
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
                    text = definition?.summary(block) ?: block.type,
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
                modifier = Modifier.pointerInput(block.id, locked) {
                    if (locked) return@pointerInput
                    var current = Pt(0f, 0f)
                    detectDragGestures(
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
                modifier = Modifier.pointerInput(block.id, port, locked) {
                    if (locked) return@pointerInput
                    var start = Pt(0f, 0f)
                    var current = start
                    detectDragGestures(
                        onDragStart = {
                            start = FlowLayout.outPort(currentBlock, port)
                            current = start
                            onPortDrag(port, start, current, color)
                        },
                        onDragEnd = { onPortDrop(port, current) },
                        onDragCancel = { onPortDrag(port, start, null, color) },
                    ) { change, amount ->
                        change.consume()
                        current = Pt(current.x + amount.x / density, current.y + amount.y / density)
                        onPortDrag(port, start, current, color)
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
    modifier: Modifier = Modifier,
) {
    val half = PORT_TOUCH.value / 2
    val neon = LocalNeon.current
    val hole = MaterialTheme.colorScheme.background
    Box(
        modifier
            .offset((centerX - half).dp, (centerY - half).dp)
            .size(PORT_TOUCH)
            .drawBehind {
                drawNeonDot(center, FlowLayout.PORT_RADIUS * density, color, neon.glow, filled, hole)
            },
    )
}
