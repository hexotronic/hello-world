package app.flowpilot.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flowpilot.R
import app.flowpilot.model.Flow

@Composable
fun FlowDetailRoute(
    viewModel: FlowDetailViewModel,
    onBack: () -> Unit,
    onEditFlowchart: () -> Unit,
    onOpenFlow: (String) -> Unit,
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
    FlowDetailScreen(
        state = state,
        snackbar = snackbar,
        onBack = onBack,
        onStart = viewModel::start,
        onStop = viewModel::stop,
        onClearLog = viewModel::clearLog,
        onEditFlowchart = onEditFlowchart,
        onSaveProperties = viewModel::saveProperties,
        onDuplicate = viewModel::duplicate,
        onDelete = { viewModel.delete(onBack) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlowDetailScreen(
    state: FlowDetailState,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onClearLog: () -> Unit,
    onEditFlowchart: () -> Unit,
    onSaveProperties: (String, String) -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var editProperties by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val flow = (state.content as? DetailContent.Ready)?.flow

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(flow?.title.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.detail_back))
                    }
                },
                actions = {
                    if (flow != null) {
                        IconButton(onClick = onEditFlowchart) {
                            Icon(Icons.Outlined.AccountTree, contentDescription = stringResource(R.string.detail_edit_flowchart))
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
        },
        snackbarHost = { SnackbarHost(snackbar) },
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
                is DetailContent.Ready -> DetailBody(content.flow, state, onStart, onStop, onEditFlowchart)
            }
        }
    }

    if (editProperties && flow != null) {
        PropertiesDialog(flow, onDismiss = { editProperties = false }) { t, d ->
            onSaveProperties(t, d)
            editProperties = false
        }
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
    onEditFlowchart: () -> Unit,
) {
    val running = state.runningFibers > 0
    val listState = rememberLazyListState()
    LaunchedEffect(state.log.size) {
        if (state.log.isNotEmpty()) listState.animateScrollToItem(state.log.size)
    }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (flow.description.isNotBlank()) {
                    Text(flow.description, style = MaterialTheme.typography.bodyLarge)
                }
                Text(
                    stringResource(R.string.detail_blocks, flow.blocks.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (running) {
                        Button(onClick = onStop) {
                            Icon(Icons.Default.Stop, null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.detail_stop))
                        }
                    } else {
                        Button(onClick = onStart) {
                            Icon(Icons.Default.PlayArrow, null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.detail_start))
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    FilledTonalButton(onClick = onEditFlowchart) {
                        Text(stringResource(R.string.detail_edit_flowchart))
                    }
                }
                Text(
                    if (running) stringResource(R.string.detail_running, state.runningFibers) else stringResource(R.string.detail_stopped),
                    color = if (running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(stringResource(R.string.detail_privileges), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.detail_no_privileges), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.detail_log), style = MaterialTheme.typography.titleSmall)
                if (state.log.isEmpty()) {
                    Text(
                        stringResource(R.string.detail_log_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        items(state.log) { line ->
            Text(
                line,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                softWrap = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(2.dp))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        item { Spacer(Modifier.padding(bottom = 24.dp)) }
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
