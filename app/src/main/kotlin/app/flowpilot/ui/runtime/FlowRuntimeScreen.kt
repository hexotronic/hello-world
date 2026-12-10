package app.flowpilot.ui.runtime

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flowpilot.R
import app.flowpilot.editor.EditorColors
import app.flowpilot.editor.FiberActivity
import app.flowpilot.editor.FlowLayout
import app.flowpilot.editor.FlowchartCanvas
import app.flowpilot.editor.Pt
import app.flowpilot.editor.rememberViewportState
import app.flowpilot.editor.style.Neon
import app.flowpilot.editor.style.NeonButton
import app.flowpilot.editor.style.NeonDivider
import app.flowpilot.editor.style.neonCanvas
import app.flowpilot.editor.style.neonShape
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.FiberInfo
import app.flowpilot.ui.common.TerminalLine
import app.flowpilot.ui.common.TerminalText
import app.flowpilot.ui.common.colorizeLog

@Composable
fun FlowRuntimeRoute(viewModel: FlowRuntimeViewModel, registry: BlockRegistry, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it) } }
    FlowRuntimeScreen(
        state = state,
        registry = registry,
        snackbar = snackbar,
        onBack = onBack,
        onStart = viewModel::start,
        onStop = viewModel::stop,
        onSelect = viewModel::select,
        onToggleBreakpoint = viewModel::toggleBreakpoint,
        onStepMode = viewModel::setStepMode,
        onStep = viewModel::step,
        onContinue = viewModel::resume,
        onStopFiber = viewModel::stopFiber,
    )
}

