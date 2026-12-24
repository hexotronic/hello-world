package app.flowpilot.editor

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.ManageSearch
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.automirrored.filled.PhoneCallback
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material.icons.filled.Abc
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Adb
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.AddToHomeScreen
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.AdsClick
import androidx.compose.material.icons.filled.AirplanemodeActive
import androidx.compose.material.icons.filled.AirplanemodeInactive
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.AlarmAdd
import androidx.compose.material.icons.filled.AlarmOn
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.Announcement
import androidx.compose.material.icons.filled.Api
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Assistant
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Battery5Bar
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.BatteryUnknown
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.BedtimeOff
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material.icons.filled.Cable
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CarRental
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.CellWifi
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Coffee
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Contactless
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Dangerous
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DashboardCustomize
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.DataSaverOff
import androidx.compose.material.icons.filled.DataSaverOn
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DesktopAccessDisabled
import androidx.compose.material.icons.filled.DeveloperMode
import androidx.compose.material.icons.filled.DeviceThermostat
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.DevicesFold
import androidx.compose.material.icons.filled.DevicesOther
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.DoNotDisturb
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.Dock
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.DriveFolderUpload
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditCalendar
import androidx.compose.material.icons.filled.EditLocationAlt
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.EditNotifications
import androidx.compose.material.icons.filled.ElectricalServices
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.EnergySavingsLeaf
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Feedback
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FileCopy
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderDelete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Gesture
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.HeadsetMic
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.HideImage
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Http
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyOff
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardAlt
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.KeyboardReturn
import androidx.compose.material.icons.filled.KeyboardVoice
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Launch
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.LocationDisabled
import androidx.compose.material.icons.filled.LocationSearching
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.LockPerson
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.LowPriority
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.ManageSearch
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MarkChatRead
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Message
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MiscellaneousServices
import androidx.compose.material.icons.filled.Mms
import androidx.compose.material.icons.filled.MobileOff
import androidx.compose.material.icons.filled.MobiledataOff
import androidx.compose.material.icons.filled.ModeNight
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.MoveToInbox
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.MusicOff
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.NetworkCell
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.NetworkWifi
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.NoSim
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.NotificationsPaused
import androidx.compose.material.icons.filled.Outbox
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Password
import androidx.compose.material.icons.filled.PendingActions
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.PhonePaused
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoSizeSelectLarge
import androidx.compose.material.icons.filled.Pin
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.PlaylistRemove
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material.icons.filled.PortableWifiOff
import androidx.compose.material.icons.filled.PostAdd
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QueryStats
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Reply
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.RingVolume
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Rule
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.ScreenLockPortrait
import androidx.compose.material.icons.filled.ScreenLockRotation
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sell
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.SensorOccupied
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SettingsCell
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.SettingsInputComponent
import androidx.compose.material.icons.filled.SettingsInputHdmi
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.SettingsSuggest
import androidx.compose.material.icons.filled.SettingsVoice
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Shortcut
import androidx.compose.material.icons.filled.SignalCellular4Bar
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.SignalCellularConnectedNoInternet4Bar
import androidx.compose.material.icons.filled.SignalWifi4Bar
import androidx.compose.material.icons.filled.Signpost
import androidx.compose.material.icons.filled.SimCard
import androidx.compose.material.icons.filled.SimCardDownload
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SmartButton
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.SpeakerPhone
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StayCurrentPortrait
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SubdirectoryArrowRight
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.SyncDisabled
import androidx.compose.material.icons.filled.SyncLock
import androidx.compose.material.icons.filled.TableRows
import androidx.compose.material.icons.filled.TableView
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.TapAndPlay
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Textsms
import androidx.compose.material.icons.filled.Timelapse
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.UsbOff
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.VerticalSplit
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.VideoCameraBack
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.ViewQuilt
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VoiceOverOff
import androidx.compose.material.icons.filled.VolumeMute
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material.icons.filled.WbCloudy
import androidx.compose.material.icons.filled.Web
import androidx.compose.material.icons.filled.WhereToVote
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiFind
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.filled.WifiPassword
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material.icons.filled.WifiTetheringOff
import androidx.compose.material.icons.filled.Work
import androidx.compose.material.icons.filled.WorkOff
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
        "general.ai_agent" to Icons.Filled.SmartToy,
        "general.ai_talk" to Icons.Filled.RecordVoiceOver,
        "general.ai_ask" to Icons.Filled.AutoAwesome,
        "general.ai_decision" to Icons.Filled.Psychology,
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
        "interface.car_mode_enabled" to Icons.Filled.DirectionsCar,
        "interface.car_mode_set_state" to Icons.Filled.CarRental,
        "interface.color_pick" to Icons.Filled.Palette,
        "interface.device_docked" to Icons.Filled.Dock,
        "interface.device_secure" to Icons.Filled.Security,
        "interface.device_unlocked" to Icons.Filled.LockOpen,
        "interface.display_metrics_get" to Icons.Filled.AspectRatio,
        "interface.display_on" to Icons.Filled.StayCurrentPortrait,
        "interface.display_query" to Icons.Filled.Monitor,
        "interface.hardware_keyboard_visible" to Icons.Filled.KeyboardAlt,
        "interface.notification_action" to Icons.Filled.SmartButton,
        "interface.notification_interact" to Icons.Filled.TouchApp,
        "interface.notification_posted" to Icons.Filled.NotificationsActive,
        "interface.notification_snooze" to Icons.Filled.Snooze,
        "interface.screen_orientation" to Icons.Filled.ScreenRotation,
        "interface.screen_orientation_set" to Icons.Filled.ScreenLockRotation,
        "interface.wired_headset_plugged" to Icons.Filled.HeadsetMic,
        "interface.accessibility_button" to Icons.Filled.AccessibilityNew,
        "interface.device_lock" to Icons.Filled.LockPerson,
        "interface.fingerprint_gesture" to Icons.Filled.Fingerprint,
        "interface.fullscreen" to Icons.Filled.Fullscreen,
        "interface.inspect_layout" to Icons.Filled.AccountTree,
        "interface.inspect_text_edit" to Icons.Filled.EditNote,
        "interface.interact" to Icons.Filled.AdsClick,
        "interface.attention_light" to Icons.Filled.Lightbulb,
        "interface.assist_request" to Icons.Filled.Assistant,
        "interface.process_text_selection" to Icons.Filled.TextFields,
        "interface.process_text_set" to Icons.Filled.EditNote,
        "interface.widget_configure" to Icons.Filled.Widgets,
        "interface.interface_request" to Icons.Filled.DashboardCustomize,
        "interface.interface_layout_update" to Icons.Filled.ViewQuilt,
        "interface.interface_clicked" to Icons.Filled.TouchApp,
        "interface.interface_item_request" to Icons.Filled.ListAlt,
        "interface.interface_adapter_update" to Icons.Filled.ViewList,
        "interface.screensaver_setup" to Icons.Filled.Bedtime,
        "interface.screensaver_created" to Icons.Filled.NightsStay,
        "interface.wallpaper_setup" to Icons.Filled.Wallpaper,
        "interface.wallpaper_created" to Icons.Filled.AddToHomeScreen,
        "interface.dialog_web" to Icons.Filled.Web,
        "interface.icon_pick" to Icons.Filled.EmojiEmotions,
        "interface.feature_usage" to Icons.Filled.Insights,
        "interface.floating_button_show" to Icons.Filled.SmartButton,
        "interface.login_failed" to Icons.Filled.Password,
        "interface.media_button" to Icons.Filled.Headphones,
        "interface.notification_channel_pick" to Icons.Filled.NotificationsActive,
        "interface.quick_settings_tile_show" to Icons.Filled.GridView,
        "interface.interact_touch" to Icons.Filled.Gesture,
        "interface.key_pressed" to Icons.Filled.KeyboardCommandKey,
        "interface.key_send" to Icons.Filled.KeyboardReturn,
        "interface.key_send_characters" to Icons.Filled.Abc,
        "interface.screen_lock_set_state" to Icons.Filled.ScreenLockPortrait,
        "interface.software_keyboard_visible" to Icons.Filled.KeyboardHide,
        "interface.split_screen_mode_enabled" to Icons.Filled.VerticalSplit,
        "interface.toast_posted" to Icons.Filled.Feedback,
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
        "telephony.call_screening" to Icons.Filled.Shield,
        "telephony.call_screening_response" to Icons.Filled.VerifiedUser,
        "telephony.cell_signal_strength" to Icons.Filled.SignalCellular4Bar,
        "telephony.cell_tower_near" to Icons.Filled.CellTower,
        "telephony.cell_tower_pick" to Icons.Filled.SettingsInputAntenna,
        "telephony.mobile_service_state" to Icons.Filled.SignalCellularConnectedNoInternet4Bar,
        "telephony.mobile_network_preferred" to Icons.Filled.SettingsCell,
        "telephony.mobile_network_preferred_set" to Icons.Filled.CellWifi,
        "telephony.ringer_silence" to Icons.Filled.PhonePaused,
        "telephony.subscription_default_set" to Icons.Filled.SimCard,
        "telephony.subscription_set_state" to Icons.Filled.NoSim,
        "messaging.sms_send" to Icons.AutoMirrored.Filled.Send,
        "messaging.sms_received" to Icons.Filled.Sms,
        "messaging.sms_sent" to Icons.Filled.MarkChatRead,
        "messaging.compose_sms" to Icons.Filled.Textsms,
        "messaging.compose_email" to Icons.Filled.Email,
        "messaging.mms_send" to Icons.Filled.Mms,
        "messaging.compose_mms" to Icons.Filled.PermMedia,
        "content.content_shared" to Icons.Filled.IosShare,
        "content.content_offer" to Icons.Filled.Outbox,
        "content.content_offer_result" to Icons.Filled.Reply,
        "content.keychain_alias_pick" to Icons.Filled.VpnKey,
        "file.zip_compress" to Icons.Filled.Archive,
        "file.zip_extract" to Icons.Filled.Unarchive,
        "file.zip_list" to Icons.Filled.FolderZip,
        "file.file_monitor" to Icons.Filled.ManageSearch,
        "file.storage_media_list" to Icons.Filled.SdStorage,
        "file.storage_media_mounted" to Icons.Filled.SdCard,
        "file.file_apk_extract" to Icons.Filled.Android,
        "file.file_multipart_extract" to Icons.Filled.Difference,
        "messaging.email_send" to Icons.Filled.AlternateEmail,
        "file.delete" to Icons.Filled.Delete,
        "file.copy" to Icons.Filled.FileCopy,
        "file.move" to Icons.Filled.DriveFileMove,
        "file.exists" to Icons.Filled.FindInPage,
        "file.list" to Icons.AutoMirrored.Filled.List,
        "file.make_directory" to Icons.Filled.CreateNewFolder,
        "file.read_text" to Icons.AutoMirrored.Filled.Article,
        "file.write" to Icons.Filled.EditNote,
        "file.pick" to Icons.Filled.FolderOpen,
        "file.storage_space" to Icons.Filled.Storage,
        "content.account_pick" to Icons.Filled.AccountCircle,
        "content.account_generic_add" to Icons.Filled.Key,
        "content.pick" to Icons.Filled.AttachFile,
        "content.changed" to Icons.Filled.Sync,
        "content.read" to Icons.Filled.FileDownload,
        "content.write" to Icons.Filled.FileUpload,
        "content.query" to Icons.AutoMirrored.Filled.ManageSearch,
        "content.view" to Icons.Filled.Visibility,
        "content.account_sync_enabled" to Icons.Filled.SyncLock,
        "content.account_sync_request" to Icons.Filled.Sync,
        "content.account_sync_set_state" to Icons.Filled.SyncDisabled,
        "content.alarm" to Icons.Filled.AlarmOn,
        "content.alarm_add" to Icons.Filled.AlarmAdd,
        "content.calendar_event_add" to Icons.Filled.EditCalendar,
        "content.calendar_event_get" to Icons.Filled.Event,
        "content.calendar_event_query" to Icons.Filled.CalendarMonth,
        "content.calendar_pick" to Icons.Filled.CalendarToday,
        "content.contact_pick" to Icons.Filled.Contacts,
        "content.contact_query" to Icons.Filled.PersonSearch,
        "content.delete" to Icons.Filled.DeleteSweep,
        "content.insert" to Icons.Filled.PostAdd,
        "content.provider_call" to Icons.Filled.Api,
        "content.update" to Icons.Filled.EditNote,
        "content.database_modify" to Icons.Filled.TableRows,
        "content.database_query" to Icons.Filled.TableView,
        "content.timer_add" to Icons.Filled.HourglassTop,
        "settings.system_setting_get" to Icons.Filled.Tune,
        "settings.system_setting_set" to Icons.Filled.SettingsSuggest,
        "settings.ringer_mode" to Icons.Filled.VolumeUp,
        "settings.ringer_mode_set" to Icons.Filled.Vibration,
        "settings.screen_brightness" to Icons.Filled.BrightnessMedium,
        "settings.screen_brightness_set" to Icons.Filled.BrightnessHigh,
        "settings.screen_off_timeout" to Icons.Filled.ScreenLockPortrait,
        "settings.screen_off_timeout_set" to Icons.Filled.Timelapse,
        "settings.cm_profile" to Icons.Filled.ManageAccounts,
        "settings.cm_profile_set" to Icons.Filled.AccountTree,
        "settings.input_method_pick" to Icons.Filled.Keyboard,
        "settings.input_method_set" to Icons.Filled.KeyboardAlt,
        "settings.interruptions" to Icons.Filled.DoNotDisturbOn,
        "settings.interruptions_set" to Icons.Filled.DoNotDisturb,
        "settings.notification_policy_get" to Icons.Filled.NotificationsPaused,
        "settings.notification_policy_set" to Icons.Filled.EditNotifications,
        "settings.ringtone_get" to Icons.Filled.RingVolume,
        "settings.ringtone_set" to Icons.Filled.MusicNote,
        "settings.system_language_get" to Icons.Filled.Language,
        "settings.system_language_set" to Icons.Filled.Translate,
        "settings.system_property_get" to Icons.Filled.Memory,
        "settings.wallpaper_colors_get" to Icons.Filled.Palette,
        "settings.wallpaper_image_set" to Icons.Filled.Wallpaper,
        "settings.wallpaper_live_set" to Icons.Filled.Animation,
        "file.ftp_delete" to Icons.Filled.FolderDelete,
        "file.ftp_download" to Icons.Filled.FileDownload,
        "file.ftp_list" to Icons.Filled.FormatListBulleted,
        "file.ftp_make_directory" to Icons.Filled.CreateNewFolder,
        "file.ftp_upload" to Icons.Filled.FileUpload,
        "apps.app_notifications_enabled" to Icons.Filled.NotificationsActive,
        "apps.app_notifications_set_state" to Icons.Filled.NotificationsOff,
        "apps.app_notifications_priority_get" to Icons.Filled.LowPriority,
        "apps.app_notifications_priority_set" to Icons.Filled.PriorityHigh,
        "apps.app_notifications_visibility_get" to Icons.Filled.Visibility,
        "apps.app_notifications_visibility_set" to Icons.Filled.VisibilityOff,
        "apps.profile_quiet_mode_enabled" to Icons.Filled.Work,
        "apps.profile_quiet_mode_request" to Icons.Filled.WorkOff,
        "apps.log_await" to Icons.Filled.ReceiptLong,
        "apps.alternative_launch" to Icons.Filled.RocketLaunch,
        "apps.app_start_voice" to Icons.Filled.RecordVoiceOver,
        "apps.app_shortcut_install" to Icons.Filled.AddToHomeScreen,
        "apps.app_shortcut_update" to Icons.Filled.EditNote,
        "apps.app_shortcut_start" to Icons.Filled.Shortcut,
        "file.onedrive_upload" to Icons.Filled.CloudUpload,
        "file.onedrive_download" to Icons.Filled.CloudDownload,
        "file.onedrive_list" to Icons.Filled.Cloud,
        "file.onedrive_delete" to Icons.Filled.CloudOff,
        "file.onedrive_file_exists" to Icons.Filled.CloudDone,
        "file.onedrive_make_directory" to Icons.Filled.DriveFolderUpload,
        "file.gdrive_share" to Icons.Filled.Link,
        "battery.display_power_mode_set" to Icons.Filled.DesktopAccessDisabled,
        "battery.cpu_speed_get" to Icons.Filled.Memory,
        "battery.cpu_speed_set" to Icons.Filled.Speed,
        "media.media_store_remove" to Icons.Filled.HideImage,
        "apps.plugin_action" to Icons.Filled.Extension,
        "apps.plugin_decision" to Icons.Filled.Rule,
        "apps.plugin_event" to Icons.Filled.Bolt,
        "apps.shell_command_superuser" to Icons.Filled.AdminPanelSettings,
        "apps.adb_shell_command" to Icons.Filled.Adb,
        "apps.adb_protocol_set" to Icons.Filled.DeveloperMode,
        "file.gdrive_upload" to Icons.Filled.CloudUpload,
        "file.gdrive_download" to Icons.Filled.CloudDownload,
        "file.gdrive_list" to Icons.Filled.Cloud,
        "file.gdrive_delete" to Icons.Filled.CloudOff,
        "file.gdrive_file_exists" to Icons.Filled.CloudDone,
        "file.gdrive_make_directory" to Icons.Filled.DriveFolderUpload,
        "sensor.altitude" to Icons.Filled.Terrain,
        "sensor.rotation_speed" to Icons.Filled.RotateRight,
        "sensor.speed" to Icons.Filled.Speed,
        "sensor.ambient_light" to Icons.Filled.LightMode,
        "sensor.ambient_temperature" to Icons.Filled.DeviceThermostat,
        "sensor.atmospheric_pressure" to Icons.Filled.Compress,
        "sensor.device_acceleration" to Icons.Filled.Speed,
        "sensor.hinge_angle" to Icons.Filled.DevicesFold,
        "sensor.device_orientation" to Icons.Filled.ScreenRotation,
        "sensor.heart_rate" to Icons.Filled.MonitorHeart,
        "sensor.magnetic_field_strength" to Icons.Filled.Explore,
        "sensor.motion_gesture" to Icons.Filled.Gesture,
        "sensor.pedometer" to Icons.AutoMirrored.Filled.DirectionsWalk,
        "sensor.physical_activity" to Icons.AutoMirrored.Filled.DirectionsRun,
        "sensor.proximity" to Icons.Filled.SensorOccupied,
        "sensor.relative_humidity" to Icons.Filled.WaterDrop,
        "sensor.significant_motion" to Icons.Filled.Waves,
        "sensor.user_asleep" to Icons.Filled.Bedtime,
        "bluetooth.enabled" to Icons.Filled.Bluetooth,
        "bluetooth.set_state" to Icons.Filled.BluetoothDisabled,
        "bluetooth.device_connected" to Icons.Filled.BluetoothConnected,
        "bluetooth.device_connect" to Icons.Filled.BluetoothConnected,
        "bluetooth.device_disconnect" to Icons.Filled.BluetoothDisabled,
        "bluetooth.device_pair" to Icons.Filled.Link,
        "bluetooth.device_unpair" to Icons.Filled.LinkOff,
        "bluetooth.device_pick" to Icons.Filled.DevicesOther,
        "bluetooth.device_scan" to Icons.AutoMirrored.Filled.BluetoothSearching,
        "bluetooth.gatt_read" to Icons.Filled.BluetoothAudio,
        "bluetooth.tethering_enabled" to Icons.Filled.WifiTethering,
        "bluetooth.tethering_set_state" to Icons.Filled.WifiTetheringOff,
        "bluetooth.device_active_set" to Icons.Filled.Headphones,
        "bluetooth.sco_set_state" to Icons.Filled.HeadsetMic,
        "apps.shell_command" to Icons.Filled.Terminal,
        "apps.shell_command_privileged" to Icons.Filled.AdminPanelSettings,
        "apps.app_start" to Icons.Filled.Launch,
        "apps.app_decision" to Icons.Filled.PendingActions,
        "apps.service_start" to Icons.Filled.MiscellaneousServices,
        "apps.broadcast_send" to Icons.Filled.CellTower,
        "apps.broadcast_decision" to Icons.Filled.QuestionAnswer,
        "apps.broadcast_receive" to Icons.Filled.Podcasts,
        "apps.resolve_activity" to Icons.Filled.TravelExplore,
        "apps.resolve_receiver" to Icons.Filled.SettingsInputAntenna,
        "apps.resolve_service" to Icons.Filled.FindInPage,
        "apps.preferred_activity" to Icons.Filled.Star,
        "apps.app_installed" to Icons.Filled.InstallMobile,
        "apps.app_foreground" to Icons.Filled.Visibility,
        "apps.app_kill" to Icons.Filled.Dangerous,
        "apps.app_kill_background" to Icons.Filled.Block,
        "apps.app_list" to Icons.Filled.Apps,
        "apps.app_pick" to Icons.Filled.Checklist,
        "apps.app_usage" to Icons.Filled.QueryStats,
        "apps.app_clear_cache" to Icons.Filled.CleaningServices,
        "apps.app_op_mode" to Icons.Filled.Policy,
        "apps.app_op_mode_set" to Icons.Filled.Gavel,
        "location.geocoding" to Icons.Filled.Signpost,
        "location.geocoding_reverse" to Icons.Filled.Home,
        "location.location_at" to Icons.Filled.WhereToVote,
        "location.location_get" to Icons.Filled.MyLocation,
        "location.location_mock" to Icons.Filled.EditLocationAlt,
        "location.location_pick" to Icons.Filled.AddLocationAlt,
        "location.location_provider_enabled" to Icons.Filled.LocationSearching,
        "location.location_provider_set_state" to Icons.Filled.LocationDisabled,
        "location.location_show" to Icons.Filled.Map,
        "location.weather" to Icons.Filled.WbCloudy,
        "sound.audio_device_connected" to Icons.Filled.Headphones,
        "sound.audio_player_control" to Icons.Filled.SkipNext,
        "sound.audio_stream_muted" to Icons.Filled.VolumeOff,
        "sound.audio_stream_set_mute" to Icons.Filled.VolumeMute,
        "sound.audio_volume" to Icons.Filled.VolumeUp,
        "sound.audio_volume_set" to Icons.Filled.Tune,
        "sound.camera_available" to Icons.Filled.CameraAlt,
        "sound.flashlight_enabled" to Icons.Filled.FlashlightOn,
        "sound.flashlight_set_state" to Icons.Filled.FlashlightOff,
        "sound.media_playing" to Icons.Filled.PlayCircle,
        "sound.microphone_muted" to Icons.Filled.MicOff,
        "sound.microphone_set_mute" to Icons.Filled.Mic,
        "sound.ringtone_pick" to Icons.Filled.LibraryMusic,
        "sound.sound_play" to Icons.Filled.MusicNote,
        "sound.sound_stop" to Icons.Filled.MusicOff,
        "sound.speak_file" to Icons.Filled.RecordVoiceOver,
        "sound.speak" to Icons.Filled.RecordVoiceOver,
        "sound.speak_stop" to Icons.Filled.VoiceOverOff,
        "sound.speak_to_file" to Icons.Filled.AudioFile,
        "sound.speakerphone_on" to Icons.Filled.Speaker,
        "sound.speakerphone_set_state" to Icons.Filled.SpeakerPhone,
        "sound.tone_play" to Icons.Filled.Dialpad,
        "sound.tone_stop" to Icons.Filled.StopCircle,
        "sound.vibrate" to Icons.Filled.Vibration,
        "sound.vibrate_stop" to Icons.Filled.MobileOff,
        "sound.audio_record" to Icons.Filled.FiberManualRecord,
        "sound.audio_record_stop" to Icons.Filled.Stop,
        "sound.sound_level" to Icons.Filled.GraphicEq,
        "sound.speech_recognition" to Icons.Filled.KeyboardVoice,
        "sound.audio_device_recording" to Icons.Filled.SettingsVoice,
        "media.image_load" to Icons.Filled.Image,
        "media.image_unload" to Icons.Filled.HideImage,
        "media.image_write" to Icons.Filled.Save,
        "media.image_crop" to Icons.Filled.Crop,
        "media.image_flip" to Icons.Filled.Flip,
        "media.image_rescale" to Icons.Filled.PhotoSizeSelectLarge,
        "media.image_rotate" to Icons.AutoMirrored.Filled.RotateRight,
        "media.image_sample_color" to Icons.Filled.Colorize,
        "media.media_store_add" to Icons.Filled.PermMedia,
        "media.media_tags_read" to Icons.Filled.Sell,
        "media.qr_code_generate" to Icons.Filled.QrCode2,
        "media.capture_image" to Icons.Filled.PhotoCamera,
        "media.capture_video" to Icons.Filled.Videocam,
        "media.take_picture" to Icons.Filled.Camera,
        "media.video_record" to Icons.Filled.VideoCameraBack,
        "media.video_record_stop" to Icons.Filled.VideocamOff,
        "media.screenshot" to Icons.Filled.Screenshot,
        "connectivity.wifi_enabled" to Icons.Filled.Wifi,
        "connectivity.wifi_set_state" to Icons.Filled.WifiOff,
        "connectivity.airplane_mode_enabled" to Icons.Filled.AirplanemodeActive,
        "connectivity.airplane_mode_set_state" to Icons.Filled.AirplanemodeInactive,
        "connectivity.mobile_data_enabled" to Icons.Filled.NetworkCell,
        "connectivity.mobile_data_set_state" to Icons.Filled.MobiledataOff,
        "connectivity.nfc_enabled" to Icons.Filled.Nfc,
        "connectivity.nfc_set_state" to Icons.Filled.Nfc,
        "connectivity.data_network_default" to Icons.Filled.Public,
        "connectivity.mobile_data_network_type" to Icons.Filled.SignalCellularAlt,
        "connectivity.wifi_network_connected" to Icons.Filled.NetworkCheck,
        "connectivity.wifi_signal_strength" to Icons.Filled.SignalWifi4Bar,
        "connectivity.wifi_network_scan" to Icons.Filled.WifiFind,
        "connectivity.wifi_network_pick" to Icons.Filled.WifiPassword,
        "connectivity.http_request" to Icons.Filled.Http,
        "connectivity.http_accept" to Icons.AutoMirrored.Filled.CallReceived,
        "connectivity.http_response" to Icons.AutoMirrored.Filled.Reply,
        "connectivity.ping" to Icons.Filled.NetworkPing,
        "connectivity.wake_on_lan_send" to Icons.Filled.Lan,
        "connectivity.network_service_discover" to Icons.Filled.TravelExplore,
        "connectivity.network_throughput" to Icons.Filled.Speed,
        "connectivity.data_usage" to Icons.Filled.DataUsage,
        "connectivity.wifi_hotspot_enabled" to Icons.Filled.WifiTethering,
        "connectivity.usb_device_attached" to Icons.Filled.Usb,
        "connectivity.usb_configured" to Icons.Filled.Cable,
        "connectivity.restrict_background_data_enabled" to Icons.Filled.DataSaverOn,
        "connectivity.restrict_background_data_set_state" to Icons.Filled.DataSaverOff,
        "connectivity.infrared_transmit" to Icons.Filled.SettingsRemote,
        "connectivity.nfc_tag_scanned" to Icons.Filled.Contactless,
        "connectivity.nfc_tag_write" to Icons.Filled.TapAndPlay,
        "connectivity.wifi_network_connect" to Icons.Filled.NetworkWifi,
        "connectivity.wifi_hotspot_set_state" to Icons.Filled.PortableWifiOff,
        "connectivity.wifi_hotspot_clients_connected" to Icons.Filled.Devices,
        "connectivity.usb_tethering_enabled" to Icons.Filled.SettingsInputHdmi,
        "connectivity.usb_tethering_set_state" to Icons.Filled.UsbOff,
        "connectivity.ethernet_tethering_set_state" to Icons.Filled.SettingsEthernet,
        "connectivity.usb_configuration_set" to Icons.Filled.SettingsInputComponent,
        "battery.power_save_mode_enabled" to Icons.Filled.BatterySaver,
        "battery.power_save_mode_set_state" to Icons.Filled.EnergySavingsLeaf,
        "interface.night_mode_enabled" to Icons.Filled.DarkMode,
        "interface.night_mode_set_state" to Icons.Filled.ModeNight,
        "battery.charging" to Icons.Filled.BatteryChargingFull,
        "battery.level" to Icons.Filled.Battery5Bar,
        "battery.properties" to Icons.Filled.BatteryUnknown,
        "battery.power_source_plugged" to Icons.Filled.ElectricalServices,
        "battery.device_interactive" to Icons.Filled.TouchApp,
        "battery.device_doze_mode_active" to Icons.Filled.Bedtime,
        "battery.device_doze_mode_set_state" to Icons.Filled.BedtimeOff,
        "battery.device_keep_awake" to Icons.Filled.Coffee,
        "battery.device_reboot" to Icons.Filled.RestartAlt,
        "battery.device_restart" to Icons.Filled.Autorenew,
        "battery.device_shutdown" to Icons.Filled.PowerSettingsNew,
        "battery.display_power_mode" to Icons.Filled.Monitor,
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
