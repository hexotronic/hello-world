package app.flowpilot.blocks.android

import android.content.Intent
import kotlinx.coroutines.flow.MutableSharedFlow
import app.flowpilot.blocks.LoginEvent
import android.view.inputmethod.InputMethodManager
import android.os.UserHandle
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import app.flowpilot.blocks.AccessibilityHost
import app.flowpilot.blocks.AccessibilityHosts
import app.flowpilot.blocks.BarState
import app.flowpilot.blocks.FingerprintGesture
import app.flowpilot.blocks.GlobalAction
import app.flowpilot.blocks.KeyFilter
import app.flowpilot.blocks.KeyPress
import app.flowpilot.blocks.KeySendAction
import app.flowpilot.blocks.LockHost
import app.flowpilot.blocks.NodeAction
import app.flowpilot.blocks.PostedToast
import app.flowpilot.blocks.SystemBarHost
import app.flowpilot.blocks.TextEdit
import app.flowpilot.blocks.TouchGesture
import app.flowpilot.blocks.UiDisplay
import app.flowpilot.blocks.UiNode
import app.flowpilot.blocks.UiSchema
import app.flowpilot.blocks.UiSnapshot
import app.flowpilot.blocks.UiWindow
import app.flowpilot.engine.BlockFailure
import app.flowpilot.expression.Value
import app.flowpilot.expression.toNumber
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Accessibility host on top of [FlowPilotAccessibilityService] (RESEARCH §32). */
class AndroidAccessibilityHost(private val context: Context) : AccessibilityHost {

    private fun service(): FlowPilotAccessibilityService {
        checkAccess()
        return FlowPilotAccessibilityService.instance ?: throw notConnected()
    }

    private fun notConnected() =
        BlockFailure("FlowPilot's accessibility service isn't connected, try again shortly", "IllegalStateException")

    override fun checkAccess() {
        if (!FlowPilotAccessibilityService.enabled(context)) {
            throw BlockFailure("FlowPilot's accessibility service isn't enabled in Android's accessibility settings", "SecurityException")
        }
        if (FlowPilotAccessibilityService.instance == null) throw notConnected()
    }

    // ---------------------------------------------------------------- layout

    override fun snapshot(schema: UiSchema, packageName: String?, displayId: Int, strict: Boolean): UiSnapshot? {
        val service = service()
        val budget = intArrayOf(MAX_NODES)
        return try {
            when (schema) {
                UiSchema.ACTIVE_WINDOW -> {
                    val root = activeRoot(service, packageName, displayId) ?: return null
                    UiSnapshot.of(node(root, strict, budget, 0))
                }
                UiSchema.DISPLAY_WINDOWS -> {
                    val windows = windowsOn(service, displayId)
                        .filter { packageName == null || it.root?.packageName?.toString() == packageName }
                    if (windows.isEmpty() && packageName != null) return null
                    UiSnapshot.of(UiDisplay(displayAttributes(displayId), windows.map { window(it, strict, budget) }))
                }
            }
        } catch (_: Incomplete) {
            null
        }
    }

    /** Layout unavailable in strict mode. */
    private class Incomplete : RuntimeException()

    private fun windowsOn(service: AccessibilityService, displayId: Int): List<AccessibilityWindowInfo> =
        if (Build.VERSION.SDK_INT >= 30) {
            service.windowsOnAllDisplays.get(displayId).orEmpty()
        } else {
            if (displayId == 0) service.windows.orEmpty() else emptyList()
        }

