package app.flowpilot.ui.detail

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Switch
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.flowpilot.ui.common.TerminalLinePadding
import kotlinx.coroutines.flow.drop
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import app.flowpilot.engine.StartingPoints
import app.flowpilot.engine.StartingPoint
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import app.flowpilot.data.FlowTransfer
import app.flowpilot.ui.common.FileTransfers
import kotlinx.coroutines.launch
import app.flowpilot.R
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.sp
import app.flowpilot.editor.style.LocalNeon
import app.flowpilot.editor.style.NeonButton
import app.flowpilot.editor.style.NeonDivider
import app.flowpilot.editor.style.NeonFab
import app.flowpilot.editor.style.neonCanvas
import app.flowpilot.runtime.Privileges
import app.flowpilot.ui.common.PrivilegeList
import app.flowpilot.ui.common.TerminalEdge
import app.flowpilot.ui.common.TerminalLine
import app.flowpilot.ui.common.colorizeLog
import app.flowpilot.ui.common.formatBytes
import app.flowpilot.editor.style.NeonSectionTitle
import app.flowpilot.editor.style.neonTextShadow
import app.flowpilot.ui.list.StatusLight
import app.flowpilot.model.Flow

@Composable
fun FlowDetailRoute(
    viewModel: FlowDetailViewModel,
    onBack: () -> Unit,
    onEditFlowchart: () -> Unit,
    onOpenFlow: (String) -> Unit,
    onOpenRuntime: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            when (message) {
                is DetailMessage.StartFailed -> snackbar.showSnackbar(message.reason)
                is DetailMessage.Duplicated -> onOpenFlow(message.newFlowId)
            }
        }
    }
    val scope = rememberCoroutineScope()
    val shareTitle = stringResource(R.string.detail_share)
    val exported = stringResource(R.string.detail_exported)
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(FlowTransfer.MIME)) { uri ->
        val file = viewModel.exportFile() ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            scope.launch {
                val message = runCatching { FileTransfers.writeText(context, uri, file.second) }
                    .fold({ exported }, { it.message ?: it.toString() })
                snackbar.showSnackbar(message)
            }
        }
    }
    FlowDetailScreen(
        state = state,
        snackbar = snackbar,
        onBack = onBack,
        onStart = viewModel::start,
        onStop = viewModel::stop,
        onClearLog = viewModel::clearLog,
        onLogOn = viewModel::setLogOn,
        onEditFlowchart = onEditFlowchart,
        onSaveProperties = viewModel::saveProperties,
        onDuplicate = viewModel::duplicate,
        onDelete = { viewModel.delete(onBack) },
        onOpenRuntime = onOpenRuntime,
        onShare = {
            viewModel.exportFile()?.let { (name, text) ->
                scope.launch {
                    runCatching { FileTransfers.share(context, name, text, shareTitle) }
                        .onFailure { snackbar.showSnackbar(it.message ?: it.toString()) }
                }
            }
        },
        onExport = { viewModel.exportFile()?.let { exportLauncher.launch(it.first) } },
        onCopy = {
            viewModel.exportFile()?.let { (_, text) ->
                app.flowpilot.ui.common.Clipboards.copy(context, "FlowPilot flow", text)
                scope.launch { snackbar.showSnackbar(context.getString(R.string.detail_copied)) }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowDetailScreen(
    state: FlowDetailState,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    /** Starts at the given Flow beginning; null = the lowest numbered one. */
    onStart: (Int?) -> Unit,
    onStop: () -> Unit,
    onClearLog: () -> Unit,
    onEditFlowchart: () -> Unit,
    onSaveProperties: (String, String) -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onOpenRuntime: () -> Unit = {},
    showPrivileges: Boolean = true,
    onShare: () -> Unit = {},
    onExport: () -> Unit = {},
    onCopy: () -> Unit = {},
    onLogOn: (Boolean) -> Unit = {},
) {
    var menuOpen by remember { mutableStateOf(false) }
    var editProperties by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var pickStart by rememberSaveable { mutableStateOf(false) }
    val flow = (state.content as? DetailContent.Ready)?.flow
    // Start: with more than one listed starting point the user picks one, as in Automate.
    val start: () -> Unit = {
        val points = flow?.let(StartingPoints::of).orEmpty()
        if (points.size > 1) pickStart = true else onStart(points.singleOrNull()?.blockId)
    }

    Scaffold(
        modifier = Modifier.neonCanvas(),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Text(
                            flow?.title.orEmpty(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleLarge.copy(
                                shadow = neonTextShadow(MaterialTheme.colorScheme.primary, LocalNeon.current.glow * 0.6f),
                            ),
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.detail_back))
                        }
                    },
                    actions = {
                        if (flow != null) {
                            // as in Automate's flow details toolbar (V1, V7)
                            IconButton(onClick = onShare) {
                                Icon(Icons.Default.Share, contentDescription = stringResource(R.string.detail_share))
                            }
                            IconButton(onClick = onOpenRuntime) {
                                Icon(Icons.Outlined.BugReport, contentDescription = stringResource(R.string.detail_runtime))
                            }
                            Box {
                                IconButton(onClick = { menuOpen = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.detail_more))
                                }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.detail_edit_properties)) },
                                        leadingIcon = { Icon(Icons.Default.Edit, null) },
                                        onClick = { menuOpen = false; editProperties = true },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.detail_duplicate)) },
                                        leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                                        onClick = { menuOpen = false; onDuplicate() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.detail_export)) },
                                        leadingIcon = { Icon(Icons.Outlined.SaveAlt, null) },
                                        onClick = { menuOpen = false; onExport() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.detail_copy_ai)) },
                                        leadingIcon = { Icon(Icons.Outlined.AutoAwesome, null) },
                                        onClick = { menuOpen = false; onCopy() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.detail_clear_log)) },
                                        leadingIcon = { Icon(Icons.Outlined.ClearAll, null) },
                                        onClick = { menuOpen = false; onClearLog() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.detail_delete)) },
                                        leadingIcon = { Icon(Icons.Default.Delete, null) },
                                        onClick = { menuOpen = false; confirmDelete = true },
                                    )
                                }
                            }
                        }
                    },
                )
                NeonDivider()
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            // as in Automate: the pencil opens the flowchart editor
            if (flow != null) NeonFab(Icons.Default.Edit, stringResource(R.string.detail_edit_flowchart), onClick = onEditFlowchart)
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (val content = state.content) {
                DetailContent.Loading -> Text(stringResource(R.string.loading), Modifier.padding(16.dp))
                DetailContent.Missing -> Text(stringResource(R.string.not_found), Modifier.padding(16.dp))
                is DetailContent.Broken -> Text(
                    stringResource(R.string.detail_broken, content.message),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(16.dp),
                )
                is DetailContent.Ready -> DetailBody(content.flow, state, start, onStop, onOpenRuntime, showPrivileges, onClearLog, onLogOn)
            }
        }
    }

    if (editProperties && flow != null) {
        PropertiesDialog(flow, onDismiss = { editProperties = false }) { t, d ->
            onSaveProperties(t, d)
            editProperties = false
        }
    }
    if (pickStart && flow != null) {
        StartingPointsDialog(
            flow = flow,
            points = StartingPoints.of(flow),
            onPick = { pickStart = false; onStart(it) },
            onDismiss = { pickStart = false },
        )
    }
    if (confirmDelete && flow != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.detail_delete_title)) },
            text = { Text(stringResource(R.string.detail_delete_text, flow.title)) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }) { Text(stringResource(R.string.detail_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun DetailBody(
    flow: Flow,
    state: FlowDetailState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenRuntime: () -> Unit,
    showPrivileges: Boolean,
    onClearLog: () -> Unit,
    onLogOn: (Boolean) -> Unit,
) {
    val running = state.runningFibers > 0
    val colors = MaterialTheme.colorScheme
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (flow.description.isNotBlank()) {
                    Text(flow.description, style = MaterialTheme.typography.bodyLarge)
                }
                Text(
                    stringResource(R.string.detail_blocks, flow.blocks.size).uppercase(),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace, letterSpacing = 1.sp),
                    color = colors.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    if (running) {
                        NeonButton(stringResource(R.string.detail_stop), onStop, color = colors.error, icon = Icons.Default.Stop)
                    } else {
                        NeonButton(stringResource(R.string.detail_start), onStart, icon = Icons.Default.PlayArrow)
                    }
                    Spacer(Modifier.width(12.dp))
                    NeonButton(
                        stringResource(R.string.detail_runtime),
                        onOpenRuntime,
                        color = colors.secondary,
                        icon = Icons.Outlined.BugReport,
                        glow = false,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (running) StatusLight(colors.primary)
                    Text(
                        (if (running) stringResource(R.string.detail_running, state.runningFibers) else stringResource(R.string.detail_stopped)).uppercase(),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 1.sp,
                            shadow = if (running) neonTextShadow(colors.primary, LocalNeon.current.glow * 0.7f) else null,
                        ),
                        color = if (running) colors.primary else colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = if (running) 6.dp else 0.dp),
                    )
                }
                NeonSectionTitle(stringResource(R.string.detail_privileges))
                if (showPrivileges) PrivilegeList(state.privileges)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    NeonSectionTitle(stringResource(R.string.detail_log_size, formatBytes(state.logBytes)), Modifier.weight(1f))
                    val switchLabel = stringResource(R.string.detail_log_switch)
                    Switch(
                        checked = state.logOn,
                        onCheckedChange = onLogOn,
                        modifier = Modifier.padding(horizontal = 8.dp).semantics { contentDescription = switchLabel },
                    )
                    IconButton(onClick = onClearLog, enabled = state.log.isNotEmpty()) {
                        Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.detail_clear_log))
                    }
                }
            }
        }
        item { TerminalEdge(top = true) }
        item { LogWindow(state.log) }
        item {
            TerminalLine(
                AnnotatedString(
                    when {
                        !state.logOn -> "> " + stringResource(R.string.detail_log_off)
                        state.log.isEmpty() -> "> " + stringResource(R.string.detail_log_empty)
                        else -> "> _"
                    },
                ),
                dim = true,
            )
        }
        item { TerminalEdge(top = false) }
        item { Spacer(Modifier.padding(bottom = 88.dp)) }
    }
}

