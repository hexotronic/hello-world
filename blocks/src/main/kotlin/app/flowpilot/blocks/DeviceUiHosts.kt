package app.flowpilot.blocks

import app.flowpilot.engine.PermissionSpec
import app.flowpilot.expression.Value
import kotlinx.coroutines.flow.Flow
import java.io.File

/** Dock kinds of Device docked?; [value] is Intent.EXTRA_DOCK_STATE_* (RESEARCH §31). */
enum class DockKind(val id: String, val label: String, val value: Int) {
    DESK("desk", "Desk", 1),
    CAR("car", "Car", 2),
    ANALOG_DESK("analog_desk", "Analog desk", 3),
    DIGITAL_DESK("digital_desk", "Digital desk", 4),
}

/** A connected display; bounds in pixels as [left, top, right, bottom]. */
data class DisplayInfo(
    val id: Int,
    val name: String,
    /** Display.FLAG_* bits. */
    val flags: Int,
    val on: Boolean,
    val bounds: List<Int>,
    val density: Double,
    /** 0, 90, 180 or 270. */
    val rotation: Int,
    val refreshRate: Double,
)

/** Display.FLAG_* bits offered by Display query. */
object DisplayFlags {
    val ALL = listOf(
        Triple("secure", "Secure", 2),
        Triple("supports_protected_buffers", "Supports protected buffers", 1),
        Triple("private", "Private", 4),
        Triple("presentation", "Presentation", 8),
        Triple("round", "Round", 16),
    )
}

/** A wired headset or headphone. */
data class HeadsetInfo(val name: String?, val microphone: Boolean)

/** What a [DeviceUiHost.changes] flow reports. */
enum class UiStateKind { CAR_MODE, DOCK, LOCK, DISPLAY, CONFIGURATION, HEADSET }

/** Screen orientations of Screen orientation set; [value] is ActivityInfo.SCREEN_ORIENTATION_*. */
enum class ScreenOrientation(val id: String, val label: String, val value: Int) {
    UNSPECIFIED("unspecified", "Unspecified", -1),
    PORTRAIT("portrait", "Portrait", 1),
    LANDSCAPE("landscape", "Landscape", 0),
    REVERSE_PORTRAIT("reverse_portrait", "Reverse portrait", 9),
    REVERSE_LANDSCAPE("reverse_landscape", "Reverse landscape", 8),
    SENSOR_PORTRAIT("sensor_portrait", "Sensor portrait", 7),
    SENSOR_LANDSCAPE("sensor_landscape", "Sensor landscape", 6),
    FULL_SENSOR("full_sensor", "Full sensor", 10),
    NO_SENSOR("no_sensor", "No sensor", 5),
    LOCKED("locked", "Locked", 14),
    ;

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id }
    }
}

/** Device and screen state of the Interface blocks of 0.23.0. */
interface DeviceUiHost {
    fun carMode(): Boolean

    fun setCarMode(enabled: Boolean, goHome: Boolean)

    /** Intent.EXTRA_DOCK_STATE of the last dock event, 0 = undocked. */
    fun dockState(): Int

    /** Secure lock screen (PIN, pattern, password), or a locked SIM unless [ignoreSim]. */
    fun secure(ignoreSim: Boolean): Boolean

    /** False while the keyguard is shown. */
    fun unlocked(): Boolean

    fun displays(): List<DisplayInfo>

    fun hardKeyboardVisible(): Boolean

    /** True for portrait, false for landscape. */
    fun portrait(): Boolean

    fun headsets(): List<HeadsetInfo>

    /** Emits each time the state of [kind] may have changed. */
    fun changes(kind: UiStateKind): Flow<Unit>

    /**
     * Forces the screen orientation for [key] (a fiber) with an invisible overlay; null releases
     * it. Needs the "appear on top" privilege.
     */
    fun forceOrientation(key: String, orientation: Int?)
}

/** A status bar notification seen through the notification listener. */
data class PostedNotification(
    /** StatusBarNotification key, used as "Notification id". */
    val key: String,
    val packageName: String,
    val channelId: String?,
    val title: String?,
    val message: String?,
    val ticker: String?,
    val persons: List<String>,
    val category: String?,
    val whenMillis: Long,
    val extras: Value,
    val actions: List<String>,
    /** Notification.flags. */
    val flags: Int,
    /** Notification.visibility: 1 public, 0 private, -1 secret. */
    val visibility: Int,
    val hasPicture: Boolean = false,
)

/** A notification that was posted (or updated) or removed; [reason] is NotificationListenerService.REASON_*. */
data class NotificationEvent(val notification: PostedNotification, val posted: Boolean, val reason: Int?)

/** Notification flags offered as Exclude flags; values are Notification.FLAG_*. */
object NotificationFlags {
    val ALL = listOf(
        Triple("ongoing", "Ongoing event", 0x2),
        Triple("insistent", "Insistent", 0x4),
        Triple("only_alert_once", "Only alert once", 0x8),
        Triple("auto_cancel", "Auto cancel", 0x10),
        Triple("no_clear", "No clear", 0x20),
        Triple("foreground_service", "Foreground service", 0x40),
        Triple("local_only", "Local only", 0x100),
        Triple("group_summary", "Group summary", 0x200),
        Triple("bubble", "Bubble", 0x1000),
    )

    /** Automate's removal reason bit of a REASON_* code: 1 << (reason − 1). */
    fun removalBit(reason: Int): Long = if (reason in 1..62) 1L shl (reason - 1) else 0L
}

/** Actions of Notification interact. */
enum class NotificationInteraction(val id: String, val label: String) {
    CLICK("click", "Click"),
    DISMISS("dismiss", "Dismiss"),
    ACTION_1("action_1", "Action primary"),
    ACTION_2("action_2", "Action secondary"),
    ACTION_3("action_3", "Action tertiary"),
    ACTION_4("action_4", "Action 4"),
    ACTION_5("action_5", "Action 5"),
    ;

    /** Index of the action button, or null for click and dismiss. */
    val actionIndex: Int? get() = if (ordinal >= ACTION_1.ordinal) ordinal - ACTION_1.ordinal else null
}

/** Notifications of all apps, through FlowPilot's notification listener. */
interface NotificationListenerHost {
    /** Fails with a BlockFailure if notification access isn't granted or the listener isn't connected. */
    fun checkAccess()

    fun active(): List<PostedNotification>

    fun events(): Flow<NotificationEvent>

    /** Saves the big picture of notification [key] as JPEG; false if it has none. */
    fun savePicture(key: String, file: File): Boolean

    /** Clicks, dismisses or presses an action of notification [key]; [text] answers a quick reply. */
    fun interact(key: String, interaction: NotificationInteraction, text: String?)

    fun snooze(key: String, millis: Long)

    /** Key of FlowPilot's own shown notification with id [id] (Notification show), or null. */
    fun ownKey(id: Int): String?
}

object NotificationPermissions {
    internal val access = PermissionSpec(SoundPermissions.NOTIFICATION_LISTENER, "notification access")
}

/** Hosts of the device state and notification blocks of 0.23.0. */
data class DeviceUiHosts(val device: DeviceUiHost, val listener: NotificationListenerHost)
