package app.flowpilot

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.res.stringResource
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import app.flowpilot.data.FlowTransfer
import app.flowpilot.engine.BlockRegistry
import app.flowpilot.engine.FlowEngine
import app.flowpilot.ui.common.FileTransfers
import app.flowpilot.ui.common.transferMessage
import app.flowpilot.ui.nav.FlowPilotNavigation
import app.flowpilot.settings.AppSettings
import app.flowpilot.ui.theme.FlowPilotTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var registry: BlockRegistry
    @Inject lateinit var transfer: FlowTransfer
    @Inject lateinit var engine: FlowEngine
    @Inject lateinit var settings: AppSettings

    /** The recovery link was opened; ask before stopping everything. */
    private val askStopAll = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so the system bar icons are always light.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            FlowPilotTheme {
                FlowPilotNavigation(registry, alwaysEditFlowchart = { settings.state.value.alwaysEditFlowchart })
                if (askStopAll.value) {
                    AlertDialog(
                        onDismissRequest = { askStopAll.value = false },
                        title = { Text(stringResource(R.string.settings_stop_all)) },
                        text = { Text(stringResource(R.string.settings_stop_all_text)) },
                        confirmButton = {
                            TextButton(onClick = {
                                askStopAll.value = false
                                lifecycleScope.launch { engine.stopAll() }
                            }) { Text(stringResource(R.string.settings_stop_all_confirm)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { askStopAll.value = false }) { Text(stringResource(android.R.string.cancel)) }
                        },
                    )
                }
            }
        }
        if (savedInstanceState == null) handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** Flow files opened or shared from other apps, and the recovery link flowpilot://stop_all_flows. */
    private fun handle(intent: Intent?) {
        intent ?: return
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        if (uri?.scheme == STOP_SCHEME && uri.host == STOP_HOST) {
            askStopAll.value = true
            return
        }
        if (uri == null) return
        lifecycleScope.launch {
            val message = try {
                transferMessage(this@MainActivity, transfer.import(FileTransfers.readText(this@MainActivity, uri)), restored = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                getString(R.string.transfer_failed, e.message ?: e.toString())
            }
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
        }
    }

    private companion object {
        const val STOP_SCHEME = "flowpilot"
        const val STOP_HOST = "stop_all_flows"
    }
}
