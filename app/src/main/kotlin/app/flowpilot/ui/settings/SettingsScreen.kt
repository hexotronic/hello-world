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
import app.flowpilot.runtime.AccountsState
import app.flowpilot.runtime.GoogleAccounts
import app.flowpilot.runtime.Privilege
import app.flowpilot.settings.AppSettings
import app.flowpilot.settings.SafetyLimit
import app.flowpilot.settings.SettingsState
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
) : ViewModel() {
    val state = settings.state
    val accounts = google.state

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

    private fun openBrowser(context: Context, url: String) {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun setRunOnStartup(value: Boolean) = settings.update { it.copy(runOnStartup = value) }
    fun setLogLevel(value: LogLevel) = settings.update { it.copy(logLevel = value) }
    fun setLogBlockEntries(value: Boolean) = settings.update { it.copy(logBlockEntries = value) }
    fun setCallLimit(value: SafetyLimit) = settings.update { it.copy(callLimit = value) }
    fun setSmsLimit(value: SafetyLimit) = settings.update { it.copy(smsLimit = value) }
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
    val accountStatus by viewModel.accountStatus.collectAsStateWithLifecycle()
    val context = LocalContext.current
    SettingsScreen(
        state = state,
        onBack = onBack,
        onRunOnStartup = viewModel::setRunOnStartup,
        onLogLevel = viewModel::setLogLevel,
        onLogBlockEntries = viewModel::setLogBlockEntries,
        onCallLimit = viewModel::setCallLimit,
        onSmsLimit = viewModel::setSmsLimit,
        accounts = accounts,
        accountStatus = accountStatus,
        onSaveClient = viewModel::saveClient,
        onConnect = { viewModel.connect(context) },
        onRemoveAccount = viewModel::removeAccount,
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
    showPrivileges: Boolean = true,
    accounts: AccountsState = AccountsState("", false, emptyList()),
    accountStatus: AccountStatus? = null,
    onSaveClient: (String, String) -> Unit = { _, _ -> },
    onConnect: () -> Unit = {},
    onRemoveAccount: (String) -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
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

            NeonSectionTitle(stringResource(R.string.settings_accounts))
            AccountsSection(accounts, accountStatus, onSaveClient, onConnect, onRemoveAccount)

            NeonSectionTitle(stringResource(R.string.settings_startup_section))
            SwitchRow(
                stringResource(R.string.settings_startup),
                stringResource(R.string.settings_startup_help),
                state.runOnStartup,
                onRunOnStartup,
            )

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
}

/** Settings → Accounts: the user's OAuth client and the connected Google accounts (decision E23). */
@Composable
private fun AccountsSection(
    accounts: AccountsState,
    status: AccountStatus?,
    onSaveClient: (String, String) -> Unit,
    onConnect: () -> Unit,
    onRemove: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var clientId by rememberSaveable(accounts.clientId) { mutableStateOf(accounts.clientId) }
    var secret by rememberSaveable { mutableStateOf("") }
    Text(
        stringResource(R.string.settings_accounts_help),
        style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
    OutlinedTextField(
        value = clientId,
        onValueChange = { clientId = it },
        label = { Text(stringResource(R.string.settings_client_id)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    OutlinedTextField(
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
        ) { Text(stringResource(R.string.settings_connect_google)) }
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
            stringResource(R.string.settings_no_accounts),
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
private fun SafetyLimit.text(): String =
    if (this == SafetyLimit.NONE) stringResource(R.string.settings_limit_none) else stringResource(R.string.settings_limit_value, max, hours)

private fun LogLevel.label(): Int = when (this) {
    LogLevel.DEBUG -> R.string.settings_log_debug
    LogLevel.INFO -> R.string.settings_log_info
    LogLevel.WARNING -> R.string.settings_log_warning
    LogLevel.FAILURE -> R.string.settings_log_failure
}
