package app.flowpilot.editor

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.Message
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.ui.graphics.vector.ImageVector
import app.flowpilot.engine.BlockCategory

/** Tile icons (Material Symbols, Apache 2.0): per block type where it helps, else per category. */
object BlockIcons {
    private val byType: Map<String, ImageVector> = mapOf(
        "flow.flow_beginning" to Icons.Filled.PlayArrow,
        "flow.fork" to Icons.AutoMirrored.Filled.CallSplit,
        "flow.fiber_stop" to Icons.Filled.Stop,
        "flow.fiber_stopped" to Icons.Outlined.HourglassEmpty,
        "flow.failure_catch" to Icons.Filled.Shield,
        "flow.log_append" to Icons.AutoMirrored.Filled.Notes,
        "general.variable_set" to Icons.Filled.DataObject,
        "general.expression_decision" to Icons.Filled.Help,
        "general.for_each" to Icons.Filled.Loop,
        "date_time.delay" to Icons.Filled.Timer,
    )

    fun of(typeId: String, category: BlockCategory?): ImageVector =
        byType[typeId] ?: category?.let(::of) ?: Icons.Filled.Widgets

    fun of(category: BlockCategory): ImageVector = when (category) {
        BlockCategory.APPS -> Icons.Filled.Apps
        BlockCategory.BATTERY_POWER -> Icons.Filled.BatteryChargingFull
        BlockCategory.CAMERA_SOUND -> Icons.Filled.PhotoCamera
        BlockCategory.CONCURRENCY -> Icons.Filled.Hub
        BlockCategory.CONNECTIVITY -> Icons.Filled.Wifi
        BlockCategory.CONTENT -> Icons.Filled.Category
        BlockCategory.DATE_TIME -> Icons.Filled.Schedule
        BlockCategory.FILE_STORAGE -> Icons.Filled.Folder
        BlockCategory.FLOW -> Icons.AutoMirrored.Filled.CallSplit
        BlockCategory.GENERAL -> Icons.Filled.DataObject
        BlockCategory.INTERFACE -> Icons.Filled.Widgets
        BlockCategory.LOCATION -> Icons.Filled.Place
        BlockCategory.MESSAGING -> Icons.Filled.Message
        BlockCategory.SENSOR -> Icons.Filled.Sensors
        BlockCategory.SETTINGS -> Icons.Filled.Settings
        BlockCategory.TELEPHONY -> Icons.Filled.Call
    }
}
