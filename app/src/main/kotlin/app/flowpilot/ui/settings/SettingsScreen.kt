package app.flowpilot.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flowpilot.BuildConfig
import app.flowpilot.R
import app.flowpilot.editor.style.NeonDivider
import app.flowpilot.editor.style.NeonSectionTitle
import app.flowpilot.editor.style.neonCanvas
import app.flowpilot.editor.style.neonRadioColors
import app.flowpilot.engine.LogLevel
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import app.flowpilot.data.FlowTransfer
import app.flowpilot.data.TransferResult
import app.flowpilot.engine.FlowEngine
import app.flowpilot.runtime.KeepRunning
import app.flowpilot.ui.common.FileTransfers
import app.flowpilot.ui.common.transferMessage
import app.flowpilot.runtime.AccountsState
import app.flowpilot.runtime.GoogleAccounts
import app.flowpilot.runtime.WeatherSettings
import app.flowpilot.runtime.WeatherState
import app.flowpilot.blocks.WeatherSource
import app.flowpilot.runtime.Privilege
import app.flowpilot.settings.AppSettings
import app.flowpilot.settings.SafetyLimit
import app.flowpilot.settings.SettingsState
import app.flowpilot.settings.WeekStart
import android.provider.Settings
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import app.flowpilot.ui.common.PrivilegeList
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: AppSettings,
    private val google: GoogleAccounts,
    private val microsoft: app.flowpilot.runtime.MicrosoftAccounts,
    private val weatherSettings: WeatherSettings,
    private val transfer: FlowTransfer,
    private val engine: FlowEngine,
) : ViewModel() {
    suspend fun backupText(): String = transfer.backupText()

    /** Restores a backup; running flows keep running the version they started with. */
    suspend fun restore(text: String): TransferResult = transfer.restore(text)

    fun stopAll() {
        viewModelScope.launch { engine.stopAll() }
    }

    val state = settings.state
    val accounts = google.state
    val weather = weatherSettings.state

    fun setWeatherSource(source: WeatherSource) = weatherSettings.setSource(source)
    fun setWeatherKey(key: String) = weatherSettings.setApiKey(key)

    /** Progress or result of "Connect Google account"; null = nothing to show. */
    val accountStatus = MutableStateFlow<AccountStatus?>(null)
    private var connecting: Job? = null

    fun saveClient(id: String, secret: String) = google.setClient(id, secret)
    fun removeAccount(email: String) = google.remove(email)

    fun connect(context: Context) {
        if (connecting?.isActive == true) return
        connecting = viewModelScope.launch {
            accountStatus.value = AccountStatus.Connecting
            accountStatus.value = try {
                AccountStatus.Connected(google.connect { url -> openBrowser(context, url) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AccountStatus.Failed(e.message ?: e.toString())
            }
        }
    }

    /** Microsoft accounts for OneDrive (RESEARCH §51). */
    val microsoftAccounts = microsoft.state
    val microsoftStatus = MutableStateFlow<AccountStatus?>(null)
    private var connectingMicrosoft: Job? = null

    fun saveMicrosoftClient(id: String) = microsoft.setClient(id, "")
    fun removeMicrosoftAccount(email: String) = microsoft.remove(email)

    fun connectMicrosoft(context: Context) {
        if (connectingMicrosoft?.isActive == true) return
        connectingMicrosoft = viewModelScope.launch {
            microsoftStatus.value = AccountStatus.Connecting
            microsoftStatus.value = try {
                AccountStatus.Connected(microsoft.connect { url -> openBrowser(context, url) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AccountStatus.Failed(e.message ?: e.toString())
            }
        }
    }

    private fun openBrowser(context: Context, url: String) {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun setRunOnStartup(value: Boolean) = settings.update { it.copy(runOnStartup = value) }
    fun setLogLevel(value: LogLevel) = settings.update { it.copy(logLevel = value) }
    fun setLogBlockEntries(value: Boolean) = settings.update { it.copy(logBlockEntries = value) }
    fun setCallLimit(value: SafetyLimit) = settings.update { it.copy(callLimit = value) }
    fun setSmsLimit(value: SafetyLimit) = settings.update { it.copy(smsLimit = value) }
    fun setFirstDayOfWeek(value: DayOfWeek?) = settings.update { it.copy(firstDayOfWeek = value) }
    fun setAlwaysEditFlowchart(value: Boolean) = settings.update { it.copy(alwaysEditFlowchart = value) }
    fun setLockByDefault(value: Boolean) = settings.update { it.copy(lockByDefault = value) }
}

sealed interface AccountStatus {
    data object Connecting : AccountStatus
    data class Connected(val email: String) : AccountStatus
    data class Failed(val message: String) : AccountStatus
}

@Composable
fun SettingsRoute(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val weather by viewModel.weather.collectAsStateWithLifecycle()
    val accountStatus by viewModel.accountStatus.collectAsStateWithLifecycle()
    val microsoftAccounts by viewModel.microsoftAccounts.collectAsStateWithLifecycle()
    val microsoftStatus by viewModel.microsoftStatus.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    fun report(block: suspend () -> String) {
        scope.launch {
            val message = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                context.getString(R.string.transfer_failed, e.message ?: e.toString())
            }
            snackbar.showSnackbar(message)
        }
    }
    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(FlowTransfer.MIME)) { uri ->
        if (uri != null) report {
            FileTransfers.writeText(context, uri, viewModel.backupText())
            context.getString(R.string.settings_backup_done)
        }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) report {
            transferMessage(context, viewModel.restore(FileTransfers.readText(context, uri)), restored = true)
        }
    }
    val brand = remember { KeepRunning.brand() }
    val steps = remember { KeepRunning.steps(context, brand) }
    SettingsScreen(
        state = state,
        onBack = onBack,
        onRunOnStartup = viewModel::setRunOnStartup,
        onLogLevel = viewModel::setLogLevel,
        onLogBlockEntries = viewModel::setLogBlockEntries,
        onCallLimit = viewModel::setCallLimit,
        onSmsLimit = viewModel::setSmsLimit,
        onFirstDayOfWeek = viewModel::setFirstDayOfWeek,
        onAlwaysEditFlowchart = viewModel::setAlwaysEditFlowchart,
        onLockByDefault = viewModel::setLockByDefault,
        onNotificationChannels = {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
            } catch (_: android.content.ActivityNotFoundException) {
                report { context.getString(R.string.settings_keep_running_missing) }
            }
        },
        accounts = accounts,
        accountStatus = accountStatus,
        onSaveClient = viewModel::saveClient,
        onConnect = { viewModel.connect(context) },
        onRemoveAccount = viewModel::removeAccount,
        microsoftAccounts = microsoftAccounts,
        microsoftStatus = microsoftStatus,
        onSaveMicrosoftClient = viewModel::saveMicrosoftClient,
        onConnectMicrosoft = { viewModel.connectMicrosoft(context) },
        onRemoveMicrosoftAccount = viewModel::removeMicrosoftAccount,
        weather = weather,
        onWeatherSource = viewModel::setWeatherSource,
        onWeatherKey = viewModel::setWeatherKey,
        onOpenUrl = { url ->
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: android.content.ActivityNotFoundException) {
                report { context.getString(R.string.settings_keep_running_missing) }
            }
        },
        snackbar = snackbar,
        onBackup = { backupLauncher.launch(FlowTransfer.backupFileName(java.time.Instant.now())) },
        onRestore = { restoreLauncher.launch(arrayOf("*/*")) },
        keepRunningSteps = steps.map { it.label },
        onKeepRunningStep = { i -> if (!KeepRunning.open(context, steps[i])) report { context.getString(R.string.settings_keep_running_missing) } },
        onKeepRunningGuide = {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(KeepRunning.guideUrl(brand))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: android.content.ActivityNotFoundException) {
                report { context.getString(R.string.settings_keep_running_missing) }
            }
        },
        onStopAll = viewModel::stopAll,
    )
}

