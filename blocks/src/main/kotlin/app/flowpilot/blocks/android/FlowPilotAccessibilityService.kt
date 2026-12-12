package app.flowpilot.blocks.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.FingerprintGestureController
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.flowpilot.blocks.FingerprintGesture
import app.flowpilot.blocks.KeyFilter
import app.flowpilot.blocks.KeyPress
import app.flowpilot.blocks.PostedToast
import app.flowpilot.blocks.TextEdit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * FlowPilot's accessibility service (RESEARCH §32): reads the UI of other apps for Interact and
 * Inspect layout, performs actions and gestures, sees key events, text edits, toasts and
 * fingerprint gestures. The host [AndroidAccessibilityHost] works through [instance].
 */
class FlowPilotAccessibilityService : AccessibilityService() {
    private var fingerprintCallback: FingerprintGestureController.FingerprintGestureCallback? = null

    override fun onServiceConnected() {
        instance = this
        registerFingerprint()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        fingerprintCallback?.let { runCatching { fingerprintGestureController.unregisterFingerprintGestureCallback(it) } }
        fingerprintCallback = null
        synchronized(keyWaiters) {
            keyWaiters.forEach { it.result.cancel() }
            keyWaiters.clear()
        }
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString()
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                layout.tryEmit(pkg)
                if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) windowFlow.tryEmit(Unit)
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                layout.tryEmit(null)
                windowFlow.tryEmit(Unit)
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> textEdit(event, pkg)?.let { edits.tryEmit(it) }
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> {
                // notifications carry their Notification; toasts don't (Toast$TN, or nothing)
                if (event.parcelableData !is Notification && pkg != null) {
                    val text = event.text.joinToString("\n") { it?.toString().orEmpty() }
                    toasts.tryEmit(PostedToast(pkg, text))
                }
            }
        }
    }

    private fun textEdit(event: AccessibilityEvent, pkg: String?): TextEdit? {
        val source = event.source
        try {
            if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED && source?.isEditable != true) return null
            val after = when {
                source?.isPassword == true || event.isPassword -> null
                source != null -> source.text?.toString()
                else -> event.text.firstOrNull()?.toString()
            }
            val before = if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && !event.isPassword) {
                event.beforeText?.toString()
            } else {
                null
            }
            return TextEdit(
                packageName = pkg.orEmpty(),
                before = before,
                after = after,
                selectionStart = source?.textSelectionStart?.takeIf { it >= 0 } ?: event.fromIndex.coerceAtLeast(0),
                selectionEnd = source?.textSelectionEnd?.takeIf { it >= 0 } ?: event.toIndex.coerceAtLeast(0),
                maxLength = source?.maxTextLength?.takeIf { it >= 0 },
                inputType = source?.inputType ?: 0,
            )
        } finally {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) source?.recycle()
        }
    }

    /** Key events: wakes matching waiters; consumed if one of them asked for it. Runs on the main thread. */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        val press = KeyPress(
            down = event.action == KeyEvent.ACTION_DOWN,
            keyCode = event.keyCode,
            meta = event.metaState,
            flags = event.flags,
            unicode = event.getUnicodeChar(event.metaState).takeIf { it > 0 && it and KeyCharacterDead == 0 },
            dead = event.getUnicodeChar(event.metaState).takeIf { it and KeyCharacterDead != 0 }?.let { it and KeyCharacterDead.inv() },
        )
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return false
        var consume = false
        synchronized(keyWaiters) {
            val it = keyWaiters.iterator()
            while (it.hasNext()) {
                val w = it.next()
                if (w.filter.matches(press)) {
                    it.remove()
                    w.result.complete(press)
                    if (w.filter.consume) consume = true
                }
            }
            // a consumed DOWN also consumes its UP for the app in front
            if (consume && press.down) consumedDowns += press.keyCode
            if (!press.down && consumedDowns.remove(press.keyCode)) consume = true
        }
        return consume
    }

    private fun registerFingerprint() {
        val controller = runCatching { fingerprintGestureController }.getOrNull() ?: return
        val callback = object : FingerprintGestureController.FingerprintGestureCallback() {
            override fun onGestureDetected(gesture: Int) {
                FingerprintGesture.entries.firstOrNull { it.value == gesture }?.let { fingerprint.tryEmit(it) }
            }
        }
        runCatching { controller.registerFingerprintGestureCallback(callback, null) }.onSuccess { fingerprintCallback = callback }
    }

    /** A Key pressed block waiting for a key. */
    class KeyWaiter(val filter: KeyFilter, val result: CompletableDeferred<KeyPress> = CompletableDeferred())

    /** Root nodes of interest, for the host. */
    fun activeRoot(): AccessibilityNodeInfo? = rootInActiveWindow

    companion object {
        private const val KeyCharacterDead = 0x80000000.toInt()

        @Volatile
        var instance: FlowPilotAccessibilityService? = null
            private set

        private fun <T> events() = MutableSharedFlow<T>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        private val layout = events<String?>()
        private val windowFlow = events<Unit>()
        private val edits = events<TextEdit>()
        private val toasts = events<PostedToast>()
        private val fingerprint = events<FingerprintGesture>()

        internal val keyWaiters = ArrayList<KeyWaiter>()
        private val consumedDowns = HashSet<Int>()

        /** Package of the changed window content (null = several or unknown). */
        val layoutEvents: SharedFlow<String?> get() = layout
        val windowEvents: SharedFlow<Unit> get() = windowFlow
        val textEdits: SharedFlow<TextEdit> get() = edits
        val toastEvents: SharedFlow<PostedToast> get() = toasts
        val fingerprintEvents: SharedFlow<FingerprintGesture> get() = fingerprint

        fun component(context: Context) = ComponentName(context, FlowPilotAccessibilityService::class.java)

        /** True if the user turned FlowPilot's accessibility service on in Android's settings. */
        fun enabled(context: Context): Boolean = enabled(context, component(context))

        internal fun enabled(context: Context, component: ComponentName): Boolean {
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            return list.split(':').any { ComponentName.unflattenFromString(it) == component }
        }
    }
}