    private fun activeRoot(service: FlowPilotAccessibilityService, packageName: String?, displayId: Int): AccessibilityNodeInfo? {
        val windows = windowsOn(service, displayId)
        if (packageName == null) {
            if (displayId == 0) service.activeRoot()?.let { return it }
            return (windows.firstOrNull { it.isActive } ?: windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION })?.root
        }
        // the app's window that is active, else its topmost one
        val own = windows.filter { it.root?.packageName?.toString() == packageName }
        return (own.firstOrNull { it.isActive } ?: own.firstOrNull())?.root
    }

    private fun node(info: AccessibilityNodeInfo, strict: Boolean, budget: IntArray, depth: Int): UiNode {
        budget[0]--
        val children = ArrayList<UiNode>(info.childCount)
        for (i in 0 until info.childCount) {
            val child = if (budget[0] > 0 && depth < MAX_DEPTH) info.getChild(i) else null
            when {
                child != null -> children += node(child, strict, budget, depth + 1)
                strict -> throw Incomplete()
                else -> children += UiNode.omitted()
            }
        }
        return UiNode(info.className?.toString().orEmpty(), attributes(info), children, info)
    }

    private fun attributes(info: AccessibilityNodeInfo): Map<String, String> {
        val a = LinkedHashMap<String, String>()
        fun flag(name: String, value: Boolean) { if (value) a[name] = "true" }
        flag("checkable", info.isCheckable)
        flag("checked", info.isChecked)
        flag("clickable", info.isClickable)
        info.contentDescription?.let { a["contentDescription"] = it.toString() }
        a["enabled"] = info.isEnabled.toString()
        flag("focusable", info.isFocusable)
        flag("focused", info.isFocused)
        info.hintText?.let { a["hint"] = it.toString() }
        info.viewIdResourceName?.let { a["id"] = it }
        if (info.inputType != 0) a["inputType"] = "0x" + Integer.toHexString(info.inputType)
        val r = Rect().also(info::getBoundsInScreen)
        a["layout_x"] = r.left.toString()
        a["layout_y"] = r.top.toString()
        a["layout_width"] = r.width().toString()
        a["layout_height"] = r.height().toString()
        flag("longClickable", info.isLongClickable)
        flag("password", info.isPassword)
        flag("scrollable", info.isScrollable)
        flag("selected", info.isSelected)
        flag("editable", info.isEditable)
        flag("accessibilityFocused", info.isAccessibilityFocused)
        if (!info.isVisibleToUser) a["visible"] = "false"
        info.text?.let { a["text"] = it.toString() }
        return a
    }

    private fun window(info: AccessibilityWindowInfo, strict: Boolean, budget: IntArray): UiWindow {
        val a = LinkedHashMap<String, String>()
        if (info.isActive) a["active"] = "true"
        if (info.isFocused) a["focused"] = "true"
        a["id"] = info.id.toString()
        val root = info.root
        root?.packageName?.let { a["packageName"] = it.toString() }
        info.title?.let { a["title"] = it.toString() }
        val r = Rect().also(info::getBoundsInScreen)
        a["layout_x"] = r.left.toString()
        a["layout_y"] = r.top.toString()
        a["layout_width"] = r.width().toString()
        a["layout_height"] = r.height().toString()
        a["windowType"] = when (info.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> "application"
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "input_method"
            AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "accessibility_overlay"
            AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "split_screen_divider"
            6 -> "magnification_overlay"
            else -> info.type.toString()
        }
        val layout = when {
            root != null -> node(root, strict, budget, 0)
            strict -> throw Incomplete()
            else -> UiNode.omitted()
        }
        val children = (0 until info.childCount).mapNotNull { info.getChild(it) }.map { window(it, strict, budget) }
        return UiWindow(a, layout, children)
    }

    private fun displayAttributes(displayId: Int): Map<String, String> {
        val a = LinkedHashMap<String, String>()
        a["id"] = displayId.toString()
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(displayId) ?: return a
        a["label"] = display.name
        a["rotation"] = (display.rotation * 90).toString()
        if (Build.VERSION.SDK_INT >= 30) {
            val bounds = context.createDisplayContext(display).getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            a["layout_width"] = bounds.width().toString()
            a["layout_height"] = bounds.height().toString()
        } else {
            val size = android.graphics.Point()
            @Suppress("DEPRECATION")
            display.getRealSize(size)
            a["layout_width"] = size.x.toString()
            a["layout_height"] = size.y.toString()
        }
        return a
    }

    override fun layoutChanges(packageName: String?): Flow<Unit> {
        service()
        return FlowPilotAccessibilityService.layoutEvents
            .filter { packageName == null || it == null || it == packageName }
            .map { }
    }

    // ---------------------------------------------------------------- actions

    override fun performGlobal(action: GlobalAction): Boolean {
        if (action == GlobalAction.SHOW_INPUT_METHOD_PICKER) {
            // Needs a window of FlowPilot's in front; the accessibility service has one ⚠ (RESEARCH §34).
            val service = service()
            service.getSystemService(InputMethodManager::class.java).showInputMethodPicker()
            return true
        }
        val service = service()
        if (Build.VERSION.SDK_INT < action.minSdk) {
            throw BlockFailure("${action.label} needs Android ${sdkName(action.minSdk)} or newer", "UnsupportedOperationException")
        }
        return service.performGlobalAction(action.value)
    }

    override suspend fun perform(node: UiNode, action: NodeAction, argX: Value, argY: Value): Boolean {
        service()
        val info = node.ref as? AccessibilityNodeInfo ?: return false
        if (!info.refresh()) return false
        val args = Bundle()
        fun int(v: Value, label: String): Int {
            val n = v.toNumber()
            if (n.isNaN()) throw BlockFailure("Invalid argument $label: '${v.toText()}' is not a number", "IllegalArgumentException")
            return n.toInt()
        }
        val id: Int = when (action) {
            NodeAction.INSPECT -> return true
            NodeAction.CLICK -> AccessibilityNodeInfo.ACTION_CLICK
            NodeAction.LONG_CLICK -> AccessibilityNodeInfo.ACTION_LONG_CLICK
            NodeAction.CONTEXT_CLICK -> AccessibilityAction.ACTION_CONTEXT_CLICK.id
            NodeAction.PRESS_AND_HOLD -> {
                requireSdk(34, action)
                if (argX != Value.Null) {
                    args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_PRESS_AND_HOLD_DURATION_MILLIS_INT, (argX.toNumber() * 1000).toInt())
                }
                AccessibilityAction.ACTION_PRESS_AND_HOLD.id
            }
            NodeAction.FOCUS -> AccessibilityNodeInfo.ACTION_FOCUS
            NodeAction.CLEAR_FOCUS -> AccessibilityNodeInfo.ACTION_CLEAR_FOCUS
            NodeAction.ACCESSIBILITY_FOCUS -> AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS
            NodeAction.SELECT -> AccessibilityNodeInfo.ACTION_SELECT
            NodeAction.CLEAR_SELECTION -> AccessibilityNodeInfo.ACTION_CLEAR_SELECTION
            NodeAction.SET_TEXT -> {
                args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, if (argX == Value.Null) "" else argX.toText())
                AccessibilityNodeInfo.ACTION_SET_TEXT
            }
            NodeAction.SET_SELECTION -> {
                val start = int(argX, "ArgX")
                args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
                args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, if (argY == Value.Null) start else int(argY, "ArgY"))
                AccessibilityNodeInfo.ACTION_SET_SELECTION
            }
            NodeAction.COPY -> AccessibilityNodeInfo.ACTION_COPY
            NodeAction.CUT -> AccessibilityNodeInfo.ACTION_CUT
            NodeAction.PASTE -> AccessibilityNodeInfo.ACTION_PASTE
            NodeAction.IME_ENTER -> {
                requireSdk(30, action)
                AccessibilityAction.ACTION_IME_ENTER.id
            }
            NodeAction.SCROLL_FORWARD -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            NodeAction.SCROLL_BACKWARD -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            NodeAction.SCROLL_UP -> AccessibilityAction.ACTION_SCROLL_UP.id
            NodeAction.SCROLL_DOWN -> AccessibilityAction.ACTION_SCROLL_DOWN.id
            NodeAction.SCROLL_LEFT -> AccessibilityAction.ACTION_SCROLL_LEFT.id
            NodeAction.SCROLL_RIGHT -> AccessibilityAction.ACTION_SCROLL_RIGHT.id
            NodeAction.SCROLL_TO_POSITION -> {
                args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, int(argX, "ArgX"))
                args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, if (argY == Value.Null) 0 else int(argY, "ArgY"))
                AccessibilityAction.ACTION_SCROLL_TO_POSITION.id
            }
            NodeAction.SHOW_ON_SCREEN -> AccessibilityAction.ACTION_SHOW_ON_SCREEN.id
            NodeAction.EXPAND -> AccessibilityNodeInfo.ACTION_EXPAND
            NodeAction.COLLAPSE -> AccessibilityNodeInfo.ACTION_COLLAPSE
            NodeAction.DISMISS -> AccessibilityNodeInfo.ACTION_DISMISS
            NodeAction.SET_PROGRESS -> {
                args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, argX.toNumber().toFloat())
                AccessibilityAction.ACTION_SET_PROGRESS.id
            }
            NodeAction.MOVE_WINDOW -> {
                args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVE_WINDOW_X, int(argX, "ArgX"))
                args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVE_WINDOW_Y, int(argY, "ArgY"))
                AccessibilityAction.ACTION_MOVE_WINDOW.id
            }
            NodeAction.NEXT_GRANULARITY, NodeAction.PREVIOUS_GRANULARITY -> {
                args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_MOVEMENT_GRANULARITY_INT, if (argX == Value.Null) 1 else int(argX, "ArgX"))
                args.putBoolean(AccessibilityNodeInfo.ACTION_ARGUMENT_EXTEND_SELECTION_BOOLEAN, argY.truthy)
                if (action == NodeAction.NEXT_GRANULARITY) {
                    AccessibilityNodeInfo.ACTION_NEXT_AT_MOVEMENT_GRANULARITY
                } else {
                    AccessibilityNodeInfo.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY
                }
            }
            NodeAction.NEXT_HTML_ELEMENT, NodeAction.PREVIOUS_HTML_ELEMENT -> {
                args.putString(AccessibilityNodeInfo.ACTION_ARGUMENT_HTML_ELEMENT_STRING, if (argX == Value.Null) "INPUT" else argX.toText())
                if (action == NodeAction.NEXT_HTML_ELEMENT) {
                    AccessibilityNodeInfo.ACTION_NEXT_HTML_ELEMENT
                } else {
                    AccessibilityNodeInfo.ACTION_PREVIOUS_HTML_ELEMENT
                }
            }
            NodeAction.SHOW_TOOLTIP -> {
                requireSdk(28, action)
                AccessibilityAction.ACTION_SHOW_TOOLTIP.id
            }
            NodeAction.HIDE_TOOLTIP -> {
                requireSdk(28, action)
                AccessibilityAction.ACTION_HIDE_TOOLTIP.id
            }
        }
        return info.performAction(id, args)
    }

    private fun requireSdk(sdk: Int, action: NodeAction) {
        if (Build.VERSION.SDK_INT < sdk) {
            throw BlockFailure("${action.label} needs Android ${sdkName(sdk)} or newer", "UnsupportedOperationException")
        }
    }

    override suspend fun gesture(gesture: TouchGesture): Boolean {
        val service = service()
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(gesture.displayId)
            ?: throw BlockFailure("Display ${gesture.displayId} isn't connected", "IllegalArgumentException")
        val (width, height) = if (Build.VERSION.SDK_INT >= 30) {
            val b = context.createDisplayContext(display).getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val size = android.graphics.Point()
            @Suppress("DEPRECATION")
            display.getRealSize(size)
            size.x to size.y
        }
        val density = context.createDisplayContext(display).resources.displayMetrics.density.toDouble()
        val builder = GestureDescription.Builder()
        for (stroke in gesture.strokes(width, height, density)) {
            val path = Path()
            val (x0, y0) = stroke.points.first()
            path.moveTo(x0, y0)
            for ((x, y) in stroke.points.drop(1)) path.lineTo(x, y)
            builder.addStroke(GestureDescription.StrokeDescription(path, stroke.startMillis, stroke.durationMillis))
        }
        if (Build.VERSION.SDK_INT >= 30) builder.setDisplayId(gesture.displayId)
        val description = builder.build()
        return suspendCancellableCoroutine { cont ->
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }
            if (!service.dispatchGesture(description, callback, Handler(Looper.getMainLooper())) && cont.isActive) cont.resume(false)
        }
    }

    // ---------------------------------------------------------------- keys

    override suspend fun awaitKey(filter: KeyFilter): KeyPress {
        service()
        val waiter = FlowPilotAccessibilityService.KeyWaiter(filter)
        synchronized(FlowPilotAccessibilityService.keyWaiters) { FlowPilotAccessibilityService.keyWaiters += waiter }
        try {
            return waiter.result.await()
        } finally {
            synchronized(FlowPilotAccessibilityService.keyWaiters) { FlowPilotAccessibilityService.keyWaiters -= waiter }
        }
    }

    private fun inputConnection(): android.accessibilityservice.InputMethod.AccessibilityInputConnection? {
        if (Build.VERSION.SDK_INT < 33) {
            throw BlockFailure("Sending keys needs Android 13 or newer", "UnsupportedOperationException")
        }
        return service().inputMethod?.currentInputConnection
    }

    override fun sendKey(action: KeySendAction, keyCode: Int, meta: Int): Boolean {
        val connection = inputConnection() ?: return false
        val time = SystemClock.uptimeMillis()
        if (action != KeySendAction.UP) connection.sendKeyEvent(KeyEvent(time, time, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
        if (action != KeySendAction.DOWN) connection.sendKeyEvent(KeyEvent(time, time, KeyEvent.ACTION_UP, keyCode, 0, meta))
        return true
    }

    override fun sendText(text: String): Boolean {
        val connection = inputConnection() ?: return false
        connection.commitText(text, 1, null)
        return true
    }

    // ---------------------------------------------------------------- events and states

    override fun textEdits(): Flow<TextEdit> {
        service()
        return FlowPilotAccessibilityService.textEdits
    }

    override fun toasts(): Flow<PostedToast> {
        service()
        return FlowPilotAccessibilityService.toastEvents
    }

    override fun softKeyboardVisible(): Boolean =
        service().windows.orEmpty().any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

    override fun splitScreen(): Boolean =
        service().windows.orEmpty().any { it.type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER }

    override fun windowChanges(): Flow<Unit> {
        service()
        return FlowPilotAccessibilityService.windowEvents
    }

    override fun fingerprintGestures(): Flow<FingerprintGesture> {
        val service = service()
        val controller = runCatching { service.fingerprintGestureController }.getOrNull()
        if (controller == null || !controller.isGestureDetectionAvailable) {
            throw BlockFailure("Fingerprint gestures aren't available on this device", "UnsupportedOperationException")
        }
        return FlowPilotAccessibilityService.fingerprintEvents
    }

    override fun accessibilityButtonClicks(displayId: Int): Flow<Unit> {
        if (!FlowPilotButtonService.enabled(context)) {
            throw BlockFailure("The service \"FlowPilot button\" isn't enabled in Android's accessibility settings", "SecurityException")
        }
        val service = FlowPilotButtonService.instance
            ?: throw BlockFailure("The service \"FlowPilot button\" isn't connected, try again shortly", "IllegalStateException")
        service.ensureDisplay(displayId)
        return FlowPilotButtonService.buttonClicks.filter { it == displayId }.map { }
    }

    private companion object {
        const val MAX_NODES = 5000
        const val MAX_DEPTH = 120

        fun sdkName(sdk: Int) = when (sdk) {
            24 -> "7"
            28 -> "9"
            30 -> "11"
            31 -> "12"
            33 -> "13"
            34 -> "14"
            else -> "API $sdk"
        }
    }
}

/** Device admin receiver of Device lock; its only policy is force-lock. */
class FlowPilotAdminReceiver : DeviceAdminReceiver() {
    override fun onPasswordFailed(context: Context, intent: Intent, user: UserHandle) {
        val attempts = runCatching { context.getSystemService(DevicePolicyManager::class.java).currentFailedPasswordAttempts }
            .getOrDefault(failuresSinceUnlock + 1)
        failuresSinceUnlock = attempts
        logins.tryEmit(LoginEvent(failed = true, attempts = attempts))
    }

    override fun onPasswordSucceeded(context: Context, intent: Intent, user: UserHandle) {
        val before = failuresSinceUnlock
        failuresSinceUnlock = 0
        if (before > 0) logins.tryEmit(LoginEvent(failed = false, attempts = before))
    }

    companion object {
        /** Failed and successful unlocks, for Login failed? (RESEARCH §34). */
        val logins = MutableSharedFlow<LoginEvent>(extraBufferCapacity = 16)

        @Volatile
        private var failuresSinceUnlock = 0

        fun component(context: Context) = ComponentName(context, FlowPilotAdminReceiver::class.java)

        fun active(context: Context) =
            context.getSystemService(DevicePolicyManager::class.java).isAdminActive(component(context))
    }
}

/** Device lock through the device admin; Screen lock set state through keyguard locks. */
class AndroidLockHost(private val context: Context) : LockHost {
    private val locks = HashMap<String, KeyguardManager.KeyguardLock>()

    override fun lockNow() {
        if (!FlowPilotAdminReceiver.active(context)) {
            throw BlockFailure("FlowPilot isn't a device administrator", "SecurityException")
        }
        context.getSystemService(DevicePolicyManager::class.java).lockNow()
    }

    @Suppress("DEPRECATION")
    override fun setKeyguardDisabled(key: String, disabled: Boolean) {
        synchronized(locks) {
            if (disabled) {
                val lock = locks.getOrPut(key) { context.getSystemService(KeyguardManager::class.java).newKeyguardLock("flowpilot:$key") }
                lock.disableKeyguard()
            } else {
                locks.remove(key)?.reenableKeyguard()
            }
        }
    }
}

/** System bar visibility observed by an invisible full-screen overlay (Fullscreen, RESEARCH §32). */
class AndroidSystemBarHost(private val context: Context) : SystemBarHost {
    private val main = Handler(Looper.getMainLooper())

    override fun barStates(): Flow<BarState> = callbackFlow {
        if (!Settings.canDrawOverlays(context)) {
            throw BlockFailure("The privilege \"appear on top\" is missing", "SecurityException")
        }
        val windows = context.getSystemService(WindowManager::class.java)
        val view = View(context)
        if (Build.VERSION.SDK_INT >= 30) {
            view.setOnApplyWindowInsetsListener { _, insets ->
                trySend(BarState(insets.isVisible(WindowInsets.Type.statusBars()), insets.isVisible(WindowInsets.Type.navigationBars())))
                insets
            }
        } else {
            @Suppress("DEPRECATION")
            view.setOnSystemUiVisibilityChangeListener { flags ->
                trySend(BarState(flags and View.SYSTEM_UI_FLAG_FULLSCREEN == 0, flags and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION == 0))
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSPARENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        main.post {
            runCatching { windows.addView(view, params) }.onFailure { close(BlockFailure("Can't observe the system bars", "IllegalStateException", it)) }
            if (Build.VERSION.SDK_INT < 30) {
                @Suppress("DEPRECATION")
                val flags = view.systemUiVisibility
                trySend(BarState(flags and View.SYSTEM_UI_FLAG_FULLSCREEN == 0, flags and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION == 0))
            }
        }
        awaitClose { main.post { runCatching { windows.removeView(view) } } }
    }.distinctUntilChanged()
}

object AndroidAccessibilityHosts {
    fun create(context: Context) = AccessibilityHosts(
        AndroidAccessibilityHost(context),
        AndroidLockHost(context),
        AndroidSystemBarHost(context),
    )
}
