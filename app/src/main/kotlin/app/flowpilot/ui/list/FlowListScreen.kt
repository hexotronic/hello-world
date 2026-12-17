package app.flowpilot.ui.list

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ContentPaste
import app.flowpilot.ui.common.Clipboards
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import app.flowpilot.ui.common.FileTransfers
import app.flowpilot.ui.common.transferMessage
import kotlinx.coroutines.launch
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flowpilot.R
import app.flowpilot.editor.style.LocalNeon
import app.flowpilot.editor.style.NeonDivider
import app.flowpilot.editor.style.NeonFab
import app.flowpilot.editor.style.drawNeonDot
import app.flowpilot.editor.style.neonCanvas
import app.flowpilot.editor.style.neonGlow
import app.flowpilot.editor.style.neonRadioColors
import app.flowpilot.editor.style.neonShape
import app.flowpilot.editor.style.neonTextShadow

@Composable
fun FlowListRoute(
    onOpenFlow: (String) -> Unit,
    onFlowCreated: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAssistant: () -> Unit = {},
    viewModel: FlowListViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val message = try {
                    val result = viewModel.import(FileTransfers.readText(context, uri))
                    transferMessage(context, result, restored = false)
                } catch (e: Exception) {
                    context.getString(app.flowpilot.R.string.transfer_failed, e.message ?: e.toString())
                }
                snackbar.showSnackbar(message)
            }
        }
    }
    FlowListScreen(
        state = state,
        onQuery = viewModel::setQuery,
        onSort = viewModel::setSort,
        onOpenFlow = onOpenFlow,
        onCreate = { viewModel.create(onFlowCreated) },
        onOpenSettings = onOpenSettings,
        onOpenAssistant = onOpenAssistant,
        onImport = { importLauncher.launch(arrayOf("*/*")) },
        onCopyPrompt = { Clipboards.copy(context, "FlowPilot prompt", viewModel.aiPrompt()) },
        onPaste = {
            scope.launch {
                val text = Clipboards.read(context)
                if (text == null) {
                    snackbar.showSnackbar(context.getString(R.string.list_paste_empty))
                    return@launch
                }
                val message = try {
                    val (result, issues) = viewModel.paste(text)
                    val done = transferMessage(context, result, restored = false)
                    result.flows.firstOrNull()?.let { onOpenFlow(it.id) }
                    if (issues.isEmpty()) done else context.getString(R.string.list_paste_issues, done, issues.size, issues.first())
                } catch (e: Exception) {
                    context.getString(R.string.transfer_failed, e.message ?: e.toString())
                }
                snackbar.showSnackbar(message)
            }
        },
        snackbar = snackbar,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowListScreen(
    state: FlowListState,
    onQuery: (String) -> Unit,
    onSort: (FlowSort) -> Unit,
    onOpenFlow: (String) -> Unit,
    onCreate: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onOpenAssistant: () -> Unit = {},
    onImport: () -> Unit = {},
    onCopyPrompt: () -> Unit = {},
    onPaste: () -> Unit = {},
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
) {
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    var aiHelp by rememberSaveable { mutableStateOf(false) }
    if (aiHelp) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { aiHelp = false },
            title = { Text(stringResource(R.string.list_ai_title)) },
            text = { Text(stringResource(R.string.list_ai_steps)) },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { aiHelp = false }) { Text(stringResource(R.string.list_ai_ok)) } },
        )
    }
    var searching by rememberSaveable { mutableStateOf(state.query.isNotEmpty()) }
    var sortOpen by rememberSaveable { mutableStateOf(false) }
    val neon = LocalNeon.current

    Scaffold(
        modifier = Modifier.neonCanvas(),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        if (searching) {
                            TextField(
                                value = state.query,
                                onValueChange = onQuery,
                                placeholder = { Text(stringResource(R.string.list_search)) },
                                singleLine = true,
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                ),
                            )
                        } else {
                            Text(
                                stringResource(R.string.list_title),
                                style = MaterialTheme.typography.titleLarge.copy(
                                    shadow = neonTextShadow(MaterialTheme.colorScheme.primary, neon.glow * 0.6f),
                                ),
                            )
                        }
                    },
                    actions = {
                        if (searching) {
                            IconButton(onClick = { searching = false; onQuery("") }) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.list_close_search))
                            }
                        } else {
                            IconButton(onClick = { searching = true }) {
                                Icon(Icons.Default.Search, contentDescription = stringResource(R.string.list_search))
                            }
                        }
                        Box {
                            IconButton(onClick = { sortOpen = true }) {
                                Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = stringResource(R.string.list_sort))
                            }
                            DropdownMenu(expanded = sortOpen, onDismissRequest = { sortOpen = false }) {
                                for ((sort, label) in listOf(
                                    FlowSort.TITLE to R.string.list_sort_title,
                                    FlowSort.MODIFIED to R.string.list_sort_modified,
                                    FlowSort.CREATED to R.string.list_sort_created,
                                )) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(label)) },
                                        leadingIcon = { RadioButton(selected = state.sort == sort, onClick = null, colors = neonRadioColors()) },
                                        onClick = { sortOpen = false; onSort(sort) },
                                    )
                                }
                            }
                        }
                        IconButton(onClick = onOpenAssistant) {
                            Icon(Icons.Outlined.AutoAwesome, contentDescription = stringResource(R.string.assistant_title))
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.settings_open))
                        }
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.list_more))
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.list_import)) },
                                    leadingIcon = { Icon(Icons.Outlined.FileOpen, null) },
                                    onClick = { menuOpen = false; onImport() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.list_ai_build)) },
                                    leadingIcon = { Icon(Icons.Outlined.AutoAwesome, null) },
                                    onClick = { menuOpen = false; onCopyPrompt(); aiHelp = true },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.list_paste)) },
                                    leadingIcon = { Icon(Icons.Outlined.ContentPaste, null) },
                                    onClick = { menuOpen = false; onPaste() },
                                )
                            }
                        }
                    },
                )
                NeonDivider()
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            NeonFab(Icons.Default.Add, stringResource(R.string.list_new_flow), onClick = onCreate)
        },
    ) { padding ->
        when {
            state.loading -> Unit
            state.items.isEmpty() -> Box(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (state.totalCount == 0) stringResource(R.string.list_empty)
                    else stringResource(R.string.list_no_match, state.query),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 104.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(padding),
            ) {
                items(state.items, key = { it.summary.id }) { item ->
                    FlowCard(item) { onOpenFlow(item.summary.id) }
                }
            }
        }
    }
}

