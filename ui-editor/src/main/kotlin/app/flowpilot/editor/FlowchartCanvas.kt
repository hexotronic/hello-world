package app.flowpilot.editor

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

/**
 * The flowchart: dotted grid, blocks with number, summary and coloured ports, orthogonal edges.
 * Blocks are moved by dragging, connected by dragging from an exit port onto another block, and
 * disconnected by dragging an exit port onto empty space.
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
) {
    val density = LocalDensity.current.density
    val flow = state.flow
    val currentFlow by rememberUpdatedState(flow)
    var dragLine by remember { mutableStateOf<Pair<Pt, Pt>?>(null) }
    var dragColor by remember { mutableStateOf(Color.Unspecified) }
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val background = MaterialTheme.colorScheme.surfaceContainerLowest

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
            .drawBehind { drawGrid(viewport, gridColor) }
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
                    drawEdges(flow)
                    dragLine?.let { (a, b) ->
                        drawLine(
                            color = dragColor,
                            start = Offset(a.x * density, a.y * density),
                            end = Offset(b.x * density, b.y * density),
                            strokeWidth = 3.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f)),
                        )
                    }
                },
        ) {
            for (block in flow.blocks) {
                key(block.id) {
                    BlockNode(
                        block = block,
                        registry = registry,
                        hasIssues = state.issues[block.id]?.isNotEmpty() == true,
                        highlighted = block.id == highlightedBlock,
                        locked = state.locked,
                        onClick = { onBlockClick(block.id) },
                        onLongClick = { onBlockLongClick(block.id) },
                        onMove = { x, y -> onMoveBlock(block.id, x, y) },
                        onPortDrag = { port, start, current, color ->
                            dragColor = color
                            dragLine = if (current == null) null else start to current
                        },
                        onPortDrop = { port, point ->
                            dragLine = null
                            val target = FlowLayout.blockAt(currentFlow, point)
                            if (target != null) onConnect(block.id, port, target.id) else onDisconnect(block.id, port)
                        },
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawGrid(viewport: ViewportState, color: Color) {
    val step = FlowLayout.GRID * density * viewport.scale
    if (step < 6f) return
    val radius = max(1f, 1.2f * density * viewport.scale)
    var x = viewport.offset.x.mod(step)
    while (x < size.width) {
        var y = viewport.offset.y.mod(step)
        while (y < size.height) {
            drawCircle(color, radius, Offset(x, y))
            y += step
        }
        x += step
    }
}

private fun DrawScope.drawEdges(flow: Flow) {
    val stroke = Stroke(width = 2.5f * density)
    for (block in flow.blocks) {
        for ((port, targetId) in block.exits) {
            val target = flow.block(targetId) ?: continue
            val points = FlowLayout.route(block, port, target).map { Offset(it.x * density, it.y * density) }
            val color = EditorColors.port(port)
            val path = Path().apply {
                moveTo(points[0].x, points[0].y)
                for (p in points.drop(1)) lineTo(p.x, p.y)
            }
            drawPath(path, color, style = stroke)
            // arrow head pointing down into the IN port
            val tip = points.last()
            val a = 6f * density
            val head = Path().apply {
                moveTo(tip.x, tip.y)
                lineTo(tip.x - a, tip.y - a * 1.4f)
                lineTo(tip.x + a, tip.y - a * 1.4f)
                close()
            }
            drawPath(head, color)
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
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMove: (Double, Double) -> Unit,
    onPortDrag: (Port, Pt, Pt?, Color) -> Unit,
    onPortDrop: (Port, Pt) -> Unit,
) {
    val definition = registry[block.type]
    val density = LocalDensity.current.density
    var drag by remember { mutableStateOf(Offset.Zero) }
    val currentBlock by rememberUpdatedState(block)
    val colors = MaterialTheme.colorScheme
    val borderColor = when {
        highlighted -> colors.primary
        hasIssues || definition == null -> colors.error
        else -> colors.outline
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
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surfaceContainerHigh)
                .border(if (highlighted) 3.dp else 1.dp, borderColor, RoundedCornerShape(10.dp))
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
            val category = definition?.category
            Box(
                Modifier
                    .width(5.dp)
                    .fillMaxHeight()
                    .background(category?.let { EditorColors.category(it) } ?: colors.error),
            )
            Text(
                text = block.id.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 9.dp, top = 3.dp),
            )
            Text(
                text = definition?.summary(block) ?: block.type,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 14.sp),
                color = colors.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(start = 12.dp, end = 6.dp, top = 12.dp, bottom = 4.dp),
            )
        }

        // IN port (target only)
        PortDot(
            centerX = PAD + FlowLayout.BLOCK_WIDTH / 2,
            centerY = PAD,
            color = EditorColors.inPort,
            filled = false,
        )
        for (port in definition?.ports ?: emptyList()) {
            val connected = block.exits.containsKey(port)
            val (cx, cy) = when (FlowLayout.sideOf(port)) {
                FlowLayout.Side.BOTTOM -> PAD + FlowLayout.BLOCK_WIDTH / 2 to PAD + FlowLayout.BLOCK_HEIGHT
                else -> PAD + FlowLayout.BLOCK_WIDTH to PAD + FlowLayout.BLOCK_HEIGHT / 2
            }
            val color = EditorColors.port(port)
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
    Box(
        modifier
            .offset((centerX - half).dp, (centerY - half).dp)
            .size(PORT_TOUCH),
        contentAlignment = Alignment.Center,
    ) {
        val r = (FlowLayout.PORT_RADIUS * 2).dp
        Box(
            Modifier
                .size(r)
                .clip(CircleShape)
                .background(if (filled) color else MaterialTheme.colorScheme.surface)
                .border(2.5.dp, color, CircleShape),
        )
    }
}
