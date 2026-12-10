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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flowpilot.BuildConfig
import app.flowpilot.R
import app.flowpilot.editor.style.NeonDivider
import app.flowpilot.editor.style.NeonSectionTitle
import app.flowpilot.editor.style.neonCanvas
import app.flowpilot.editor.style.neonRadioColors
import app.flowpilot.engine.LogLevel
import app.flowpilot.runtime.Privilege
import app.flowpilot.settings.AppSettings
import app.flowpilot.settings.SafetyLimit
import app.flowpilot.settings.SettingsState
import app.flowpilot.ui.common.PrivilegeList
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(private val settings: AppSettings) : ViewModel() {
    val state = settings.state

    fun setRunOnStartup(value: Boolean) = settings.update { it.copy(runOnStartup = value) }
    fun setLogLevel(value: LogLevel) = settings.update { it.copy(logLevel = value) }
    fun setLogBlockEntries(value: Boolean) = settings.update { it.copy(logBlockEntries = value) }
    fun setCallLimit(value: SafetyLimit) = settings.update { it.copy(callLimit = value) }
    fun setSmsLimit(value: SafetyLimit) = settings.update { it.copy(smsLimit = value) }
}

@Composable
fun SettingsRoute(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    SettingsScreen(
        state = state,
        onBack = onBack,
        onRunOnStartup = viewModel::setRunOnStartup,
        onLogLevel = viewModel::setLogLevel,
        onLogBlockEntries = viewModel::setLogBlockEntries,
        onCallLimit = viewModel::setCallLimit,
        onSmsLimit = viewModel::setSmsLimit,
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
