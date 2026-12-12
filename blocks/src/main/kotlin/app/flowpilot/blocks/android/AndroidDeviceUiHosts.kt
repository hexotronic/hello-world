package app.flowpilot.blocks.android

import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import app.flowpilot.blocks.DeviceUiHost
import app.flowpilot.blocks.DeviceUiHosts
import app.flowpilot.blocks.DisplayInfo
import app.flowpilot.blocks.HeadsetInfo
import app.flowpilot.blocks.NotificationEvent
import app.flowpilot.blocks.NotificationInteraction
import app.flowpilot.blocks.NotificationListenerHost
import app.flowpilot.blocks.PostedNotification
import app.flowpilot.blocks.UiStateKind
import app.flowpilot.engine.BlockFailure
import app.flowpilot.expression.Value
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import java.io.File
import java.io.FileOutputStream

/** Device and screen state through UiModeManager, KeyguardManager, DisplayManager and AudioManager. */
class AndroidDeviceUiHost(context: Context) : DeviceUiHost {
    private val context = context.applicationContext
    private val uiMode = context.getSystemService(UiModeManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    override fun carMode(): Boolean = uiMode.currentModeType == Configuration.UI_MODE_TYPE_CAR

    override fun setCarMode(enabled: Boolean, goHome: Boolean) {
        try {
            if (enabled) {
                uiMode.enableCarMode(if (goHome) UiModeManager.ENABLE_CAR_MODE_GO_CAR_HOME else 0)
            } else {
                uiMode.disableCarMode(if (goHome) UiModeManager.DISABLE_CAR_MODE_GO_HOME else 0)
            }
        } catch (e: SecurityException) {
            throw BlockFailure("Car mode can't be changed: ${e.message}", "SecurityException", e)
        }
    }

    override fun dockState(): Int {
        val sticky = ContextCompat.registerReceiver(
            context, null, IntentFilter(Intent.ACTION_DOCK_EVENT), ContextCompat.RECEIVER_EXPORTED,
        )
        return sticky?.getIntExtra(Intent.EXTRA_DOCK_STATE, Intent.EXTRA_DOCK_STATE_UNDOCKED) ?: Intent.EXTRA_DOCK_STATE_UNDOCKED
    }

    // isKeyguardSecure also counts a locked SIM, isDeviceSecure only the lock screen
    override fun secure(ignoreSim: Boolean): Boolean = if (ignoreSim) keyguard.isDeviceSecure else keyguard.isKeyguardSecure

    override fun unlocked(): Boolean = !keyguard.isKeyguardLocked

    override fun displays(): List<DisplayInfo> = displayManager.displays.map { d ->
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        d.getRealMetrics(metrics)
        DisplayInfo(
            id = d.displayId,
            name = d.name,
            flags = d.flags,
            on = d.state == Display.STATE_ON || d.state == Display.STATE_VR || d.state == STATE_ON_SUSPEND,
            bounds = listOf(0, 0, metrics.widthPixels, metrics.heightPixels),
            density = metrics.density.toDouble(),
            rotation = d.rotation * 90,
            refreshRate = d.refreshRate.toDouble(),
        )
    }

    override fun hardKeyboardVisible(): Boolean =
        context.resources.configuration.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO

    // the real size of the default display follows the rotation even when the app's own
    // configuration is stale
    override fun portrait(): Boolean {
        val d = displayManager.getDisplay(Display.DEFAULT_DISPLAY) ?: return true
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        d.getRealMetrics(metrics)
        return metrics.heightPixels >= metrics.widthPixels
    }

    override fun headsets(): List<HeadsetInfo> = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .filter { it.type in HEADSET_TYPES }
        .map { HeadsetInfo(it.productName?.toString()?.takeIf(String::isNotBlank), it.type != AudioDeviceInfo.TYPE_WIRED_HEADPHONES) }

    override fun changes(kind: UiStateKind): Flow<Unit> = when (kind) {
        UiStateKind.CAR_MODE -> merge(
            broadcasts(UiModeManager.ACTION_ENTER_CAR_MODE, UiModeManager.ACTION_EXIT_CAR_MODE),
            configurationChanges(),
        )
        UiStateKind.DOCK -> broadcasts(Intent.ACTION_DOCK_EVENT)
        UiStateKind.LOCK -> broadcasts(Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT)
        UiStateKind.DISPLAY -> callbackFlow {
            val listener = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) {
                    trySend(Unit)
                }

                override fun onDisplayRemoved(displayId: Int) {
                    trySend(Unit)
                }

                override fun onDisplayChanged(displayId: Int) {
                    trySend(Unit)
                }
            }
            displayManager.registerDisplayListener(listener, main)
            awaitClose { displayManager.unregisterDisplayListener(listener) }
        }
        UiStateKind.CONFIGURATION -> merge(configurationChanges(), changes(UiStateKind.DISPLAY))
        UiStateKind.HEADSET -> merge(
            broadcasts(AudioManager.ACTION_HEADSET_PLUG),
            callbackFlow {
                val callback = object : AudioDeviceCallback() {
                    override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                        trySend(Unit)
                    }

                    override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                        trySend(Unit)
                    }
                }
                audio.registerAudioDeviceCallback(callback, main)
                awaitClose { audio.unregisterAudioDeviceCallback(callback) }
            },
        )
    }

    private fun configurationChanges(): Flow<Unit> = callbackFlow {
        val callbacks = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                trySend(Unit)
            }

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = Unit
        }
        context.registerComponentCallbacks(callbacks)
        awaitClose { context.unregisterComponentCallbacks(callbacks) }
    }

    private fun broadcasts(vararg actions: String): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // the initial sticky dock event repeats the current state
                if (!isInitialStickyBroadcast) trySend(Unit)
            }
        }
        val filter = IntentFilter().apply { actions.forEach(::addAction) }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        awaitClose { context.unregisterReceiver(receiver) }
    }

    // ---------------------------------------------------------------- forced orientation

    private val forced = LinkedHashMap<String, Int>()
    private var overlay: View? = null

    override fun forceOrientation(key: String, orientation: Int?) {
        if (orientation != null && !Settings.canDrawOverlays(context)) {
            throw BlockFailure("The privilege \"appear on top\" is missing", "SecurityException")
        }
        synchronized(forced) {
            forced.remove(key)
            if (orientation != null) forced[key] = orientation
        }
        main.post(::applyOrientation)
    }

    /** One invisible overlay window carries the orientation most recently forced by a fiber. */
    private fun applyOrientation() {
        val wanted = synchronized(forced) { forced.values.lastOrNull() }
        val windows = context.getSystemService(WindowManager::class.java)
        val current = overlay
        if (wanted == null) {
            if (current != null) runCatching { windows.removeView(current) }
            overlay = null
            return
        }
        val params = WindowManager.LayoutParams(
            0, 0,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            screenOrientation = wanted
        }
        try {
            if (current == null) {
                val view = View(context)
                windows.addView(view, params)
                overlay = view
            } else {
                windows.updateViewLayout(current, params)
            }
        } catch (_: RuntimeException) {
            // overlay permission revoked meanwhile: nothing to force
            overlay = null
        }
    }

    private companion object {
        /** Display.STATE_ON_SUSPEND (API 28): on, but the CPU may suspend. */
        const val STATE_ON_SUSPEND = 6

        val HEADSET_TYPES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )
    }
}

