package app.flowpilot.blocks.android

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.admin.DeviceAdminInfo
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import app.flowpilot.blocks.ChannelInfo
import app.flowpilot.blocks.ExtraUiHost
import app.flowpilot.blocks.ExtraUiHosts
import app.flowpilot.blocks.FeatureStat
import app.flowpilot.blocks.FeatureStatistic
import app.flowpilot.blocks.LoginEvent
import app.flowpilot.blocks.R
import app.flowpilot.blocks.ShellHosts
import app.flowpilot.blocks.TileFlags
import app.flowpilot.blocks.TileSpec
import app.flowpilot.blocks.UsageInterval
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

/** [ExtraUiHost] on Android (RESEARCH §34). */
class AndroidExtraUiHost(private val context: Context) : ExtraUiHost {
    override fun featureUsage(beginMillis: Long, endMillis: Long, interval: UsageInterval, statistic: FeatureStatistic): List<FeatureStat> {
        if (Build.VERSION.SDK_INT < 28) throw BlockFailure("Feature usage needs Android 9", "UnsupportedOperationException")
        val usage = context.getSystemService(UsageStatsManager::class.java)
        val code = when (interval) {
            UsageInterval.BEST -> UsageStatsManager.INTERVAL_BEST
            UsageInterval.DAILY -> UsageStatsManager.INTERVAL_DAILY
            UsageInterval.WEEKLY -> UsageStatsManager.INTERVAL_WEEKLY
            UsageInterval.MONTHLY -> UsageStatsManager.INTERVAL_MONTHLY
            UsageInterval.YEARLY -> UsageStatsManager.INTERVAL_YEARLY
        }
        val stats = try {
            usage.queryEventStats(code, beginMillis, endMillis)
        } catch (e: SecurityException) {
            throw BlockFailure("Missing privilege \"usage access\" (Settings → Privileges)", "SecurityException", e)
        }
        return stats.orEmpty().filter { it.eventType == statistic.value }.map {
            FeatureStat(it.count, it.totalTime, it.lastEventTime, it.firstTimeStamp, it.lastTimeStamp)
        }
    }

    override fun nowMillis() = System.currentTimeMillis()

    override fun checkLoginWatch() {
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        val admin = FlowPilotAdminReceiver.component(context)
        if (!dpm.isAdminActive(admin)) throw BlockFailure("FlowPilot isn't a device administrator", "SecurityException")
        if (!dpm.hasGrantedPolicy(admin, DeviceAdminInfo.USES_POLICY_WATCH_LOGIN)) {
            throw BlockFailure("Turn FlowPilot's device administrator off and on again to allow watching logins", "SecurityException")
        }
    }

    override fun loginEvents(): Flow<LoginEvent> = FlowPilotAdminReceiver.logins

    override fun channels(): List<ChannelInfo> =
        context.getSystemService(NotificationManager::class.java).notificationChannels
            .sortedBy { it.name.toString() }
            .map { ChannelInfo(it.id, it.name.toString(), it.description) }

    override suspend fun awaitMediaButton(keyCodes: Set<Int>, override: Boolean): Int =
        MediaButtonHub.await(context.applicationContext, keyCodes, override)

    override suspend fun floatingButton(iconUri: String?, color: Int) {
        if (!Settings.canDrawOverlays(context)) throw BlockFailure("The privilege \"appear on top\" is missing", "SecurityException")
        val icon = iconUri?.let { loadIcon(context, it) }
        FloatingToolbar.await(context.applicationContext, icon, color)
    }

    override suspend fun tile(spec: TileSpec): Int? = TileHub.await(context.applicationContext, spec)

    companion object {
        fun create(context: Context, shells: ShellHosts) = ExtraUiHosts(AndroidExtraUiHost(context), shells)

        /** An image from a content/file URI or a file path, at most 256 px. */
        internal fun loadIcon(context: Context, source: String, longestSide: Int = 256): Bitmap {
            val options = BitmapFactory.Options().apply { inSampleSize = 1 }
            val bitmap = try {
                if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(source) && !source.startsWith("file:", ignoreCase = true)) {
                    context.contentResolver.openInputStream(Uri.parse(source))?.use { BitmapFactory.decodeStream(it, null, options) }
                } else {
                    val path = if (source.startsWith("file:", ignoreCase = true)) Uri.parse(source).path ?: source else source
                    BitmapFactory.decodeFile(File(path).path, options)
                }
            } catch (e: Exception) {
                throw BlockFailure("Can't load the icon $source: ${e.message}", "IOException", e)
            } ?: throw BlockFailure("Can't load the icon $source", "IOException")
            val longest = maxOf(bitmap.width, bitmap.height)
            if (longest <= longestSide) return bitmap
            val scale = longestSide.toFloat() / longest
            return Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt(), true)
        }
    }
}

// ---------------------------------------------------------------- Media button

/** One media session shared by all fibers waiting in Media button. */
internal object MediaButtonHub {
    private class Waiter(val keys: Set<Int>, val continuation: CancellableContinuation<Int>)

    private val main = Handler(Looper.getMainLooper())
    private val waiters = mutableListOf<Waiter>()
    private var session: MediaSession? = null

