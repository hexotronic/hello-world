package app.flowpilot.ui.privileged

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.flowpilot.R
import app.flowpilot.blocks.PrivilegedState
import app.flowpilot.blocks.android.OwnPrivilegedService
import app.flowpilot.blocks.android.ShizukuAccess
import app.flowpilot.editor.style.NeonDivider
import app.flowpilot.editor.style.NeonSectionTitle
import app.flowpilot.editor.style.neonCanvas
import app.flowpilot.runtime.PairingInput
import app.flowpilot.runtime.PrivilegedSetup
import app.flowpilot.runtime.SetupStep
import app.flowpilot.ui.theme.FlowPilotTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Settings → Privileges → "use the privileged service": sets up and starts FlowPilot's own service. */
@AndroidEntryPoint
class PrivilegedSetupActivity : ComponentActivity() {
    @Inject lateinit var setup: PrivilegedSetup

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContent {
            FlowPilotTheme {
                val user by OwnPrivilegedService.user.collectAsStateWithLifecycle()
                val step by setup.step.collectAsStateWithLifecycle()
                val paired by setup.paired.collectAsStateWithLifecycle()
                val autoStart by setup.autoStart.collectAsStateWithLifecycle()
                val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    // refused: the code can still be typed below, with the port
                    setup.showCodeNotification()
                    openDeveloperOptions()
                }
                PrivilegedSetupScreen(
                    state = PrivilegedSetupState(
                        user = user,
                        step = step,
                        paired = paired,
                        autoStart = autoStart,
                        wirelessSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
                        shizuku = ShizukuAccess.state(this),
                        computerCommand = setup.computerCommand(),
                    ),
                    onBack = ::finish,
                    onDeveloperOptions = ::openDeveloperOptions,
                    onPair = {
                        val missing = pairingPermissions().filter {
                            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
                        }
                        if (missing.isEmpty()) {
                            setup.showCodeNotification()
                            openDeveloperOptions()
                        } else {
                            askPermissions.launch(missing.toTypedArray())
                        }
                    },
                    onCode = { input ->
                        lifecycleScope.launch { if (setup.pair(input)) setup.hideNotification() }
                    },
                    onStart = setup::start,
                    onStop = setup::stop,
                    onRoot = setup::startWithRoot,
                    onAutoStart = setup::setAutoStart,
                    onShizuku = {
                        runCatching { ShizukuAccess.request(this)?.let(::startActivity) }
                    },
                )
            }
        }
    }

    /** For the code notification, and from Android 17 for finding the port in the local network. */
    private fun pairingPermissions(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }

    private fun openDeveloperOptions() {
        // the extra scrolls to the entry on most devices ⚠
        val options = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
        try {
            startActivity(options)
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
        }
    }
}

data class PrivilegedSetupState(
    val user: OwnPrivilegedService.User?,
    val step: SetupStep,
    val paired: Boolean,
    val autoStart: Boolean,
    val wirelessSupported: Boolean,
    val shizuku: PrivilegedState,
    val computerCommand: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivilegedSetupScreen(
    state: PrivilegedSetupState,
    onBack: () -> Unit,
    onDeveloperOptions: () -> Unit,
    onPair: () -> Unit,
    onCode: (PairingInput) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRoot: () -> Unit,
    onAutoStart: (Boolean) -> Unit,
    onShizuku: () -> Unit,
) {
    val idle = state.step !is SetupStep.Pairing && state.step !is SetupStep.Starting
    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.neonCanvas(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.privileged_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.settings_back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).imePadding()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Status(state)
                if (state.user != null) OutlinedButton(onClick = onStop) { Text(stringResource(R.string.privileged_stop)) }
                Note(stringResource(R.string.privileged_about))

                if (state.wirelessSupported) {
                    NeonDivider()
                    NeonSectionTitle(stringResource(R.string.privileged_step_debugging))
                    Note(stringResource(R.string.privileged_step_debugging_text))
                    OutlinedButton(onClick = onDeveloperOptions) { Text(stringResource(R.string.privileged_developer_options)) }

                    NeonSectionTitle(stringResource(R.string.privileged_step_pair))
                    Note(stringResource(if (state.paired) R.string.privileged_step_pair_done else R.string.privileged_step_pair_text))
                    if (state.paired) {
                        OutlinedButton(onClick = onPair, enabled = idle) { Text(stringResource(R.string.privileged_pair_again)) }
                    } else {
                        Button(onClick = onPair, enabled = idle) { Text(stringResource(R.string.privileged_pair)) }
                        CodeField(idle, onCode)
                    }

                    NeonSectionTitle(stringResource(R.string.privileged_step_start))
                    Button(onClick = onStart, enabled = idle && state.paired && state.user == null) { Text(stringResource(R.string.privileged_start)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(stringResource(R.string.privileged_auto_start), style = MaterialTheme.typography.bodyLarge)
                            Note(stringResource(R.string.privileged_auto_start_text))
                        }
                        Switch(
                            checked = state.autoStart,
                            onCheckedChange = onAutoStart,
                            enabled = idle && (state.autoStart || (state.paired && state.user != null)),
                        )
                    }
                }

                NeonDivider()
                NeonSectionTitle(stringResource(R.string.privileged_other))
                Text(stringResource(R.string.privileged_computer), style = MaterialTheme.typography.bodyLarge)
                Note(stringResource(R.string.privileged_computer_text))
                Command(state.computerCommand)
                Text(stringResource(R.string.privileged_root), style = MaterialTheme.typography.bodyLarge)
                OutlinedButton(onClick = onRoot, enabled = idle && state.user == null) { Text(stringResource(R.string.privileged_root_start)) }
                if (state.shizuku != PrivilegedState.NOT_INSTALLED) {
                    Text(stringResource(R.string.privileged_shizuku), style = MaterialTheme.typography.bodyLarge)
                    Note(stringResource(if (state.shizuku == PrivilegedState.READY) R.string.privileged_shizuku_ready else R.string.privileged_shizuku_text))
                    OutlinedButton(onClick = onShizuku) { Text(stringResource(R.string.privileged_shizuku_open)) }
                }
            }
        }
    }
}

@Composable
private fun Status(state: PrivilegedSetupState) {
    val step = state.step
    val text = when {
        step is SetupStep.Pairing -> stringResource(R.string.privileged_pairing)
        step is SetupStep.Starting -> stringResource(R.string.privileged_starting)
        state.user == OwnPrivilegedService.User.ROOT -> stringResource(R.string.privileged_running_root)
        state.user == OwnPrivilegedService.User.SHELL -> stringResource(R.string.privileged_running)
        state.shizuku == PrivilegedState.READY -> stringResource(R.string.privileged_running_shizuku)
        else -> stringResource(R.string.privileged_not_running)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        if (step is SetupStep.Pairing || step is SetupStep.Starting) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
    if (step is SetupStep.Failed && state.user == null) {
        Text(step.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun CodeField(enabled: Boolean, onCode: (PairingInput) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val input = PairingInput.parse(text)
    Note(stringResource(R.string.privileged_code_split))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(stringResource(R.string.privileged_code_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
            modifier = Modifier.weight(1f),
        )
        Button(onClick = { input?.let(onCode) }, enabled = enabled && input != null) { Text(stringResource(R.string.privileged_code_pair)) }
    }
}

@Composable
private fun Command(command: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    SelectionContainer {
        Text(command, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    }
    OutlinedButton(onClick = { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("adb", command))) } }) {
        Text(stringResource(R.string.privileged_copy))
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
