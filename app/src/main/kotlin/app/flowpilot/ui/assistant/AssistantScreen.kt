package app.flowpilot.ui.assistant

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TriStateCheckbox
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.flowpilot.R
import app.flowpilot.assistant.AssistantModel
import app.flowpilot.assistant.AssistantSettings
import app.flowpilot.data.FlowRepository
import app.flowpilot.editor.style.neonCanvas
import app.flowpilot.engine.Assistant
import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.ChatEntry
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LlmChat
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** State of the assistant screen. */
data class AssistantUiState(
    val entries: List<ChatEntry> = emptyList(),
    val busy: Boolean = false,
    val status: String? = null,
    val importProgress: Float? = null,
)

@HiltViewModel
class AssistantViewModel @Inject constructor(
    private val model: AssistantModel,
    val settings: AssistantSettings,
    val registry: BlockRegistry,
    engine: FlowEngine,
    repository: FlowRepository,
) : ViewModel() {
    private val assistant = Assistant(
        registry, engine,
        allowed = { settings.state.value.allowed },
        saveFlow = { flow -> repository.save(flow.copy(id = repository.freshId(), createdAt = null)) },
    )
    private var chat: LlmChat? = null
    private val _state = MutableStateFlow(AssistantUiState())
    val state: StateFlow<AssistantUiState> = _state.asStateFlow()

    fun send(text: String) {
        if (text.isBlank() || _state.value.busy) return
        _state.update { it.copy(entries = it.entries + ChatEntry(ChatEntry.Role.USER, text.trim()), busy = true, status = null) }
        viewModelScope.launch {
            try {
                val current = chat ?: run {
                    _state.update { it.copy(status = "Loading the model …") }
                    model.newChat(assistant.systemPrompt(), assistant.examples()).also { chat = it }
                }
                _state.update { it.copy(status = "Thinking …") }
                assistant.ask(current, text.trim()) { entry -> _state.update { it.copy(entries = it.entries + entry) } }
                _state.update { it.copy(busy = false, status = null) }
            } catch (e: CancellationException) {
                _state.update { it.copy(busy = false, status = "Stopped.") }
                throw e
            } catch (e: Throwable) {
                // a full context window or a broken engine: the next message starts a fresh chat
                chat?.close()
                chat = null
                val full = (e.message ?: "").contains("RESOURCE_EXHAUSTED") || (e.message ?: "").contains("context", ignoreCase = true)
                val message = if (full) "The conversation got too long for the model; your next message starts a new chat." else e.message ?: e.javaClass.simpleName
                _state.update { it.copy(busy = false, status = message) }
            }
        }.also { running = it }
    }

    private var running: kotlinx.coroutines.Job? = null

    /** Stops the current answer; the model may finish its sentence in the background. */
    fun stop() {
        running?.cancel()
        chat?.close()
        chat = null
    }

    fun setServer(url: String, model: String) {
        settings.setServer(url, model)
        newChat()
    }

    /** A new conversation: also picks up changed block permissions. */
    fun newChat() {
        chat?.close()
        chat = null
        _state.value = AssistantUiState()
    }

    fun importModel(uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(importProgress = 0f) }
            val message = try {
                newChat()
                model.unload()
                "Model ${settings.importModel(uri) { p -> _state.update { it.copy(importProgress = p) } }} ready"
            } catch (e: Exception) {
                e.message ?: e.toString()
            }
            _state.update { it.copy(importProgress = null, status = message) }
        }
    }

    fun setAllowed(types: Set<String>) {
        settings.setAllowed(types)
        newChat()
    }

    override fun onCleared() {
        chat?.close()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantRoute(viewModel: AssistantViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.state.collectAsStateWithLifecycle()
    var input by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var permissions by rememberSaveable { mutableStateOf(false) }
    var serverDialog by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::importModel) }
    val list = rememberLazyListState()
    LaunchedEffect(state.entries.size) { if (state.entries.isNotEmpty()) list.animateScrollToItem(state.entries.lastIndex) }

    Scaffold(
        modifier = Modifier.neonCanvas(),
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.assistant_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.assistant_back)) } },
                actions = {
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.assistant_menu)) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.assistant_pick_model)) }, onClick = { menu = false; picker.launch(arrayOf("*/*")) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.assistant_server)) }, onClick = { menu = false; serverDialog = true })
                            DropdownMenuItem(text = { Text(stringResource(R.string.assistant_blocks, settings.allowed.size)) }, onClick = { menu = false; permissions = true })
                            DropdownMenuItem(
                                text = { Text(stringResource(if (settings.gpu) R.string.assistant_gpu_on else R.string.assistant_gpu_off)) },
                                onClick = { menu = false; viewModel.settings.setGpu(!settings.gpu); viewModel.newChat() },
                            )
                            DropdownMenuItem(text = { Text(stringResource(R.string.assistant_new_chat)) }, onClick = { menu = false; viewModel.newChat() })
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            state.importProgress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
            val source = settings.serverUrl?.let { "${settings.serverModel.ifBlank { "server" }} @ $it" } ?: settings.modelName
            val hint = when {
                source == null -> stringResource(R.string.assistant_no_model)
                settings.allowed.isEmpty() -> stringResource(R.string.assistant_no_blocks, source)
                else -> stringResource(R.string.assistant_ready, source, settings.allowed.size)
            }
            LazyColumn(
                state = list,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item { Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp)) }
                items(state.entries) { entry -> ChatBubble(entry) }
            }
            state.status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 12.dp)) }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text(stringResource(R.string.assistant_input)) },
                    modifier = Modifier.weight(1f).heightIn(max = 160.dp),
                )
                if (state.busy) {
                    IconButton(onClick = viewModel::stop) { Icon(Icons.Default.Stop, stringResource(R.string.assistant_stop)) }
                } else {
                    IconButton(
                        onClick = { viewModel.send(input); input = "" },
                        enabled = input.isNotBlank() && settings.ready,
                    ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.assistant_send)) }
                }
            }
        }
    }
    if (serverDialog) {
        var url by rememberSaveable { mutableStateOf(settings.serverUrl.orEmpty()) }
        var name by rememberSaveable { mutableStateOf(settings.serverModel) }
        AlertDialog(
            onDismissRequest = { serverDialog = false },
            title = { Text(stringResource(R.string.assistant_server)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.assistant_server_help), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text(stringResource(R.string.assistant_server_url)) }, singleLine = true)
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.assistant_server_model)) }, singleLine = true)
                }
            },
            confirmButton = { TextButton(onClick = { viewModel.setServer(url, name); serverDialog = false }) { Text(stringResource(R.string.assistant_save)) } },
            dismissButton = { TextButton(onClick = { viewModel.setServer("", ""); serverDialog = false }) { Text(stringResource(R.string.assistant_use_phone)) } },
        )
    }
    if (permissions) {
        BlockPermissionsDialog(viewModel.registry, settings.allowed, onDismiss = { permissions = false }) {
            viewModel.setAllowed(it)
            permissions = false
        }
    }
}