/**
 * Runtime view: the flowchart (read-only) with the running fibers, a fiber selector, the debugger
 * bar and the variables/log of the selected fiber. Tapping a block toggles a breakpoint.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowRuntimeScreen(
    state: RuntimeState,
    registry: BlockRegistry,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onSelect: (Long) -> Unit,
    onToggleBreakpoint: (Int) -> Unit,
    onStepMode: (Boolean) -> Unit,
    onStep: () -> Unit,
    onContinue: () -> Unit,
    onStopFiber: () -> Unit,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    initialTab: Int = 0,
) {
    val colors = MaterialTheme.colorScheme
    val viewport = rememberViewportState()
    val density = LocalDensity.current.density
    val selected = state.selected
    var tab by rememberSaveable { mutableIntStateOf(initialTab) }

    // follow the selected fiber through the flowchart
    LaunchedEffect(selected?.fiberId, selected?.blockId) {
        val block = selected?.let { state.flow?.block(it.blockId) } ?: return@LaunchedEffect
        if (viewport.viewSize != IntSize.Zero) {
            viewport.centerOn(
                Pt(block.x.toFloat() + FlowLayout.BLOCK_WIDTH / 2, block.y.toFloat() + FlowLayout.BLOCK_HEIGHT / 2),
                density,
            )
        }
    }

    Scaffold(
        modifier = Modifier.neonCanvas(),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Column {
                            Text(stringResource(R.string.runtime_title), style = MaterialTheme.typography.titleLarge)
                            state.flow?.let {
                                Text(
                                    it.title,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.runtime_back))
                        }
                    },
                    actions = {
                        if (state.running) {
                            IconButton(onClick = onStop) {
                                Icon(Icons.Default.Stop, stringResource(R.string.runtime_stop), tint = colors.error)
                            }
                        } else {
                            IconButton(onClick = onStart, enabled = state.flow != null) {
                                Icon(Icons.Default.PlayArrow, stringResource(R.string.runtime_start), tint = colors.primary)
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                )
                NeonDivider()
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val chart = state.chart
                if (chart != null) {
                    FlowchartCanvas(
                        state = chart,
                        registry = registry,
                        viewport = viewport,
                        highlightedBlock = null,
                        onBlockClick = onToggleBreakpoint,
                        onBlockLongClick = onToggleBreakpoint,
                        onMoveBlock = { _, _, _ -> },
                        onConnect = { _, _, _ -> },
                        onDisconnect = { _, _ -> },
                        markers = state.markers,
                        breakpoints = state.breakpoints,
                        editable = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Text(
                    stringResource(R.string.runtime_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(8.dp)
                        .background(colors.background.copy(alpha = 0.7f))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
            NeonDivider()
            FiberChips(state.fibers, selected?.fiberId, onSelect)
            DebugBar(state, selected, onStepMode, onStep, onContinue, onStopFiber)
            SecondaryTabRow(selectedTabIndex = tab, containerColor = colors.background) {
                Tab(tab == 0, { tab = 0 }, text = { Text(stringResource(R.string.runtime_variables)) })
                Tab(tab == 1, { tab = 1 }, text = { Text(stringResource(R.string.runtime_log)) })
            }
            Box(Modifier.height(220.dp).fillMaxWidth().background(Neon.Terminal)) {
                if (tab == 0) VariableTable(state.variables, selected != null) else RuntimeLog(state.log)
            }
        }
    }
}

@Composable
private fun FiberChips(fibers: List<FiberInfo>, selectedId: Long?, onSelect: (Long) -> Unit) {
    val colors = MaterialTheme.colorScheme
    if (fibers.isEmpty()) {
        Text(
            stringResource(R.string.runtime_no_fibers),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
        return
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (fiber in fibers) {
            val activity = when {
                fiber.paused -> FiberActivity.PAUSED
                fiber.waiting -> FiberActivity.WAITING
                else -> FiberActivity.RUNNING
            }
            val color = EditorColors.activity(activity)
            val isSelected = fiber.fiberId == selectedId || (selectedId == null && fiber == fibers.first())
            val shape = neonShape(8.dp)
            Row(
                Modifier
                    .border(if (isSelected) 2.dp else 1.dp, color.copy(alpha = if (isSelected) 1f else 0.5f), shape)
                    .background(color.copy(alpha = if (isSelected) 0.18f else 0.06f), shape)
                    .clickable { onSelect(fiber.fiberId) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(8.dp).background(color, shape))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.runtime_fiber, fiber.fiberId, fiber.blockId),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelLarge,
                    color = color,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(
                        when (activity) {
                            FiberActivity.PAUSED -> R.string.runtime_paused
                            FiberActivity.WAITING -> R.string.runtime_waiting
                            FiberActivity.RUNNING -> R.string.runtime_running
                        },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DebugBar(
    state: RuntimeState,
    selected: FiberInfo?,
    onStepMode: (Boolean) -> Unit,
    onStep: () -> Unit,
    onContinue: () -> Unit,
    onStopFiber: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    // wraps onto a second line on narrow screens so every action stays visible
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = state.stepMode, onCheckedChange = onStepMode)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.runtime_step_mode), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(4.dp))
        }
        val paused = selected?.paused == true
        NeonButton(stringResource(R.string.runtime_step), onStep, icon = Icons.Default.SkipNext, enabled = paused, glow = paused)
        NeonButton(
            stringResource(R.string.runtime_continue),
            onContinue,
            color = colors.secondary,
            icon = Icons.Default.PlayArrow,
            enabled = state.fibers.any { it.paused } || state.stepMode,
            glow = false,
        )
        NeonButton(
            stringResource(R.string.runtime_stop_fiber),
            onStopFiber,
            color = colors.error,
            icon = Icons.Default.Stop,
            enabled = selected != null,
            glow = false,
        )
    }
}

@Composable
private fun VariableTable(rows: List<VariableRow>, hasFiber: Boolean) {
    if (rows.isEmpty()) {
        Text(
            if (hasFiber) stringResource(R.string.runtime_no_variables) else stringResource(R.string.runtime_no_fibers),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
        return
    }
    LazyColumn(Modifier.fillMaxSize().padding(vertical = 6.dp)) {
        items(rows, key = { it.name }) { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(
                    row.name,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = Neon.Cyan,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.width(120.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    row.type,
                    fontFamily = FontFamily.Monospace,
                    color = Neon.Magenta.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.width(84.dp),
                )
                Text(
                    row.value,
                    fontFamily = FontFamily.Monospace,
                    color = TerminalText,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun RuntimeLog(lines: List<String>) {
    val list = rememberLazyListState()
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) list.scrollToItem(lines.size - 1) }
    LazyColumn(Modifier.fillMaxSize().padding(vertical = 6.dp), state = list) {
        items(lines) { TerminalLine(colorizeLog(it), inset = 0.dp) }
    }
}

