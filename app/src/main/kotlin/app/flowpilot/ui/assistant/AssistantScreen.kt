package app.flowpilot.ui.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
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
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.flowpilot.R
import app.flowpilot.assistant.AssistantModel
import app.flowpilot.assistant.AssistantSettings
import app.flowpilot.assistant.VoiceSettings
import app.flowpilot.blocks.AudioFocus
import app.flowpilot.blocks.AudioHost
import app.flowpilot.blocks.AudioStream
import app.flowpilot.blocks.DocumentText
import app.flowpilot.blocks.MediaHost
import app.flowpilot.blocks.SpeechRecognitionSpec
import app.flowpilot.blocks.SpeechSpec
import app.flowpilot.blocks.VoiceModels
import app.flowpilot.data.FlowRepository
import app.flowpilot.editor.style.neonCanvas
import app.flowpilot.engine.Assistant
import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.ChatEntry
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.LlmChat
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** State of the assistant screen. */
data class AssistantUiState(
    val entries: List<ChatEntry> = emptyList(),
    val busy: Boolean = false,
    val status: String? = null,
    /** Name of the document the questions are about. */
    val document: String? = null,
)

@HiltViewModel
class AssistantViewModel @Inject constructor(
    private val model: AssistantModel,
    val settings: AssistantSettings,
    val registry: BlockRegistry,
    engine: FlowEngine,
    repository: FlowRepository,
    @param:ApplicationContext private val context: Context,
    private val audio: AudioHost,
    private val media: MediaHost,
    val voices: VoiceSettings,
) : ViewModel() {
    private val assistant = Assistant(
        registry, engine,
        allowed = { settings.state.value.allowed },
        saveFlow = { flow -> repository.save(flow.copy(id = repository.freshId(), createdAt = null)) },
    )
    private var chat: LlmChat? = null
    private val _state = MutableStateFlow(AssistantUiState())
    val state: StateFlow<AssistantUiState> = _state.asStateFlow()

    private var documentText: String? = null

    /** Reads the document [uri]; the next questions are about it. */
    fun attach(uri: Uri) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, status = "Reading the document …") }
        launch {
            val copy = File.createTempFile("document", null, context.cacheDir)
            try {
                val name = withContext(Dispatchers.IO) {
                    // the file reader needs a file, a picked document is only a stream
                    (context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("The file can't be opened")).use { input ->
                        copy.outputStream().use { input.copyTo(it) }
                    }
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "Document"
                }
                documentText = withContext(Dispatchers.IO) { DocumentText.read(copy, name) { media.pdfText(it) } }
                _state.update { it.copy(document = name) }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { copy.delete() }
            }
        }
    }

    fun detach() {
        documentText = null
        _state.update { it.copy(document = null) }
    }

    /** Listens to a question and sends it. */
    fun listen() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, status = "Listening …") }
        launch {
            val heard = media.recognizeSpeech(SpeechRecognitionSpec(null, webSearch = false, formatting = true, silenceMillis = null, offline = false)).firstOrNull()?.text
            if (heard.isNullOrBlank()) throw IllegalStateException("Nothing understood")
            answer(heard)
        }
    }

    /** Reads the attached document aloud. */
    fun readDocument() {
        val text = documentText ?: return
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, status = "Reading aloud …") }
        launch { say(text) }
    }

    private suspend fun say(text: String) {
        val engine = if (voices.state.value.model != null) VoiceModels.PREFIX else null
        DocumentText.chunks(DocumentText.speakable(text)).forEach {
            audio.speak(SPEECH_KEY, SpeechSpec(it, 1.0, null, engine, offline = false, stream = AudioStream.MUSIC, focus = AudioFocus.TRANSIENT), wait = true)
        }
    }

    fun send(text: String) {
        if (text.isBlank() || _state.value.busy) return
        _state.update { it.copy(busy = true, status = null) }
        launch { answer(text) }
    }

    private suspend fun answer(text: String) {
        _state.update { it.copy(entries = it.entries + ChatEntry(ChatEntry.Role.USER, text.trim()), status = "Thinking …") }
        val reply = try {
            coroutineScope {
                val loading = launch { model.memory.loading.collect { on -> _state.update { it.copy(status = if (on) "Loading the model …" else "Thinking …") } } }
                val current = chat ?: model.newChat(assistant.systemPrompt(), assistant.examples()).also { chat = it }
                val document = documentText?.let { DocumentText.passages(it, text, DOCUMENT_CHARS) }
                assistant.ask(current, text.trim(), document) { entry -> _state.update { it.copy(entries = it.entries + entry) } }.also { loading.cancel() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // a full context window or a broken engine: the next message starts a fresh chat
            chat?.close()
            chat = null
            val full = (e.message ?: "").contains("RESOURCE_EXHAUSTED") || (e.message ?: "").contains("context", ignoreCase = true)
            throw if (full) IllegalStateException("The conversation got too long for the model; your next message starts a new chat.") else e
        }
        if (voices.state.value.speakAnswers) {
            _state.update { it.copy(status = "Speaking …") }
            say(reply)
        }
    }

    /** Runs [work]; the screen is busy until it ends, its failure becomes the status. */
    private fun launch(work: suspend () -> Unit) {
        running = viewModelScope.launch {
            try {
                work()
                _state.update { it.copy(busy = false, status = null) }
            } catch (e: CancellationException) {
                _state.update { it.copy(busy = false, status = "Stopped.") }
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(busy = false, status = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    private var running: kotlinx.coroutines.Job? = null

    /** Stops the answer or the speech; the conversation goes on with the next message. */
    fun stop() {
        running?.cancel()
        audio.stopSpeech(SPEECH_KEY)
    }

    private var usedModel: Triple<String?, String?, String>? = null

    /** Starts a new chat if the chosen model isn't the one of the conversation. */
    fun modelChanged() {
        val now = settings.state.value.let { Triple(it.modelName, it.serverUrl, it.serverModel) }
        if (usedModel != null && usedModel != now) newChat()
        usedModel = now
    }

    /** A new conversation: also picks up changed block permissions. */
    fun newChat() {
        stop()
        chat?.close()
        chat = null
        documentText = null
        _state.value = AssistantUiState()
    }

    fun setAllowed(types: Set<String>) {
        settings.setAllowed(types)
        newChat()
    }

    override fun onCleared() {
        audio.stopSpeech(SPEECH_KEY)
        chat?.close()
    }

    private companion object {
        const val SPEECH_KEY = "assistant"

        /** Less than in the AI blocks: every question of the conversation brings its passages along. */
        const val DOCUMENT_CHARS = 3_000
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantRoute(viewModel: AssistantViewModel, onBack: () -> Unit, onModels: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.state.collectAsStateWithLifecycle()
    var input by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var permissions by rememberSaveable { mutableStateOf(false) }
    // another model was chosen: the open conversation belongs to the old one
    LaunchedEffect(settings.modelName, settings.serverUrl, settings.serverModel) { viewModel.modelChanged() }
    val voices by viewModel.voices.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::attach) }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) viewModel.listen() }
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
                    IconButton(onClick = { viewModel.voices.setSpeakAnswers(!voices.speakAnswers) }) {
                        Icon(
                            if (voices.speakAnswers) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                            stringResource(if (voices.speakAnswers) R.string.assistant_speak_on else R.string.assistant_speak_off),
                        )
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.assistant_menu)) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.assistant_models)) }, onClick = { menu = false; onModels() })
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
            val source = settings.serverUrl?.let { "${settings.serverModel.ifBlank { "server" }} @ $it" } ?: settings.modelName?.substringAfterLast('~')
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
                if (source == null) item { Button(onClick = onModels) { Text(stringResource(R.string.assistant_get_model)) } }
                items(state.entries) { entry -> ChatBubble(entry) }
            }
            state.status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 12.dp)) }
            state.document?.let { name ->
                Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    InputChip(
                        selected = true, onClick = viewModel::detach, modifier = Modifier.weight(1f, fill = false),
                        label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingIcon = { Icon(Icons.Default.Close, stringResource(R.string.assistant_detach)) },
                    )
                    TextButton(onClick = viewModel::readDocument, enabled = !state.busy) { Text(stringResource(R.string.assistant_read)) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !state.busy) { Icon(Icons.Default.AttachFile, stringResource(R.string.assistant_attach)) }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text(stringResource(R.string.assistant_input)) },
                    modifier = Modifier.weight(1f).heightIn(max = 160.dp),
                )
                if (state.busy) {
                    IconButton(onClick = viewModel::stop) { Icon(Icons.Default.Stop, stringResource(R.string.assistant_stop)) }
                } else if (input.isBlank()) {
                    IconButton(
                        onClick = {
                            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) viewModel.listen()
                            else microphone.launch(Manifest.permission.RECORD_AUDIO)
                        },
                        enabled = settings.ready,
                    ) { Icon(Icons.Default.Mic, stringResource(R.string.assistant_mic)) }
                } else {
                    IconButton(
                        onClick = { viewModel.send(input); input = "" },
                        enabled = input.isNotBlank() && settings.ready,
                    ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.assistant_send)) }
                }
            }
        }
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
