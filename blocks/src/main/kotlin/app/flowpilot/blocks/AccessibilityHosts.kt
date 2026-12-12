package app.flowpilot.blocks

import app.flowpilot.engine.PermissionSpec
import app.flowpilot.expression.Value
import kotlinx.coroutines.flow.Flow
import kotlin.math.hypot
import kotlin.math.roundToLong

/** Actions of Interact that need no UI element; [value] is AccessibilityService.GLOBAL_ACTION_*. */
enum class GlobalAction(val id: String, val label: String, val value: Int, val minSdk: Int = 26) {
    BACK("back", "Back", 1),
    HOME("home", "Home", 2),
    RECENTS("recents", "Recent apps", 3),
    NOTIFICATIONS("notifications", "Notifications", 4),
    QUICK_SETTINGS("quick_settings", "Quick settings", 5),
    POWER_DIALOG("power_dialog", "Power dialog", 6),
    TOGGLE_SPLIT_SCREEN("toggle_split_screen", "Toggle split-screen", 7, 24),
    LOCK_SCREEN("lock_screen", "Lock screen", 8, 28),
    TAKE_SCREENSHOT("take_screenshot", "Take screenshot", 9, 28),
    HEADSET_HOOK("headset_hook", "Headset button", 10, 31),
    ALL_APPS("all_apps", "All apps", 14, 31),
    DISMISS_NOTIFICATION_SHADE("dismiss_notification_shade", "Dismiss notification shade", 15, 31),

    /** Not an accessibility action: the system's keyboard chooser (InputMethodManager), value -1. */
    SHOW_INPUT_METHOD_PICKER("show_input_method_picker", "Show input method picker", -1),
}

/** Actions of Interact on one UI element (RESEARCH §32). */
enum class NodeAction(val id: String, val label: String) {
    INSPECT("inspect", "Inspect"),
    CLICK("click", "Click"),
    LONG_CLICK("long_click", "Long click"),
    CONTEXT_CLICK("context_click", "Context click"),
    PRESS_AND_HOLD("press_and_hold", "Press and hold"),
    FOCUS("focus", "Focus"),
    CLEAR_FOCUS("clear_focus", "Clear focus"),
    ACCESSIBILITY_FOCUS("accessibility_focus", "Accessibility focus"),
    SELECT("select", "Select"),
    CLEAR_SELECTION("clear_selection", "Clear selection"),
    SET_TEXT("set_text", "Set text"),
    SET_SELECTION("set_selection", "Set selection"),
    COPY("copy", "Copy"),
    CUT("cut", "Cut"),
    PASTE("paste", "Paste"),
    IME_ENTER("ime_enter", "IME enter"),
    SCROLL_FORWARD("scroll_forward", "Scroll forward"),
    SCROLL_BACKWARD("scroll_backward", "Scroll backward"),
    SCROLL_UP("scroll_up", "Scroll up"),
    SCROLL_DOWN("scroll_down", "Scroll down"),
    SCROLL_LEFT("scroll_left", "Scroll left"),
    SCROLL_RIGHT("scroll_right", "Scroll right"),
    SCROLL_TO_POSITION("scroll_to_position", "Scroll to position"),
    SHOW_ON_SCREEN("show_on_screen", "Show on screen"),
    EXPAND("expand", "Expand"),
    COLLAPSE("collapse", "Collapse"),
    DISMISS("dismiss", "Dismiss"),
    SET_PROGRESS("set_progress", "Set progress"),
    MOVE_WINDOW("move_window", "Move window"),
    NEXT_GRANULARITY("next_granularity", "Next at movement granularity"),
    PREVIOUS_GRANULARITY("previous_granularity", "Previous at movement granularity"),
    NEXT_HTML_ELEMENT("next_html_element", "Next HTML element"),
    PREVIOUS_HTML_ELEMENT("previous_html_element", "Previous HTML element"),
    SHOW_TOOLTIP("show_tooltip", "Show tooltip"),
    HIDE_TOOLTIP("hide_tooltip", "Hide tooltip"),
}