/** One flow as a cut-corner card; running flows glow and show a pulsing status light. */
@Composable
private fun FlowCard(item: FlowListItem, onClick: () -> Unit) {
    val neon = LocalNeon.current
    val colors = MaterialTheme.colorScheme
    val running = item.runningFibers > 0
    val accent = if (running) colors.primary else colors.outline
    val shape = neonShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .neonGlow(colors.primary, shape, if (running) neon.glow * 0.8f else 0f, 10.dp)
            .clip(shape)
            .background(colors.surfaceContainer)
            .border(1.dp, accent.copy(alpha = if (running) 0.9f else 0.7f), shape)
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val iconShape = neonShape(8.dp)
        val iconColor = if (running) colors.primary else colors.secondary
        Box(
            Modifier
                .size(44.dp)
                .clip(iconShape)
                .background(iconColor.copy(alpha = 0.12f))
                .border(1.dp, iconColor.copy(alpha = 0.6f), iconShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.AccountTree, contentDescription = null, tint = iconColor)
        }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(
                item.summary.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            when {
                running -> Text(
                    stringResource(R.string.list_running, item.runningFibers).uppercase(),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        shadow = neonTextShadow(colors.primary, neon.glow * 0.7f),
                    ),
                    color = colors.primary,
                    modifier = Modifier.padding(top = 2.dp),
                )
                item.summary.description.isNotBlank() -> Text(
                    item.summary.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (running) StatusLight(colors.primary)
    }
}

/** Small pulsing neon light. */
@Composable
fun StatusLight(color: Color, modifier: Modifier = Modifier) {
    val neon = LocalNeon.current
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 0.5f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "pulse",
    )
    val hole = MaterialTheme.colorScheme.background
    Box(
        modifier
            .size(20.dp)
            .drawBehind { drawNeonDot(center, 4.dp.toPx(), color, neon.glow * pulse, filled = true, hole = hole) },
    )
}
