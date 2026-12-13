package app.flowpilot.ui.dialog

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.flowpilot.blocks.BluetoothHost
import app.flowpilot.blocks.ContentHosts
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.DialogResult
import app.flowpilot.data.FlowRepository
import app.flowpilot.data.LoadedFlow
import app.flowpilot.engine.blocks.FlowBeginningBlock
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.model.ParamValue
import app.flowpilot.runtime.DialogController
import app.flowpilot.ui.theme.FlowPilotTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import javax.inject.Inject

/**
 * Window of one flow dialog (see [DialogController]). It closes itself when the dialog is answered
 * elsewhere, times out or its fiber stops.
 */
@AndroidEntryPoint
class DialogActivity : ComponentActivity() {
    @Inject lateinit var dialogs: DialogController
    @Inject lateinit var flows: FlowRepository
    @Inject lateinit var content: ContentHosts
    @Inject lateinit var bluetooth: BluetoothHost
    @Inject lateinit var location: app.flowpilot.blocks.LocationHost
    @Inject lateinit var settings: app.flowpilot.settings.AppSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        val id = intent.getIntExtra(DialogController.EXTRA_ID, 0)
        setContent {
            FlowPilotTheme {
                val pending by dialogs.pending.collectAsStateWithLifecycle()
                val dialog = pending[id]
                LaunchedEffect(dialog == null) { if (dialog == null) finish() }
                if (dialog != null) {
                    fun answer(result: DialogResult) {
                        dialogs.answer(id, result)
                        finish()
                    }
                    BackHandler { answer(DialogResult.Cancelled) }
                    val request = dialog.request
                    val choices by produceState<List<FlowChoice>?>(null, request) {
                        value = if (request is DialogRequest.FlowPick) loadChoices(request.beginnings) else emptyList()
                    }
                    val devices by produceState<BluetoothPickState?>(null, request) {
                        if (request is DialogRequest.BluetoothPick) bluetoothPickStates(bluetooth, request).collect { value = it }
                    }
                    // File pick? browses the file system itself when FlowPilot may access all files
                    // (as Automate's own file chooser); otherwise, and for the other picks, the
                    // system screens are used
                    val fileRoot = if (request is DialogRequest.FilePick && hasFileAccess()) content.storage.root else null
                    if (request is DialogRequest.KeychainPick) {
                        KeychainPicker(request, ::answer)
                    } else if (request is DialogRequest.SystemPick && fileRoot == null) {
                        SystemPicker(request, content.storage.root, ::answer)
                    } else {
                        val isMap = request is DialogRequest.LocationPick
                        val tiles = remember(isMap) { if (isMap) OsmTiles(applicationContext) else null }
                        val here = remember(isMap) {
                            if (isMap) location.lastKnown(app.flowpilot.blocks.LocationProvider.BALANCED)?.let { it.latitude to it.longitude }
                            else null
                        }
                        DialogContent(
                            dialog.origin.flowTitle, request, choices, ::answer, fileRoot, devices,
                            firstDayOfWeek = settings.state.value.firstDayOfWeek,
                            tiles = tiles,
                            deviceLocation = here,
                        )
                    }
                }
            }
        }
    }

    private fun hasFileAccess() = runCatching { content.storage.checkAccess() }.isSuccess

    /** Flows (or their visible Flow beginning blocks) for Flow pick? / Flow beginning pick?. */
    private suspend fun loadChoices(beginnings: Boolean): List<FlowChoice> {
        val summaries = flows.observeSummaries().first().sortedBy { it.title.lowercase() }
        if (!beginnings) return summaries.map { FlowChoice(it.id, it.title, it.description, null, null) }
        return summaries.flatMap { summary ->
            val flow = (flows.load(summary.id) as? LoadedFlow.Ok)?.flow ?: return@flatMap emptyList()
            flow.blocks.filter { it.type == FlowBeginningBlock.typeId }
                .filter { ((it.params["hideFromStartList"] as? ParamValue.Fixed)?.value as? JsonPrimitive)?.booleanOrNull != true }
                .map { FlowChoice(flow.id, flow.title, flow.description, it.id, it.paramText("title") ?: "Flow beginning ${it.id}") }
        }
    }
}