/** Touchscreen gestures of Interact touch. */
enum class TouchKind(val id: String, val label: String) {
    CLICK("click", "Click"),
    LONG_CLICK("long_click", "Long click"),
    DOUBLE_CLICK("double_click", "Double click"),
    SWIPE("swipe", "Swipe"),
    ZOOM_IN("zoom_in", "Zoom in"),
    ZOOM_OUT("zoom_out", "Zoom out"),
}

/** One pointer path of a gesture, in pixels; [startMillis] relative to the gesture start. */
data class GestureStroke(val points: List<Pair<Float, Float>>, val startMillis: Long, val durationMillis: Long)

/** A gesture in screen percent, speed in dp per second (null = default of the kind). */
data class TouchGesture(
    val kind: TouchKind,
    val x0: Double,
    val y0: Double,
    val x1: Double,
    val y1: Double,
    val speed: Double?,
    val displayId: Int,
) {
    /** The strokes on a display of [width] × [height] pixels with [density] pixels per dp. */
    fun strokes(width: Int, height: Int, density: Double): List<GestureStroke> {
        fun px(x: Double, size: Int) = (x / 100.0 * size).toFloat().coerceIn(0f, (size - 1).coerceAtLeast(0).toFloat())
        val a = px(x0, width) to px(y0, height)
        val b = px(x1, width) to px(y1, height)
        fun durationFor(from: Pair<Float, Float>, to: Pair<Float, Float>, defaultSpeed: Double): Long {
            val dp = hypot((to.first - from.first).toDouble(), (to.second - from.second).toDouble()) / density
            return (dp / (speed ?: defaultSpeed) * 1000).roundToLong().coerceAtLeast(1)
        }
        return when (kind) {
            TouchKind.CLICK -> listOf(GestureStroke(listOf(a), 0, TAP_MILLIS))
            TouchKind.LONG_CLICK -> listOf(GestureStroke(listOf(a), 0, LONG_PRESS_MILLIS))
            TouchKind.DOUBLE_CLICK -> listOf(
                GestureStroke(listOf(a), 0, TAP_MILLIS),
                GestureStroke(listOf(a), TAP_MILLIS + DOUBLE_TAP_GAP_MILLIS, TAP_MILLIS),
            )
            TouchKind.SWIPE -> listOf(GestureStroke(listOf(a, b), 0, durationFor(a, b, SWIPE_SPEED)))
            TouchKind.ZOOM_IN, TouchKind.ZOOM_OUT -> {
                val mid = (a.first + b.first) / 2 to (a.second + b.second) / 2
                val d = durationFor(mid, a, ZOOM_SPEED)
                if (kind == TouchKind.ZOOM_IN) {
                    listOf(GestureStroke(listOf(mid, a), 0, d), GestureStroke(listOf(mid, b), 0, d))
                } else {
                    listOf(GestureStroke(listOf(a, mid), 0, d), GestureStroke(listOf(b, mid), 0, d))
                }
            }
        }
    }

    companion object {
        const val SWIPE_SPEED = 1000.0
        const val ZOOM_SPEED = 250.0
        const val TAP_MILLIS = 50L
        const val LONG_PRESS_MILLIS = 800L
        const val DOUBLE_TAP_GAP_MILLIS = 100L
    }
}

/** A key event the accessibility service saw; [unicode]/[dead] as KeyEvent.getUnicodeChar splits them. */
data class KeyPress(val down: Boolean, val keyCode: Int, val meta: Int, val flags: Int, val unicode: Int?, val dead: Int?)

/** Which key events Key pressed waits for; [consume] keeps matching ones from other apps. */
data class KeyFilter(val keyCodes: Set<Int>, val meta: Int, val flags: Int, val consume: Boolean) {
    fun matches(key: KeyPress) =
        (keyCodes.isEmpty() || key.keyCode in keyCodes) && key.meta and meta == meta && key.flags and flags == flags

