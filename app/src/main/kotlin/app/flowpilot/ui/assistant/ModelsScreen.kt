package app.flowpilot.ui.assistant

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.flowpilot.R
import app.flowpilot.assistant.AssistantModel
import app.flowpilot.assistant.AssistantSettings
import app.flowpilot.assistant.AssistantSettingsState
import app.flowpilot.assistant.HubAccessException
import app.flowpilot.assistant.HubFile
import app.flowpilot.assistant.HubModel
import app.flowpilot.assistant.HubSort
import app.flowpilot.assistant.HubToken
import app.flowpilot.assistant.LocalModel
import app.flowpilot.assistant.ModelDownload
import app.flowpilot.assistant.ModelDownloads
import app.flowpilot.assistant.ModelHub
import app.flowpilot.assistant.ModelIds
import app.flowpilot.assistant.ModelText
import app.flowpilot.assistant.serverModels
import app.flowpilot.editor.style.neonCanvas
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ModelsUiState(
    val query: String = "",
    val sort: HubSort = HubSort.POPULAR,
    val searching: Boolean = false,
    /** null = not searched yet. */
    val found: List<HubModel>? = null,
    /** Files of the opened models by model id. */
    val files: Map<String, List<HubFile>> = emptyMap(),
    val open: String? = null,
    val wifiOnly: Boolean = true,
    val hasToken: Boolean = false,
    /** The model that asks for an access token. */
    val askToken: HubModel? = null,
    val serverModels: List<String>? = null,
    val serverBusy: Boolean = false,
    val importProgress: Float? = null,
    val message: String? = null,
    val memoryBytes: Long = 0,
)

interface ModelsActions {
    fun search(query: String)
    fun sort(sort: HubSort)
    fun open(model: HubModel)
    fun download(model: HubModel, file: HubFile)
    fun cancel(fileName: String)
    fun setWifiOnly(on: Boolean)
    fun askToken(model: HubModel?)
    fun saveToken(token: String)
    fun use(model: LocalModel)
    fun delete(model: LocalModel)
    fun import(uri: Uri)
    fun loadServer(url: String)
    fun useServer(url: String, model: String)
}

/** The window for choosing the AI model (RESEARCH §62). */
@HiltViewModel
class ModelsViewModel @Inject constructor(
    @ApplicationContext context: Context,
    val settings: AssistantSettings,
    private val model: AssistantModel,
    private val hub: ModelHub,
    val downloads: ModelDownloads,
    private val token: HubToken,
) : ViewModel(), ModelsActions {
    private val _state = MutableStateFlow(
        ModelsUiState(
            hasToken = token.saved,
            memoryBytes = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem,
        ),
    )
    val state: StateFlow<ModelsUiState> = _state.asStateFlow()
    private var searching: Job? = null

    /** Runs [work]; its failure becomes the message on the screen. */
    private fun run(work: suspend () -> Unit): Job = viewModelScope.launch {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(message = if (e is java.net.UnknownHostException) "No internet connection" else e.message ?: e.javaClass.simpleName) }
        }
    }

    /** Follows the downloads while the window is visible. */
    suspend fun follow() {
        while (true) {
            runCatching { downloads.refresh() }.onFailure { if (it is CancellationException) throw it }
            delay(if (downloads.active) 1_000 else 3_000)
        }
    }

    fun firstSearch() {
        if (_state.value.found == null && searching?.isActive != true) search(_state.value.query)
    }

    override fun search(query: String) {
        val typed = query != _state.value.query
        _state.update { it.copy(query = query, searching = true, message = null) }
        searching?.cancel()
        searching = run {
            try {
                // not a request for every letter
                if (typed) delay(500)
                val found = hub.search(query, _state.value.sort)
                _state.update { it.copy(found = found, open = null) }
            } finally {
                // a newer search has already set this again
                if (_state.value.query == query) _state.update { it.copy(searching = false) }
            }
        }
    }

    override fun sort(sort: HubSort) {
        _state.update { it.copy(sort = sort) }
        search(_state.value.query)
    }

    override fun open(model: HubModel) {
        val open = _state.value.open != model.id
        _state.update { it.copy(open = if (open) model.id else null, message = null) }
        if (open && model.id !in _state.value.files) run {
            val files = hub.files(model)
            _state.update { it.copy(files = it.files + (model.id to files)) }
        }
    }

    override fun download(model: HubModel, file: HubFile) {
        _state.update { it.copy(message = null) }
        run {
            try {
                val url = hub.downloadUrl(model, file, if (model.gated) token.get() else null)
                downloads.start(ModelIds.fileName(model.id, file.path), file, url, _state.value.wifiOnly)
            } catch (e: HubAccessException) {
                _state.update { it.copy(askToken = model, message = e.message) }
            }
        }
    }

    override fun cancel(fileName: String) { run { downloads.cancel(fileName) } }

    override fun setWifiOnly(on: Boolean) = _state.update { it.copy(wifiOnly = on) }

    override fun askToken(model: HubModel?) = _state.update { it.copy(askToken = model) }

    override fun saveToken(token: String) {
        run {
            this.token.set(token)
            _state.update { it.copy(hasToken = this.token.saved, askToken = null, message = null) }
        }
    }

    override fun use(model: LocalModel) = settings.useModel(model.fileName)

    override fun delete(model: LocalModel) {
        run {
            this.model.unload()
            settings.removeModel(model.fileName)
        }
    }

    override fun import(uri: Uri) {
        _state.update { it.copy(importProgress = 0f, message = null) }
        run {
            try {
                model.unload()
                settings.importModel(uri) { p -> _state.update { it.copy(importProgress = p) } }
            } finally {
                _state.update { it.copy(importProgress = null) }
            }
        }
    }

    override fun loadServer(url: String) {
        if (url.isBlank()) return
        _state.update { it.copy(serverBusy = true, message = null) }
        run {
            try {
                val names = serverModels(url)
                _state.update { it.copy(serverModels = names) }
            } finally {
                _state.update { it.copy(serverBusy = false) }
            }
        }
    }

    override fun useServer(url: String, model: String) = settings.useServer(url, model)
}