    suspend fun await(context: Context, keys: Set<Int>, override: Boolean): Int = suspendCancellableCoroutine { cont ->
        val waiter = Waiter(keys, cont)
        main.post {
            if (!cont.isActive) return@post
            waiters += waiter
            open(context)
            if (override) playSilence()
        }
        cont.invokeOnCancellation { main.post { waiters -= waiter; closeIfIdle() } }
    }

    private fun open(context: Context) {
        if (session != null) return
        session = MediaSession(context, "FlowPilot media button").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(intent: Intent): Boolean {
                    val event = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                    } ?: return false
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) dispatch(event.keyCode)
                    return true
                }
            }, main)
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                            PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                            PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND,
                    )
                    .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                    .build(),
            )
            isActive = true
        }
    }

    private fun dispatch(keyCode: Int) {
        val matching = waiters.filter { it.keys.isEmpty() || keyCode in it.keys }
        waiters -= matching.toSet()
        matching.forEach { if (it.continuation.isActive) it.continuation.resume(keyCode) }
        closeIfIdle()
    }

    private fun closeIfIdle() {
        if (waiters.isNotEmpty()) return
        session?.release()
        session = null
    }

    /** Android sends media buttons to the app that played last: play half a second of silence ⚠. */
    private fun playSilence() {
        val rate = 8000
        val samples = ShortArray(rate / 2)
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(samples.size * 2)
                .build()
        }.getOrNull() ?: return
        runCatching {
            track.write(samples, 0, samples.size)
            track.play()
        }
        main.postDelayed({ runCatching { track.stop() }; track.release() }, 700)
    }
}

// ---------------------------------------------------------------- Floating button

/** The floating toolbar of Floating button show: one overlay window with a button per waiting fiber. */
@SuppressLint("ClickableViewAccessibility")
internal object FloatingToolbar {
    private val main = Handler(Looper.getMainLooper())
    private var bar: LinearLayout? = null

    suspend fun await(context: Context, icon: Bitmap?, color: Int): Unit = suspendCancellableCoroutine { cont ->
        var button: View? = null
        main.post {
            if (!cont.isActive) return@post
            val toolbar = bar ?: create(context) ?: run {
                cont.cancel(BlockFailure("Can't show the floating toolbar", "IllegalStateException"))
                return@post
            }
            val density = context.resources.displayMetrics.density
            val size = (48 * density).roundToInt()
            val pad = (12 * density).roundToInt()
            val view = ImageView(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                }
                setPadding(pad, pad, pad, pad)
                if (icon != null) setImageBitmap(icon) else setImageResource(R.drawable.flowpilot_tile)
                setColorFilter(-1, PorterDuff.Mode.SRC_IN)
                contentDescription = "FlowPilot"
                setOnClickListener {
                    remove(context, this)
                    if (cont.isActive) cont.resume(Unit)
                }
            }
            button = view
            toolbar.addView(view, LinearLayout.LayoutParams(size, size).apply { setMargins(pad / 3, pad / 3, pad / 3, pad / 3) })
        }
        cont.invokeOnCancellation { main.post { button?.let { remove(context, it) } } }
    }

    private fun create(context: Context): LinearLayout? {
        val windows = context.getSystemService(WindowManager::class.java)
        val layout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            y = (context.resources.displayMetrics.heightPixels * 0.3).roundToInt()
        }
        // Drag the whole toolbar; a small movement still counts as a click on the button.
        var startX = 0f
        var startY = 0f
        var startLpX = 0
        var startLpY = 0
        var dragging = false
        val touchSlop = 10 * context.resources.displayMetrics.density
        val dragListener = View.OnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX; startY = event.rawY; startLpX = lp.x; startLpY = lp.y; dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    if (dragging || abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        dragging = true
                        lp.x = startLpX - dx.roundToInt() // gravity END: x grows to the left
                        lp.y = startLpY + dy.roundToInt()
                        runCatching { windows.updateViewLayout(layout, lp) }
                    }
                }
            }
            dragging
        }
        layout.setOnHierarchyChangeListener(object : android.view.ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                child?.setOnTouchListener { v, e -> dragListener.onTouch(v, e) }
            }

            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        })
        return runCatching { windows.addView(layout, lp) }.map {
            bar = layout
            layout
        }.getOrNull()
    }

    private fun remove(context: Context, button: View) {
        val toolbar = bar ?: return
        toolbar.removeView(button)
        if (toolbar.childCount == 0) {
            runCatching { context.getSystemService(WindowManager::class.java).removeView(toolbar) }
            bar = null
        }
    }
}

// ---------------------------------------------------------------- Quick Settings tiles

/** The 9 tiles of Quick Settings tile show? and the fibers waiting on them. */
internal object TileHub {
    const val SLOTS = 9
    private const val PREFS = "flowpilot_tiles"

    private class Shown(val spec: TileSpec, val continuation: CancellableContinuation<Int?>)

    private val main = Handler(Looper.getMainLooper())
    private val shown = arrayOfNulls<Shown>(SLOTS)
    private val services = arrayOfNulls<FlowPilotTileService>(SLOTS)