    companion object {
        /** KeyEvent.META_* offered as Key modifiers. */
        val MODIFIERS = listOf(
            Triple("shift", "Shift", 0x1), Triple("shift_left", "Shift left", 0x40), Triple("shift_right", "Shift right", 0x80),
            Triple("alt", "Alt", 0x2), Triple("alt_left", "Alt left", 0x10), Triple("alt_right", "Alt right", 0x20),
            Triple("ctrl", "Ctrl", 0x1000), Triple("ctrl_left", "Ctrl left", 0x2000), Triple("ctrl_right", "Ctrl right", 0x4000),
            Triple("meta", "Meta", 0x10000), Triple("meta_left", "Meta left", 0x20000), Triple("meta_right", "Meta right", 0x40000),
            Triple("sym", "Sym", 0x4), Triple("function", "Function", 0x8),
            Triple("caps_lock", "Caps lock", 0x100000), Triple("num_lock", "Num lock", 0x200000),
            Triple("scroll_lock", "Scroll lock", 0x400000),
        )

        /** KeyEvent.FLAG_* offered as Flags. */
        val FLAGS = listOf(
            Triple("soft_keyboard", "Soft keyboard", 0x2), Triple("from_system", "From system", 0x8),
            Triple("canceled", "Canceled", 0x20), Triple("virtual_hard_key", "Virtual hard key", 0x40),
            Triple("long_press", "Long press", 0x80), Triple("fallback", "Fallback", 0x400),
        )
    }
}

/** What Key send sends. */
enum class KeySendAction(val id: String, val label: String) {
    DOWN_UP("down_up", "Down & up"),
    DOWN("down", "Down"),
    UP("up", "Up"),
}

/** A change in a text field (Inspect text edit); [inputType] is the field's InputType bits. */
data class TextEdit(
    val packageName: String,
    val before: String?,
    val after: String?,
    val selectionStart: Int,
    val selectionEnd: Int,
    val maxLength: Int?,
    val inputType: Int,
)

/** Input types of Inspect text edit; a type also matches its sub-types. Values are InputType bits. */
enum class TextFieldKind(val id: String, val label: String) {
    TEXT("text", "Text"),
    MULTILINE("multiline", "Multirow text"),
    EMAIL("email", "E-mail address"),
    URI("uri", "URI"),
    PASSWORD("password", "Password"),
    NUMBER("number", "Number"),
    SIGNED_NUMBER("signed_number", "Signed number"),
    DECIMAL_NUMBER("decimal_number", "Decimal number"),
    PHONE("phone", "Phone number"),
    DATETIME("datetime", "Date & time"),
    ;

    fun matches(inputType: Int): Boolean {
        val cls = inputType and CLASS_MASK
        val variation = inputType and VARIATION_MASK
        return when (this) {
            TEXT -> cls == CLASS_TEXT
            MULTILINE -> cls == CLASS_TEXT && inputType and FLAG_MULTI_LINE != 0
            EMAIL -> cls == CLASS_TEXT && variation in setOf(0x20, 0xd0)
            URI -> cls == CLASS_TEXT && variation == 0x10
            PASSWORD -> (cls == CLASS_TEXT && variation in setOf(0x80, 0x90, 0xe0)) || (cls == CLASS_NUMBER && variation == 0x10)
            NUMBER -> cls == CLASS_NUMBER
            SIGNED_NUMBER -> cls == CLASS_NUMBER && inputType and FLAG_SIGNED != 0
            DECIMAL_NUMBER -> cls == CLASS_NUMBER && inputType and FLAG_DECIMAL != 0
            PHONE -> cls == CLASS_PHONE
            DATETIME -> cls == CLASS_DATETIME
        }
    }

    companion object {
        const val CLASS_MASK = 0xf
        const val VARIATION_MASK = 0xff0
        const val CLASS_TEXT = 1
        const val CLASS_NUMBER = 2
        const val CLASS_PHONE = 3
        const val CLASS_DATETIME = 4
        const val FLAG_MULTI_LINE = 0x20000
        const val FLAG_SIGNED = 0x1000
        const val FLAG_DECIMAL = 0x2000

        /** The most specific kind of [inputType], for the "Input type" output; null if none fits. */
        fun of(inputType: Int): TextFieldKind? = listOf(
            PASSWORD, EMAIL, URI, MULTILINE, SIGNED_NUMBER, DECIMAL_NUMBER, PHONE, DATETIME, NUMBER, TEXT,
        ).firstOrNull { it.matches(inputType) }
    }
}