@Composable
private fun ChatBubble(entry: ChatEntry) {
    val colors = MaterialTheme.colorScheme
    val (background, align) = when (entry.role) {
        ChatEntry.Role.USER -> colors.primaryContainer to Alignment.End
        ChatEntry.Role.ASSISTANT -> colors.surfaceVariant to Alignment.Start
        ChatEntry.Role.TOOL -> Color.Transparent to Alignment.Start
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = align) {
        Text(
            entry.text,
            style = if (entry.role == ChatEntry.Role.TOOL) MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyMedium,
            color = if (entry.role == ChatEntry.Role.TOOL) colors.onSurfaceVariant else colors.onSurface,
            modifier = Modifier.background(background, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/** Settings → which blocks the assistant may run, by category (RESEARCH §56). */
@Composable
private fun BlockPermissionsDialog(registry: BlockRegistry, allowed: Set<String>, onDismiss: () -> Unit, onSave: (Set<String>) -> Unit) {
    var chosen by remember { mutableStateOf(allowed) }
    var open by remember { mutableStateOf<BlockCategory?>(null) }
    val groups = remember(registry) { registry.byCategory().toSortedMap(compareBy { it.ordinal }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.assistant_blocks_title)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                item { Text(stringResource(R.string.assistant_blocks_help), style = MaterialTheme.typography.bodySmall) }
                for ((category, blocks) in groups) {
                    val ids = blocks.map { it.typeId }.toSet()
                    val count = ids.count { it in chosen }
                    item(key = category.name) {
                        Row(Modifier.fillMaxWidth().clickable { open = if (open == category) null else category }, verticalAlignment = Alignment.CenterVertically) {
                            TriStateCheckbox(
                                state = when (count) { 0 -> ToggleableState.Off; ids.size -> ToggleableState.On; else -> ToggleableState.Indeterminate },
                                onClick = { chosen = if (count == ids.size) chosen - ids else chosen + ids },
                            )
                            Text("${category.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }} ($count/${ids.size})", modifier = Modifier.weight(1f))
                            Text(if (open == category) "▲" else "▼")
                        }
                    }
                    if (open == category) {
                        items(blocks, key = { it.typeId }) { def ->
                            Row(Modifier.fillMaxWidth().padding(start = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = def.typeId in chosen, onCheckedChange = { on -> chosen = if (on) chosen + def.typeId else chosen - def.typeId })
                                Text(def.displayName, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        item { HorizontalDivider() }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(chosen) }) { Text(stringResource(R.string.assistant_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.assistant_cancel)) } },
    )
}
