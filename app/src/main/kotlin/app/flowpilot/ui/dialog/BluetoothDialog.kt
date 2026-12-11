package app.flowpilot.ui.dialog

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.flowpilot.R
import app.flowpilot.blocks.BluetoothHost
import app.flowpilot.blocks.BtDevice
import app.flowpilot.blocks.BtDeviceClass
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.DialogResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.runningFold

/** Devices of Bluetooth device pick? as far as found; [searching] while discovery runs. */
data class BluetoothPickState(val devices: List<BtDevice>, val searching: Boolean, val error: String? = null)

/**
 * The live device list of [request]: paired devices first, then each device discovery finds,
 * filtered by the request's device type and paired setting.
 */
internal fun bluetoothPickStates(bt: BluetoothHost, request: DialogRequest.BluetoothPick): Flow<BluetoothPickState> = flow {
    val type = request.deviceType?.let { BtDeviceClass.byId(it) }
    val searching = request.paired != true
    emit(BluetoothPickState(emptyList(), searching))
    emitAll(
        bt.discover().runningFold(BluetoothPickState(emptyList(), searching)) { state, device ->
            val fits = BtDeviceClass.matches(type, device.deviceClass) && (request.paired == null || device.paired == request.paired)
            if (!fits || state.devices.any { it.address == device.address }) state else state.copy(devices = state.devices + device)
        },
    )
}.catch { e -> emit(BluetoothPickState(emptyList(), false, e.message)) }

/** Short description of a device: address, device type, paired, signal strength. */
internal fun bluetoothDetail(device: BtDevice, pairedLabel: String): String = listOfNotNull(
    device.address,
    BtDeviceClass.ALL.lastOrNull { it.value != 0 && BtDeviceClass.matches(it, device.deviceClass) }?.label,
    pairedLabel.takeIf { device.paired },
    device.rssi?.let { "${it.toInt()} dBm" },
).joinToString(" · ")

@Composable
internal fun BluetoothDialog(state: BluetoothPickState?, onAnswer: (DialogResult) -> Unit) {
    if (state?.searching == true) LinearProgressIndicator(Modifier.fillMaxWidth())
    when {
        state == null -> Text(stringResource(R.string.dialog_loading))
        state.error != null -> Text(state.error, color = MaterialTheme.colorScheme.error)
        state.devices.isEmpty() -> Text(
            stringResource(if (state.searching) R.string.dialog_bt_searching else R.string.dialog_bt_none),
        )
        else -> {
            val paired = stringResource(R.string.dialog_bt_paired)
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(state.devices, key = { it.address }) { device ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                onAnswer(DialogResult.Picked(listOf(device.address, device.name, device.deviceClass.toString())))
                            }
                            .padding(vertical = 10.dp),
                    ) {
                        Text(device.name ?: device.address, style = MaterialTheme.typography.bodyLarge)
                        Text(bluetoothDetail(device, paired), style = MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider()
                }
            }
        }
    }
    Buttons(onCancel = { onAnswer(DialogResult.Cancelled) }, ok = null)
}