/** App settings: privileges, start-up behaviour and logging. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsState,
    onBack: () -> Unit,
    onRunOnStartup: (Boolean) -> Unit,
    onLogLevel: (LogLevel) -> Unit,
    onLogBlockEntries: (Boolean) -> Unit,
    onCallLimit: (SafetyLimit) -> Unit = {},
    onSmsLimit: (SafetyLimit) -> Unit = {},
    onFirstDayOfWeek: (DayOfWeek?) -> Unit = {},
    onAlwaysEditFlowchart: (Boolean) -> Unit = {},
    onLockByDefault: (Boolean) -> Unit = {},
    onNotificationChannels: () -> Unit = {},
    showPrivileges: Boolean = true,
    accounts: AccountsState = AccountsState("", false, emptyList()),
    accountStatus: AccountStatus? = null,
    onSaveClient: (String, String) -> Unit = { _, _ -> },
    onConnect: () -> Unit = {},
    onRemoveAccount: (String) -> Unit = {},
    microsoftAccounts: AccountsState = AccountsState("", true, emptyList()),
    microsoftStatus: AccountStatus? = null,
    onSaveMicrosoftClient: (String) -> Unit = {},
    onConnectMicrosoft: () -> Unit = {},
    onRemoveMicrosoftAccount: (String) -> Unit = {},
    weather: WeatherState = WeatherState(WeatherSource.OPEN_METEO, false),
    onWeatherSource: (WeatherSource) -> Unit = {},
    onWeatherKey: (String) -> Unit = {},
    onOpenUrl: (String) -> Unit = {},
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    onBackup: () -> Unit = {},
    onRestore: () -> Unit = {},
    keepRunningSteps: List<String> = emptyList(),
    onKeepRunningStep: (Int) -> Unit = {},
    onKeepRunningGuide: () -> Unit = {},
    onStopAll: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    var confirmStopAll by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        modifier = Modifier.neonCanvas(),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.settings_title)) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.settings_back))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                )
                NeonDivider()
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            NeonSectionTitle(stringResource(R.string.settings_privileges))
            if (showPrivileges) PrivilegeList(Privilege.entries, showHelp = true)

            NeonSectionTitle(stringResource(R.string.settings_safety))
            Text(
                stringResource(R.string.settings_limit_help),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            LimitRow(stringResource(R.string.settings_call_limit), state.callLimit, onCallLimit)
            LimitRow(stringResource(R.string.settings_sms_limit), state.smsLimit, onSmsLimit)

            NeonSectionTitle(stringResource(R.string.settings_interface))
            FirstDayRow(state.firstDayOfWeek, onFirstDayOfWeek)
            SwitchRow(
                stringResource(R.string.settings_always_edit),
                stringResource(R.string.settings_always_edit_help),
                state.alwaysEditFlowchart,
                onAlwaysEditFlowchart,
            )
            SwitchRow(
                stringResource(R.string.settings_lock_default),
                stringResource(R.string.settings_lock_default_help),
                state.lockByDefault,
                onLockByDefault,
            )
            ActionRow(stringResource(R.string.settings_notification_channels)) { onNotificationChannels() }

            NeonSectionTitle(stringResource(R.string.settings_accounts))
            AccountsSection(accounts, accountStatus, onSaveClient, onConnect, onRemoveAccount)
            AccountsSection(
                microsoftAccounts, microsoftStatus, { id, _ -> onSaveMicrosoftClient(id) }, onConnectMicrosoft, onRemoveMicrosoftAccount,
                microsoft = true,
            )

            NeonSectionTitle(stringResource(R.string.settings_weather))
            WeatherSection(weather, onWeatherSource, onWeatherKey, onOpenUrl)

            NeonSectionTitle(stringResource(R.string.settings_startup_section))
            SwitchRow(
                stringResource(R.string.settings_startup),
                stringResource(R.string.settings_startup_help),
                state.runOnStartup,
                onRunOnStartup,
            )

            NeonSectionTitle(stringResource(R.string.settings_keep_running))
            Text(
                stringResource(R.string.settings_keep_running_help),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            keepRunningSteps.forEachIndexed { i, label ->
                ActionRow("${i + 1}. $label") { onKeepRunningStep(i) }
            }
            ActionRow(stringResource(R.string.settings_keep_running_guide)) { onKeepRunningGuide() }

            NeonSectionTitle(stringResource(R.string.settings_backup_section))
            Text(
                stringResource(R.string.settings_backup_help),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(Modifier.padding(top = 8.dp)) {
                OutlinedButton(onClick = onBackup) { Text(stringResource(R.string.settings_backup)) }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = onRestore) { Text(stringResource(R.string.settings_restore)) }
            }

            NeonSectionTitle(stringResource(R.string.settings_recovery))
            Text(
                stringResource(R.string.settings_recovery_help),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            OutlinedButton(onClick = { confirmStopAll = true }, modifier = Modifier.padding(top = 8.dp)) {
                Text(stringResource(R.string.settings_stop_all))
            }

            NeonSectionTitle(stringResource(R.string.settings_logging))
            LogLevelRow(state.logLevel, onLogLevel)
            SwitchRow(
                stringResource(R.string.settings_log_entries),
                stringResource(R.string.settings_log_entries_help),
                state.logBlockEntries,
                onLogBlockEntries,
            )

            Spacer(Modifier.padding(top = 24.dp))
            Text(
                stringResource(R.string.settings_about, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
    if (confirmStopAll) {
        AlertDialog(
            onDismissRequest = { confirmStopAll = false },
            title = { Text(stringResource(R.string.settings_stop_all)) },
            text = { Text(stringResource(R.string.settings_stop_all_text)) },
            confirmButton = {
                TextButton(onClick = { confirmStopAll = false; onStopAll() }) { Text(stringResource(R.string.settings_stop_all_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmStopAll = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun ActionRow(label: String, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
    )
}

/** Settings → Accounts: the user's OAuth client and the connected Google accounts (decision E23). */
@Composable
private fun AccountsSection(
    accounts: AccountsState,
    status: AccountStatus?,
    onSaveClient: (String, String) -> Unit,
    onConnect: () -> Unit,
    onRemove: (String) -> Unit,
    microsoft: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    var clientId by rememberSaveable(accounts.clientId, microsoft) { mutableStateOf(accounts.clientId) }
    var secret by rememberSaveable(microsoft) { mutableStateOf("") }
    Text(
        stringResource(if (microsoft) R.string.settings_microsoft_help else R.string.settings_accounts_help),
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
    OutlinedTextField(
        value = clientId,
        onValueChange = { clientId = it },
        label = { Text(stringResource(if (microsoft) R.string.settings_microsoft_client_id else R.string.settings_client_id)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    if (!microsoft) OutlinedTextField(
        value = secret,
        onValueChange = { secret = it },
        label = { Text(stringResource(R.string.settings_client_secret)) },
        placeholder = if (accounts.hasSecret) ({ Text(stringResource(R.string.settings_client_secret_saved)) }) else null,
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(
            onClick = {
                onSaveClient(clientId, secret)
                secret = ""
            },
            enabled = clientId.isNotBlank() && (clientId != accounts.clientId || secret.isNotBlank()),
        ) { Text(stringResource(R.string.settings_client_save)) }
        Spacer(Modifier.width(8.dp))
        Button(
            onClick = onConnect,
            enabled = accounts.clientId.isNotBlank() && accounts.hasSecret && status != AccountStatus.Connecting,
        ) { Text(stringResource(if (microsoft) R.string.settings_connect_microsoft else R.string.settings_connect_google)) }
    }
    when (status) {
        AccountStatus.Connecting -> stringResource(R.string.settings_connecting)
        is AccountStatus.Connected -> stringResource(R.string.settings_connected, status.email)
        is AccountStatus.Failed -> status.message
        null -> null
    }?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = if (status is AccountStatus.Failed) colors.error else colors.primary,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
    if (accounts.accounts.isEmpty()) {
        Text(
            stringResource(if (microsoft) R.string.settings_no_microsoft_accounts else R.string.settings_no_accounts),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 8.dp),
        )
    }
    for (email in accounts.accounts) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.AccountCircle, contentDescription = null, tint = colors.primary)
            Text(email, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(start = 8.dp))
            IconButton(onClick = { onRemove(email) }) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.settings_remove_account, email))
            }
        }
    }
}