@Composable
fun ModelsRoute(viewModel: ModelsViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settings.state.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        val job = viewModel.viewModelScope.launch { viewModel.follow() }
        onPauseOrDispose { job.cancel() }
    }
    val hubFirst = remember { settings.models.isEmpty() && settings.serverUrl == null }
    ModelsScreen(state, settings, downloads, viewModel, onBack, initialTab = if (hubFirst) 1 else if (settings.serverUrl != null) 2 else 0, onHubShown = viewModel::firstSearch)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(
    state: ModelsUiState,
    settings: AssistantSettingsState,
    downloads: Map<String, ModelDownload>,
    actions: ModelsActions,
    onBack: () -> Unit,
    initialTab: Int = 0,
    onHubShown: () -> Unit = {},
) {
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    Scaffold(
        modifier = Modifier.neonCanvas(),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.models_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.assistant_back)) } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            PrimaryTabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
                listOf(R.string.models_tab_phone, R.string.models_tab_hub, R.string.models_tab_server).forEachIndexed { i, title ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(stringResource(title)) })
                }
            }
            state.message?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
            when (tab) {
                0 -> PhoneTab(state, settings, downloads, actions)
                1 -> {
                    LaunchedEffect(Unit) { onHubShown() }
                    HubTab(state, settings, downloads, actions)
                }
                else -> ServerTab(state, settings, actions)
            }
        }
    }
    state.askToken?.let { TokenDialog(it, state.hasToken, actions) }
}

@Composable
private fun Small(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, modifier, color, style = MaterialTheme.typography.bodySmall)

@Composable
private fun DownloadRow(download: ModelDownload, actions: ModelsActions) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            LinearProgressIndicator(
                progress = { if (download.totalBytes > 0) (download.doneBytes.toFloat() / download.totalBytes).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth(),
            )
            Small(listOf("${ModelText.size(download.doneBytes)} / ${ModelText.size(download.totalBytes)}", download.note).filter { it.isNotEmpty() }.joinToString(" · "))
        }
        IconButton(onClick = { actions.cancel(download.fileName) }) { Icon(Icons.Default.Close, stringResource(R.string.models_cancel_download)) }
    }
}