/** Lines visible at once; older ones are reached by scrolling. */
private const val LOG_WINDOW_LINES = 15

/** The log in a window of its own. It follows new lines unless the user has scrolled up to read. */
@Composable
private fun LogWindow(log: List<String>) {
    if (log.isEmpty()) return
    val list = rememberLazyListState(initialFirstVisibleItemIndex = log.lastIndex)
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(list) {
        // only a finished scroll decides, not the moment in which new lines are added below
        snapshotFlow { list.isScrollInProgress }.drop(1).collect { scrolling -> if (!scrolling) follow = !list.canScrollForward }
    }
    // the newest line, not the count: a full log keeps its length
    LaunchedEffect(log) { if (follow && !list.isScrollInProgress) list.scrollToItem(log.lastIndex) }
    val lineHeight = with(LocalDensity.current) { MaterialTheme.typography.bodySmall.lineHeight.toDp() } + TerminalLinePadding * 2
    LazyColumn(state = list, modifier = Modifier.fillMaxWidth().heightIn(max = lineHeight * LOG_WINDOW_LINES)) {
        items(log) { line -> TerminalLine(colorizeLog(line)) }
    }
}

@Composable
private fun PropertiesDialog(flow: Flow, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var title by rememberSaveable { mutableStateOf(flow.title) }
    var description by rememberSaveable { mutableStateOf(flow.description) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.detail_edit_properties)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it }, singleLine = true, label = { Text("Title") })
                OutlinedTextField(value = description, onValueChange = { description = it }, minLines = 3, label = { Text("Description") })
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank(), onClick = { onSave(title.trim(), description.trim()) }) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/** List of starting points: one row per listed Flow beginning; an untitled one shows the flow title. */
@Composable
internal fun StartingPointsDialog(
    flow: Flow,
    points: List<StartingPoint>,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.detail_starting_points)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (point in points) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onPick(point.blockId) }
                            .padding(vertical = 10.dp),
                    ) {
                        Text(point.title ?: flow.title, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.detail_starting_point_block, point.blockId),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}