/** Status bar notifications through FlowPilot's [MediaListenerService]. */
class AndroidNotificationListenerHost(context: Context) : NotificationListenerHost {
    private val context = context.applicationContext

    private fun service(): MediaListenerService {
        checkAccess()
        return MediaListenerService.instance ?: throw notConnected()
    }

    private fun notConnected() = BlockFailure("The notification listener isn't connected, try again shortly", "IllegalStateException")

    override fun checkAccess() {
        if (!MediaListenerService.enabled(context)) {
            throw BlockFailure("Notification access isn't granted to FlowPilot", "SecurityException")
        }
        if (MediaListenerService.instance == null) {
            runCatching { NotificationListenerService.requestRebind(MediaListenerService.component(context)) }
            throw notConnected()
        }
    }

    override fun active(): List<PostedNotification> =
        (service().activeNotifications ?: emptyArray()).map(::posted)

    override fun events(): Flow<NotificationEvent> = MediaListenerService.notificationEvents.map {
        NotificationEvent(posted(it.sbn), it.posted, it.reason)
    }

    private fun find(key: String): StatusBarNotification =
        service().getActiveNotifications(arrayOf(key))?.firstOrNull()
            ?: throw BlockFailure("No such notification: $key", "NotFoundException")

    override fun savePicture(key: String, file: File): Boolean {
        val bitmap = picture(find(key).notification.extras) ?: return false
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
        return true
    }