@Composable
private fun PhoneTab(state: ModelsUiState, settings: AssistantSettingsState, downloads: Map<String, ModelDownload>, actions: ModelsActions) {
    var delete by remember { mutableStateOf<LocalModel?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(actions::import) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        items(downloads.values.toList(), key = { "d" + it.fileName }) { download ->
            Column(Modifier.padding(vertical = 8.dp)) {
                Text(download.fileName.substringAfterLast('~'))
                if (download.error == null) DownloadRow(download, actions) else Small(download.error, color = MaterialTheme.colorScheme.error)
            }
        }
        items(settings.models, key = { it.fileName }) { model ->
            val used = settings.serverUrl == null && settings.modelName == model.fileName
            Row(Modifier.fillMaxWidth().clickable { actions.use(model) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = used, onClick = { actions.use(model) })
                Column(Modifier.weight(1f)) {
                    Text(model.title)
                    Small(listOf(ModelText.size(model.bytes), model.origin).filter { it.isNotEmpty() }.joinToString(" · "))
                }
                IconButton(onClick = { delete = model }) { Icon(Icons.Default.Delete, stringResource(R.string.models_delete, model.title)) }
            }
        }
        if (settings.models.isEmpty() && downloads.isEmpty()) item { Small(stringResource(R.string.models_none), Modifier.padding(vertical = 16.dp)) }
        item {
            val progress = state.importProgress
            if (progress == null) {
                TextButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.models_import)) }
            } else {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp))
            }
        }
    }
    delete?.let { model ->
        AlertDialog(
            onDismissRequest = { delete = null },
            title = { Text(stringResource(R.string.models_delete_title)) },
            text = { Text(stringResource(R.string.models_delete_text, model.title, ModelText.size(model.bytes))) },
            confirmButton = { TextButton(onClick = { actions.delete(model); delete = null }) { Text(stringResource(R.string.models_delete_confirm)) } },
            dismissButton = { TextButton(onClick = { delete = null }) { Text(stringResource(R.string.assistant_cancel)) } },
        )
    }
}