/** A toast seen by the accessibility service. */
data class PostedToast(val packageName: String, val message: String)

/** Gestures on the fingerprint scanner; [value] is FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_*. */
enum class FingerprintGesture(val id: String, val label: String, val value: Int) {
    SWIPE_RIGHT("swipe_right", "Swipe right", 1),
    SWIPE_LEFT("swipe_left", "Swipe left", 2),
    SWIPE_UP("swipe_up", "Swipe up", 4),
    SWIPE_DOWN("swipe_down", "Swipe down", 8),
}

/** UI access through FlowPilot's accessibility service (RESEARCH §32). */
interface AccessibilityHost {
    /** Fails with a BlockFailure if the service isn't enabled or not connected. */
    fun checkAccess()

    /** The UI on screen; null if nothing matches [packageName] or strict mode rejected an incomplete layout. */
    fun snapshot(schema: UiSchema, packageName: String?, displayId: Int, strict: Boolean): UiSnapshot?

    /** Emits each time the UI of [packageName] (null = any) may have changed. */
    fun layoutChanges(packageName: String?): Flow<Unit>

    fun performGlobal(action: GlobalAction): Boolean

    /** Performs [action] on [node] (taken from [snapshot]); [argX]/[argY] as Interact documents them. */
    suspend fun perform(node: UiNode, action: NodeAction, argX: Value, argY: Value): Boolean

    /** Dispatches a gesture; false if it couldn't be dispatched or was cancelled. */
    suspend fun gesture(gesture: TouchGesture): Boolean

    /** Waits for a key event matching [filter]; consumed by the host while waiting if [KeyFilter.consume]. */
    suspend fun awaitKey(filter: KeyFilter): KeyPress

    /** Sends key events through the service's input connection (Android 13+); false if no text field is focused. */
    fun sendKey(action: KeySendAction, keyCode: Int, meta: Int): Boolean

    fun sendText(text: String): Boolean

    fun textEdits(): Flow<TextEdit>

    fun toasts(): Flow<PostedToast>

    fun softKeyboardVisible(): Boolean

    fun splitScreen(): Boolean

    /** Emits each time the windows on screen may have changed. */
    fun windowChanges(): Flow<Unit>

    /** Fingerprint gestures; fails if the device has no usable fingerprint gesture support. */
    fun fingerprintGestures(): Flow<FingerprintGesture>

    /** Clicks of the accessibility button of FlowPilot's button service on [displayId]. */
    fun accessibilityButtonClicks(displayId: Int): Flow<Unit>
}

/** Screen lock: device admin "lock now" and the per-fiber keyguard of Screen lock set state. */
interface LockHost {
    /** Fails with a BlockFailure if FlowPilot isn't a device administrator. */
    fun lockNow()

    /** Disables ([disabled]) or reenables the insecure keyguard for [key] (a fiber). */
    fun setKeyguardDisabled(key: String, disabled: Boolean)
}

/** Visibility of the system bars, observed by an invisible overlay (Fullscreen). */
data class BarState(val statusBarVisible: Boolean, val navigationBarVisible: Boolean)

interface SystemBarHost {
    /** The bar state now and after each change; needs "appear on top". */
    fun barStates(): Flow<BarState>
}

object AccessibilityPermissions {
    const val SERVICE = "android.permission.BIND_ACCESSIBILITY_SERVICE"
    const val BUTTON = "app.flowpilot.permission.ACCESSIBILITY_BUTTON"
    const val DEVICE_ADMIN = "android.permission.BIND_DEVICE_ADMIN"

    internal val service = PermissionSpec(SERVICE, "accessibility service")
    internal val button = PermissionSpec(BUTTON, "accessibility button service")
    internal val admin = PermissionSpec(DEVICE_ADMIN, "device administrator")
}

/** Hosts of the accessibility blocks of 0.24.0. */
data class AccessibilityHosts(val ui: AccessibilityHost, val lock: LockHost, val bars: SystemBarHost)