    private fun picture(extras: Bundle): Bitmap? {
        @Suppress("DEPRECATION")
        (extras.get(Notification.EXTRA_PICTURE) as? Bitmap)?.let { return it }
        if (Build.VERSION.SDK_INT >= 31) {
            val icon = extras.getParcelable(Notification.EXTRA_PICTURE_ICON, Icon::class.java) ?: return null
            val drawable = icon.loadDrawable(context) ?: return null
            if (drawable is BitmapDrawable) return drawable.bitmap
            val w = drawable.intrinsicWidth.coerceIn(1, MAX_PICTURE)
            val h = drawable.intrinsicHeight.coerceIn(1, MAX_PICTURE)
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                drawable.setBounds(0, 0, w, h)
                drawable.draw(Canvas(it))
            }
        }
        return null
    }

    override fun interact(key: String, interaction: NotificationInteraction, text: String?) {
        val service = service()
        val sbn = find(key)
        val n = sbn.notification
        try {
            when (interaction) {
                NotificationInteraction.CLICK -> {
                    val intent = n.contentIntent ?: throw BlockFailure("The notification has no click action", "NotFoundException")
                    send(intent, null)
                    if (n.flags and Notification.FLAG_AUTO_CANCEL != 0) service.cancelNotification(key)
                }
                NotificationInteraction.DISMISS -> service.cancelNotification(key)
                else -> {
                    val index = interaction.actionIndex!!
                    val action = n.actions?.getOrNull(index)
                        ?: throw BlockFailure("The notification has no action ${index + 1}", "NotFoundException")
                    val inputs = action.remoteInputs
                    if (text != null && !inputs.isNullOrEmpty()) {
                        val fill = Intent()
                        val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
                        RemoteInput.addResultsToIntent(inputs, fill, results)
                        send(action.actionIntent, fill)
                    } else {
                        send(action.actionIntent, null)
                    }
                }
            }
        } catch (e: PendingIntent.CanceledException) {
            throw BlockFailure("The notification's action was cancelled", "CanceledException", e)
        }
    }

    private fun send(intent: PendingIntent, fill: Intent?) {
        val options = if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions.makeBasic().apply {
                @Suppress("DEPRECATION")
                setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            }.toBundle()
        } else {
            null
        }
        intent.send(context, 0, fill, null, null, null, options)
    }

    override fun snooze(key: String, millis: Long) {
        find(key)
        service().snoozeNotification(key, millis)
    }

    override fun ownKey(id: Int): String? = MediaListenerService.instance?.activeNotifications
        ?.firstOrNull { it.packageName == context.packageName && it.id == id }?.key

    private fun posted(sbn: StatusBarNotification): PostedNotification {
        val n = sbn.notification
        val extras = n.extras ?: Bundle()
        return PostedNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            channelId = n.channelId,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            message = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            ticker = n.tickerText?.toString(),
            persons = persons(extras),
            category = n.category,
            whenMillis = n.`when`,
            extras = runCatching { AndroidIntents.value(extras) }.getOrDefault(Value.Null),
            actions = n.actions?.map { it.title?.toString().orEmpty() } ?: emptyList(),
            flags = n.flags,
            visibility = n.visibility,
            hasPicture = extras.containsKey(Notification.EXTRA_PICTURE) ||
                (Build.VERSION.SDK_INT >= 31 && extras.containsKey(Notification.EXTRA_PICTURE_ICON)),
        )
    }

    private fun persons(extras: Bundle): List<String> {
        if (Build.VERSION.SDK_INT >= 28) {
            val people = if (Build.VERSION.SDK_INT >= 33) {
                extras.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST, Person::class.java)
            } else {
                @Suppress("DEPRECATION")
                extras.getParcelableArrayList<Person>(Notification.EXTRA_PEOPLE_LIST)
            }
            if (!people.isNullOrEmpty()) return people.mapNotNull { it.uri ?: it.name?.let { name -> "name:$name" } }
        }
        @Suppress("DEPRECATION")
        return extras.getStringArray(Notification.EXTRA_PEOPLE)?.toList() ?: emptyList()
    }

    private companion object {
        const val JPEG_QUALITY = 90
        const val MAX_PICTURE = 4096
    }
}

object AndroidDeviceUiHosts {
    fun create(context: Context) = DeviceUiHosts(AndroidDeviceUiHost(context), AndroidNotificationListenerHost(context))
}
