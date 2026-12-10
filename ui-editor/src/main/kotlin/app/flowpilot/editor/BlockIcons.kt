package app.flowpilot.editor

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.automirrored.filled.PhoneCallback
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Announcement
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyOff
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.MarkChatRead
import androidx.compose.material.icons.filled.Message
import androidx.compose.material.icons.filled.MoveToInbox
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Pin
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.PlaylistRemove
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.SimCardDownload
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.SubdirectoryArrowRight
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.Textsms
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material.icons.filled.Wifi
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
        "flow.subroutine" to Icons.Filled.SubdirectoryArrowRight,
        "flow.go_to" to Icons.AutoMirrored.Filled.Redo,
        "flow.label" to Icons.AutoMirrored.Filled.Label,
        "flow.flow_start" to Icons.Filled.PlayCircle,
        "flow.flow_stop" to Icons.Filled.StopCircle,
        "general.android_version" to Icons.Filled.Android,
        "general.array_add" to Icons.Filled.PlaylistAdd,
        "general.array_remove" to Icons.Filled.PlaylistRemove,
        "general.array_set" to Icons.Filled.Edit,
        "general.destructuring_assign" to Icons.Filled.CallSplit,
        "general.dictionary_put" to Icons.Filled.Key,
        "general.dictionary_remove" to Icons.Filled.KeyOff,
        "concurrency.atomic_load" to Icons.Filled.Download,
        "concurrency.atomic_store" to Icons.Filled.Upload,
        "concurrency.atomic_add_load" to Icons.Filled.Add,
        "concurrency.atomic_compare_store" to Icons.Filled.CompareArrows,
        "concurrency.atomic_clear_all" to Icons.Filled.ClearAll,
        "concurrency.variables_give" to Icons.Filled.Send,
        "concurrency.variables_take" to Icons.Filled.MoveToInbox,
        "date_time.time_await" to Icons.Filled.Alarm,
        "date_time.time_window" to Icons.Filled.DateRange,
        "date_time.time_pick" to Icons.Filled.AccessTime,
        "date_time.date_pick" to Icons.Filled.CalendarMonth,
        "date_time.duration_pick" to Icons.Filled.HourglassTop,
        "date_time.time_zone_get" to Icons.Filled.Public,
        "flow.flow_pick" to Icons.Filled.AccountTree,
        "flow.flow_beginning_pick" to Icons.Filled.PlaylistPlay,
        "interface.toast_show" to Icons.Filled.Announcement,
        "interface.notification_show" to Icons.Filled.Notifications,
        "interface.notification_cancel" to Icons.Filled.NotificationsOff,
        "interface.dialog_message" to Icons.Filled.Info,
        "interface.dialog_confirm" to Icons.Filled.CheckCircle,
        "interface.dialog_input" to Icons.Filled.Keyboard,
        "interface.dialog_choice" to Icons.Filled.Checklist,
        "interface.dialog_number" to Icons.Filled.Pin,
        "interface.clipboard_get" to Icons.Filled.ContentPaste,
        "interface.clipboard_set" to Icons.Filled.ContentCopy,
        "telephony.call_incoming" to Icons.AutoMirrored.Filled.CallReceived,
        "telephony.call_outgoing" to Icons.AutoMirrored.Filled.CallMade,
        "telephony.call_state" to Icons.Filled.PhoneInTalk,
        "telephony.call_number" to Icons.Filled.Phone,
        "telephony.dial_number" to Icons.Filled.Dialpad,
        "telephony.call_end" to Icons.Filled.CallEnd,
        "telephony.call_answer" to Icons.AutoMirrored.Filled.PhoneCallback,
        "telephony.ussd_request" to Icons.Filled.Tag,
        "telephony.mobile_operator" to Icons.Filled.CellTower,
        "telephony.roaming" to Icons.Filled.TravelExplore,
        "telephony.subscription_pick" to Icons.Filled.SimCard,
        "telephony.subscription_default_get" to Icons.Filled.SimCardDownload,
        "messaging.sms_send" to Icons.AutoMirrored.Filled.Send,
        "messaging.sms_received" to Icons.Filled.Sms,
        "messaging.sms_sent" to Icons.Filled.MarkChatRead,
        "messaging.compose_sms" to Icons.Filled.Textsms,
        "messaging.compose_email" to Icons.Filled.Email,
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