    fun component(context: Context, slot: Int) = ComponentName(context, SERVICES[slot])

    fun slotOf(className: String?) = SERVICES.indexOfFirst { it.name == className }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun setAdded(context: Context, slot: Int, added: Boolean) {
        prefs(context).edit().putBoolean("added$slot", added).apply()
    }

    suspend fun await(context: Context, spec: TileSpec): Int? = suspendCancellableCoroutine { cont ->
        main.post {
            if (!cont.isActive) return@post
            val prefs = prefs(context)
            val slot = (0 until SLOTS).firstOrNull { shown[it] == null && prefs.getBoolean("added$it", false) }
            if (slot == null) {
                cont.resume(null)
                return@post
            }
            shown[slot] = Shown(spec, cont)
            refresh(context, slot)
            cont.invokeOnCancellation {
                main.post {
                    if (shown[slot]?.continuation === cont) shown[slot] = null
                    refresh(context, slot)
                }
            }
        }
    }

    private fun refresh(context: Context, slot: Int) {
        val service = services[slot]
        if (service != null) service.update() else runCatching { TileService.requestListeningState(context, component(context, slot)) }
    }

    fun attach(slot: Int, service: FlowPilotTileService?) {
        services[slot] = service
    }

    fun spec(slot: Int): TileSpec? = shown[slot]?.spec

    /** Completes the fiber of [slot]: [flags] of the click, or null when the tile was removed. */
    fun finish(context: Context, slot: Int, flags: Int?) {
        main.post {
            val current = shown[slot] ?: return@post
            shown[slot] = null
            if (current.continuation.isActive) current.continuation.resume(flags)
            refresh(context, slot)
        }
    }

    fun lockFlags(context: Context): Int {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        var flags = 0
        if (keyguard.isKeyguardLocked) flags = flags or TileFlags.LOCKED
        if (keyguard.isDeviceSecure) flags = flags or TileFlags.SECURE
        return flags
    }

    private val SERVICES = listOf(
        FlowPilotTile1::class.java, FlowPilotTile2::class.java, FlowPilotTile3::class.java,
        FlowPilotTile4::class.java, FlowPilotTile5::class.java, FlowPilotTile6::class.java,
        FlowPilotTile7::class.java, FlowPilotTile8::class.java, FlowPilotTile9::class.java,
    )
}

/** One Quick Settings tile slot; the subclasses only fix the slot number. */
abstract class FlowPilotTileService(private val slot: Int) : TileService() {
    override fun onTileAdded() {
        TileHub.setAdded(this, slot, true)
    }

    override fun onTileRemoved() {
        TileHub.setAdded(this, slot, false)
        TileHub.finish(this, slot, null)
    }

    override fun onStartListening() {
        TileHub.setAdded(this, slot, true)
        TileHub.attach(slot, this)
        update()
    }

    override fun onStopListening() {
        TileHub.attach(slot, null)
    }

    override fun onClick() {
        val spec = TileHub.spec(slot) ?: return
        val flags = TileHub.lockFlags(this)
        if (spec.unlock && isLocked) {
            unlockAndRun { TileHub.finish(this, slot, TileHub.lockFlags(this) or (flags and TileFlags.SECURE)) }
        } else {
            TileHub.finish(this, slot, flags)
        }
    }

    internal fun update() {
        val tile = qsTile ?: return
        val spec = TileHub.spec(slot)
        if (spec == null) {
            tile.label = "FlowPilot ${slot + 1}"
            tile.state = Tile.STATE_UNAVAILABLE
            tile.icon = Icon.createWithResource(this, R.drawable.flowpilot_tile)
            if (Build.VERSION.SDK_INT >= 29) tile.subtitle = null
        } else {
            tile.label = spec.label
            tile.state = if (spec.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            tile.icon = spec.iconUri?.let { uri -> runCatching { Icon.createWithBitmap(AndroidExtraUiHost.loadIcon(this, uri)) }.getOrNull() }
                ?: Icon.createWithResource(this, R.drawable.flowpilot_tile)
            if (Build.VERSION.SDK_INT >= 29) tile.subtitle = spec.subtitle
        }
        tile.updateTile()
    }
}

class FlowPilotTile1 : FlowPilotTileService(0)
class FlowPilotTile2 : FlowPilotTileService(1)
class FlowPilotTile3 : FlowPilotTileService(2)
class FlowPilotTile4 : FlowPilotTileService(3)
class FlowPilotTile5 : FlowPilotTileService(4)
class FlowPilotTile6 : FlowPilotTileService(5)
class FlowPilotTile7 : FlowPilotTileService(6)
class FlowPilotTile8 : FlowPilotTileService(7)
class FlowPilotTile9 : FlowPilotTileService(8)

/** Opened by a long click on a FlowPilot tile (ACTION_QS_TILE_PREFERENCES): reports the click and closes. */
class TileLongClickActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val component = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME)
        }
        val slot = TileHub.slotOf(component?.className)
        if (slot >= 0 && TileHub.spec(slot) != null) {
            TileHub.finish(this, slot, TileFlags.LONG_PRESSED or TileHub.lockFlags(this))
        }
        finish()
    }
}