@Composable
private fun HubTab(state: ModelsUiState, settings: AssistantSettingsState, downloads: Map<String, ModelDownload>, actions: ModelsActions) {
    val browser = LocalUriHandler.current
    Column(Modifier.padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = state.query,
            onValueChange = actions::search,
            placeholder = { Text(stringResource(R.string.models_search)) },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = if (state.query.isEmpty()) null else {
                { IconButton(onClick = { actions.search("") }) { Icon(Icons.Default.Close, stringResource(R.string.models_clear)) } }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            for ((sort, label) in listOf(HubSort.POPULAR to R.string.models_popular, HubSort.TRENDING to R.string.models_trending, HubSort.NEWEST to R.string.models_newest)) {
                FilterChip(selected = state.sort == sort, onClick = { actions.sort(sort) }, label = { Text(stringResource(label)) })
            }
        }
        if (state.searching) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        items(state.found.orEmpty(), key = { it.id }) { model ->
            Column(Modifier.fillMaxWidth().clickable { actions.open(model) }.padding(vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(model.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (model.gated) Icon(Icons.Default.Lock, stringResource(R.string.models_gated), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Small(listOf(model.owner, "↓ " + ModelText.count(model.downloads), model.license).filter { it.isNotEmpty() }.joinToString(" · "))
            }
            if (state.open == model.id) {
                Column(Modifier.padding(start = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val files = state.files[model.id]
                    if (files == null && state.message == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    for (file in files.orEmpty()) HubFileRow(model, file, state, settings, downloads, actions)
                    Row {
                        TextButton(onClick = { browser.openUri(model.page) }) { Text(stringResource(R.string.models_page)) }
                        if (model.gated) TextButton(onClick = { actions.askToken(model) }) { Text(stringResource(R.string.models_token)) }
                    }
                }
            }
            HorizontalDivider()
        }
        if (state.found?.isEmpty() == true && !state.searching) item { Small(stringResource(R.string.models_nothing), Modifier.padding(vertical = 16.dp)) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Text(stringResource(R.string.models_wifi_only), Modifier.weight(1f))
                Switch(checked = state.wifiOnly, onCheckedChange = actions::setWifiOnly)
            }
            Small(stringResource(R.string.models_hub_help), Modifier.padding(vertical = 8.dp))
        }
    }
}

@Composable
private fun HubFileRow(model: HubModel, file: HubFile, state: ModelsUiState, settings: AssistantSettingsState, downloads: Map<String, ModelDownload>, actions: ModelsActions) {
    val name = ModelIds.fileName(model.id, file.path)
    val local = settings.models.firstOrNull { it.fileName == name }
    val download = downloads[name]
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(file.path, style = MaterialTheme.typography.bodyMedium)
            Small(ModelText.size(file.bytes))
            if (ModelText.tooBig(file.bytes, state.memoryBytes)) {
                Small(stringResource(R.string.models_too_big, ModelText.size(state.memoryBytes)), color = MaterialTheme.colorScheme.error)
            }
            download?.error?.let { Small(it, color = MaterialTheme.colorScheme.error) }
        }
        when {
            local != null -> {
                val used = settings.serverUrl == null && settings.modelName == name
                TextButton(onClick = { actions.use(local) }, enabled = !used) { Text(stringResource(if (used) R.string.models_in_use else R.string.models_use)) }
            }
            download == null || download.error != null -> IconButton(onClick = { actions.download(model, file) }) {
                Icon(Icons.Default.Download, stringResource(R.string.models_download, file.path))
            }
        }
    }
    if (download != null && download.error == null) DownloadRow(download, actions)
}

@Composable
private fun ServerTab(state: ModelsUiState, settings: AssistantSettingsState, actions: ModelsActions) {
    var url by rememberSaveable { mutableStateOf(settings.savedServerUrl) }
    var filter by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { if (state.serverModels == null) actions.loadServer(url) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Small(stringResource(R.string.assistant_server_help), Modifier.padding(vertical = 8.dp))
            OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.assistant_server_url)) }, singleLine = true)
            TextButton(onClick = { actions.loadServer(url) }, enabled = url.isNotBlank() && !state.serverBusy) { Text(stringResource(R.string.models_load)) }
            if (state.serverBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            // also the name itself, for servers that don't tell their models
            OutlinedTextField(
                filter, { filter = it }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.models_server_filter)) }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true,
            )
        }
        val names = state.serverModels.orEmpty().filter { it.contains(filter.trim(), ignoreCase = true) }
        val typed = filter.trim().takeIf { it.isNotEmpty() && it !in names }
        items(names + listOfNotNull(typed)) { name ->
            val use = { if (url.isNotBlank()) actions.useServer(url, name) }
            Row(Modifier.fillMaxWidth().clickable(onClick = use), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = settings.serverUrl != null && settings.serverModel == name, onClick = use)
                Text(if (name == typed) stringResource(R.string.models_use_name, name) else name)
            }
        }
        if (state.serverModels?.isEmpty() == true) item { Small(stringResource(R.string.models_server_none)) }
    }
}

@Composable
private fun TokenDialog(model: HubModel, saved: Boolean, actions: ModelsActions) {
    var token by remember { mutableStateOf("") }
    val browser = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = { actions.askToken(null) },
        icon = { Icon(Icons.Default.Key, null) },
        title = { Text(stringResource(R.string.models_token)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.models_token_help, model.name), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { browser.openUri(model.page) }) { Text(stringResource(R.string.models_page)) }
                TextButton(onClick = { browser.openUri("https://huggingface.co/settings/tokens") }) { Text(stringResource(R.string.models_token_page)) }
                OutlinedTextField(
                    token, { token = it }, label = { Text(stringResource(if (saved) R.string.models_token_replace else R.string.models_token)) },
                    visualTransformation = PasswordVisualTransformation(), singleLine = true,
                )
            }
        },
        confirmButton = { TextButton(onClick = { actions.saveToken(token) }, enabled = token.isNotBlank()) { Text(stringResource(R.string.assistant_save)) } },
        dismissButton = {
            Row {
                if (saved) TextButton(onClick = { actions.saveToken("") }) { Text(stringResource(R.string.models_token_remove)) }
                TextButton(onClick = { actions.askToken(null) }) { Text(stringResource(R.string.assistant_cancel)) }
            }
        },
    )
}