/**
 * Second accessibility service, only for the accessibility button, so the user can assign the
 * button to FlowPilot without the button service doing anything else (Accessibility button).
 */
class FlowPilotButtonService : AccessibilityService() {
    private val callbacks = ArrayList<Pair<android.accessibilityservice.AccessibilityButtonController, android.accessibilityservice.AccessibilityButtonController.AccessibilityButtonCallback>>()

    override fun onServiceConnected() {
        instance = this
        register(accessibilityButtonController, 0)
    }

    /** Registers for [displayId] too (Android 11+: per display controllers). */
    fun ensureDisplay(displayId: Int) {
        if (displayId == 0 || Build.VERSION.SDK_INT < 30) return
        synchronized(callbacks) { if (registeredDisplays.contains(displayId)) return }
        runCatching { register(getAccessibilityButtonController(displayId), displayId) }
    }

    private val registeredDisplays = HashSet<Int>()

    private fun register(controller: android.accessibilityservice.AccessibilityButtonController, displayId: Int) {
        val callback = object : android.accessibilityservice.AccessibilityButtonController.AccessibilityButtonCallback() {
            override fun onClicked(controller: android.accessibilityservice.AccessibilityButtonController) {
                clicks.tryEmit(displayId)
            }
        }
        controller.registerAccessibilityButtonCallback(callback)
        synchronized(callbacks) {
            callbacks += controller to callback
            registeredDisplays += displayId
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        synchronized(callbacks) {
            callbacks.forEach { (c, cb) -> runCatching { c.unregisterAccessibilityButtonCallback(cb) } }
            callbacks.clear()
            registeredDisplays.clear()
        }
        super.onDestroy()
    }

    companion object {
        @Volatile
        var instance: FlowPilotButtonService? = null
            private set

        private val clicks = MutableSharedFlow<Int>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        /** Display ids of accessibility button clicks. */
        val buttonClicks: SharedFlow<Int> get() = clicks

        fun component(context: Context) = ComponentName(context, FlowPilotButtonService::class.java)

        fun enabled(context: Context) = FlowPilotAccessibilityService.enabled(context, component(context))
    }
}