/** Settings → Weather: the service of Weather? and the OpenWeatherMap API key (RESEARCH §25.4). */
@Composable
private fun WeatherSection(
    weather: WeatherState,
    onSource: (WeatherSource) -> Unit,
    onKey: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var key by rememberSaveable { mutableStateOf("") }
    Text(
        stringResource(R.string.settings_weather_help),
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
    for (source in WeatherSource.entries) {
        Row(
            Modifier.fillMaxWidth().clickable { onSource(source) }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = weather.source == source, onClick = { onSource(source) }, colors = neonRadioColors())
            Column(Modifier.padding(start = 8.dp)) {
                Text(source.label, style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(
                        if (source == WeatherSource.OPEN_METEO) R.string.settings_weather_open_meteo
                        else R.string.settings_weather_owm,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
    if (weather.source == WeatherSource.OPEN_WEATHER_MAP) {
        OutlinedTextField(
            value = key,
            onValueChange = { key = it },
            label = { Text(stringResource(R.string.settings_weather_key)) },
            placeholder = if (weather.hasKey) ({ Text(stringResource(R.string.settings_client_secret_saved)) }) else null,
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = {
                    onKey(key)
                    key = ""
                },
                enabled = key.isNotBlank(),
            ) { Text(stringResource(R.string.settings_client_save)) }
            Spacer(Modifier.width(8.dp))
            if (weather.hasKey) {
                TextButton(onClick = { onKey("") }) { Text(stringResource(R.string.settings_weather_remove_key)) }
            }
        }
        if (!weather.hasKey) {
            Text(
                stringResource(R.string.settings_weather_no_key),
                style = MaterialTheme.typography.bodySmall,
                color = colors.error,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        ActionRow(stringResource(R.string.settings_weather_get_key)) { onOpenUrl("https://openweathermap.org/api") }
    }
}

@Composable
private fun SwitchRow(title: String, help: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun LogLevelRow(level: LogLevel, onChange: (LogLevel) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.settings_log_level), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(stringResource(level.label()), color = MaterialTheme.colorScheme.primary)
            Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (l in LogLevel.entries) {
                DropdownMenuItem(
                    text = { Text(stringResource(l.label())) },
                    leadingIcon = { RadioButton(selected = l == level, onClick = null, colors = neonRadioColors()) },
                    onClick = { open = false; onChange(l) },
                )
            }
        }
    }
}

@Composable
private fun LimitRow(title: String, limit: SafetyLimit, onChange: (SafetyLimit) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(limit.text(), color = MaterialTheme.colorScheme.primary)
            Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (l in SafetyLimit.entries) {
                DropdownMenuItem(
                    text = { Text(l.text()) },
                    leadingIcon = { RadioButton(selected = l == limit, onClick = null, colors = neonRadioColors()) },
                    onClick = { open = false; onChange(l) },
                )
            }
        }
    }
}

@Composable
private fun FirstDayRow(day: DayOfWeek?, onChange: (DayOfWeek?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.settings_first_day), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(dayLabel(day), color = MaterialTheme.colorScheme.primary)
            Icon(Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (d in WeekStart.CHOICES) {
                DropdownMenuItem(
                    text = { Text(dayLabel(d)) },
                    leadingIcon = { RadioButton(selected = d == day, onClick = null, colors = neonRadioColors()) },
                    onClick = { open = false; onChange(d) },
                )
            }
        }
    }
}

@Composable
private fun dayLabel(day: DayOfWeek?): String =
    day?.getDisplayName(TextStyle.FULL, Locale.ENGLISH) ?: stringResource(R.string.settings_first_day_default)

@Composable
private fun SafetyLimit.text(): String =
    if (this == SafetyLimit.NONE) stringResource(R.string.settings_limit_none) else stringResource(R.string.settings_limit_value, max, hours)

private fun LogLevel.label(): Int = when (this) {
    LogLevel.DEBUG -> R.string.settings_log_debug
    LogLevel.INFO -> R.string.settings_log_info
    LogLevel.WARNING -> R.string.settings_log_warning
    LogLevel.FAILURE -> R.string.settings_log_failure
}
