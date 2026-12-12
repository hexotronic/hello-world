package app.flowpilot.blocks.android

import android.app.Activity
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.dreams.DreamService
import android.service.wallpaper.WallpaperService
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.Toast
import app.flowpilot.blocks.EntryKind
import app.flowpilot.blocks.EntryOffer
import app.flowpilot.blocks.InterfaceBounds
import app.flowpilot.blocks.InterfaceCreated
import app.flowpilot.blocks.InterfaceFeatures
import app.flowpilot.blocks.InterfaceHub
import app.flowpilot.blocks.InterfaceKind
import app.flowpilot.blocks.InterfaceSetupOffer
import app.flowpilot.blocks.InterfaceUris
import app.flowpilot.blocks.R
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Where screensavers and wallpapers show custom interfaces: one host view per interface URI (RESEARCH §38). */
internal object InterfaceSurfaces {
    fun interface Host {
        /** Shows [views] (main thread); [clickable] if elements react to touches. */
        fun show(views: RemoteViews, clickable: Boolean)
    }

    private val main = Handler(Looper.getMainLooper())
    private val hosts = ConcurrentHashMap<String, Host>()
    private val nextId = AtomicInteger(1)

    fun newUri(kind: InterfaceKind): String = InterfaceUris.of(kind, nextId.getAndIncrement())

    fun register(uri: String, host: Host) {
        hosts[uri] = host
    }

    fun unregister(uri: String) {
        hosts.remove(uri)
    }

    fun isShown(uri: String) = hosts.containsKey(uri)

    fun show(uri: String, views: RemoteViews, clickable: Boolean): Boolean {
        val host = hosts[uri] ?: return false
        main.post { if (hosts[uri] === host) host.show(views, clickable) }
        return true
    }

    /** Puts [views] into [frame], replacing what it showed. */
    fun apply(frame: FrameLayout, views: RemoteViews) {
        frame.removeAllViews()
        frame.addView(views.apply(frame.context, frame))
    }

    /** The layout shown until the flow submits one. */
    fun waiting(frame: FrameLayout) {
        frame.removeAllViews()
        frame.addView(LayoutInflater.from(frame.context).inflate(R.layout.fp_ui_widget_initial, frame, false))
    }

    fun bounds(context: Context, widthPx: Int, heightPx: Int, displayId: Int?): InterfaceBounds {
        val density = context.resources.displayMetrics.density
        val width = widthPx / density.toDouble()
        val height = heightPx / density.toDouble()
        return InterfaceBounds(width, height, width, height, displayId)
    }

    /**
     * When a screensaver or wallpaper starts without a chosen setup and exactly one fiber waits,
     * that one is chosen.
     */
    fun chooseIfOnlyOne(hub: InterfaceHub, kind: InterfaceKind, accepts: (InterfaceSetupOffer) -> Boolean) {
        if (hub.chosenFlags(kind) != null) return
        hub.setupOffers(kind).filter(accepts).singleOrNull()?.let { hub.chooseSetup(it.id) }
    }
}

/**
 * Watches which screensaver and wallpaper Android uses; when it isn't FlowPilot's any more, a
 * waiting Screensaver/Wallpaper created? takes NO.
 */
internal object ChoiceWatcher {
    private const val SCREENSAVER_COMPONENTS = "screensaver_components"

    fun start(context: Context, hub: InterfaceHub) {
        val main = Handler(Looper.getMainLooper())
        runCatching {
            context.contentResolver.registerContentObserver(Settings.Secure.getUriFor(SCREENSAVER_COMPONENTS), false,
                object : ContentObserver(main) {
                    override fun onChange(selfChange: Boolean) {
                        if (!screensaverIsOurs(context)) hub.deselect(InterfaceKind.SCREENSAVER)
                    }
                })
        }
        if (Build.VERSION.SDK_INT >= 27) {
            runCatching {
                WallpaperManager.getInstance(context).addOnColorsChangedListener({ _, _ ->
                    if (!wallpaperIsOurs(context)) hub.deselect(InterfaceKind.WALLPAPER)
                }, main)
            }
        }
    }

    fun screensaverIsOurs(context: Context): Boolean {
        val components = Settings.Secure.getString(context.contentResolver, SCREENSAVER_COMPONENTS) ?: return false
        return components.split(',').any { ComponentName.unflattenFromString(it.trim())?.packageName == context.packageName }
    }

    fun wallpaperIsOurs(context: Context): Boolean =
        runCatching { WallpaperManager.getInstance(context).wallpaperInfo?.packageName == context.packageName }.getOrDefault(false)
}

/** The "FlowPilot" screensaver: each start is a new interface for the chosen Screensaver setup. */
open class FlowPilotDream : DreamService() {
    /** Feature flags of this variant. */
    protected open val features = 0

    private var uri: String? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        AndroidInterfaceRenderer.install(this)
        isFullscreen = true
        isInteractive = false
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        InterfaceSurfaces.waiting(frame)
        setContentView(frame)
        val hub = InterfaceHub.shared
        InterfaceSurfaces.chooseIfOnlyOne(hub, InterfaceKind.SCREENSAVER) { it.flags and InterfaceFeatures.NO_CLOCK == features }
        val uri = InterfaceSurfaces.newUri(InterfaceKind.SCREENSAVER).also { uri = it }
        InterfaceSurfaces.register(uri) { views, clickable ->
            // touches exit the screensaver unless the layout has elements to click
            isInteractive = clickable
            InterfaceSurfaces.apply(frame, views)
        }
        hub.created(InterfaceKind.SCREENSAVER, InterfaceCreated(uri, features))
        frame.post {
            hub.requestUpdate(uri, InterfaceSurfaces.bounds(this, frame.width, frame.height, frame.display?.displayId))
        }
        frame.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) {
                hub.requestUpdate(uri, InterfaceSurfaces.bounds(this, r - l, b - t, frame.display?.displayId))
            }
        }
    }

    override fun onDetachedFromWindow() {
        uri?.let {
            InterfaceSurfaces.unregister(it)
            InterfaceHub.shared.dismiss(it)
        }
        uri = null
        super.onDetachedFromWindow()
    }
}

/** The screensaver variant without clock and complications (feature 0x01). */
class FlowPilotDreamNoClock : FlowPilotDream() {
    override val features = InterfaceFeatures.NO_CLOCK
}

/** The "FlowPilot" live wallpaper: draws the interface of the chosen Wallpaper setup. */
class FlowPilotWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = InterfaceEngine()

    private inner class InterfaceEngine : Engine() {
        private val main = Handler(Looper.getMainLooper())
        private val frame = FrameLayout(this@FlowPilotWallpaperService).apply { setBackgroundColor(Color.BLACK) }
        private var uri: String? = null
        private var width = 0
        private var height = 0
        private var visible = false
        private val tick = object : Runnable {
            override fun run() {
                draw()
                if (visible) main.postDelayed(this, TICK_MS)
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            AndroidInterfaceRenderer.install(this@FlowPilotWallpaperService)
            InterfaceSurfaces.waiting(frame)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            this.width = width
            this.height = height
            val hub = InterfaceHub.shared
            val displayId = if (Build.VERSION.SDK_INT >= 30) displayContext?.display?.displayId else null
            val bounds = InterfaceSurfaces.bounds(this@FlowPilotWallpaperService, width, height, displayId)
            val known = uri
            if (known != null) {
                hub.requestUpdate(known, bounds)
            } else {
                InterfaceSurfaces.chooseIfOnlyOne(hub, InterfaceKind.WALLPAPER) { true }
                setTouchEventsEnabled(hub.chosenFlags(InterfaceKind.WALLPAPER)?.and(InterfaceFeatures.INTERACTIVE) != 0)
                val created = InterfaceSurfaces.newUri(InterfaceKind.WALLPAPER).also { uri = it }
                InterfaceSurfaces.register(created) { views, _ ->
                    InterfaceSurfaces.apply(frame, views)
                    draw()
                }
                hub.created(InterfaceKind.WALLPAPER, InterfaceCreated(created, features()))
                hub.requestUpdate(created, bounds)
            }
            draw()
        }

        /** 1 home screen, 2 lock screen (Android 14+ tells; before both are assumed), 0 for a preview. */
        private fun features(): Int = when {
            isPreview -> 0
            Build.VERSION.SDK_INT >= 34 -> wallpaperFlags and (InterfaceFeatures.HOME_SCREEN or InterfaceFeatures.LOCK_SCREEN)
            else -> InterfaceFeatures.HOME_SCREEN or InterfaceFeatures.LOCK_SCREEN
        }

        override fun onVisibilityChanged(visible: Boolean) {
            this.visible = visible
            main.removeCallbacks(tick)
            if (visible) tick.run()
        }

        override fun onTouchEvent(event: MotionEvent) {
            frame.dispatchTouchEvent(event)
            draw()
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            draw()
        }

        override fun onDestroy() {
            main.removeCallbacks(tick)
            uri?.let {
                InterfaceSurfaces.unregister(it)
                InterfaceHub.shared.dismiss(it)
            }
            if (!isPreview && !ChoiceWatcher.wallpaperIsOurs(this@FlowPilotWallpaperService)) {
                InterfaceHub.shared.deselect(InterfaceKind.WALLPAPER)
            }
            super.onDestroy()
        }

        private fun draw() {
            if (width <= 0 || height <= 0) return
            frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            frame.layout(0, 0, width, height)
            val holder = surfaceHolder
            val canvas = runCatching { holder.lockCanvas() }.getOrNull() ?: return
            try {
                canvas.drawColor(Color.BLACK)
                frame.draw(canvas)
            } finally {
                holder.unlockCanvasAndPost(canvas)
            }
        }
    }

    private companion object {
        // clocks and chronometers aren't attached to a window, so the wallpaper redraws itself
        const val TICK_MS = 1000L
    }
}

/** Settings of FlowPilot's screensaver or wallpaper: the user chooses a waiting setup block. */
abstract class InterfaceSetupActivity(private val kind: InterfaceKind, private val blockName: String) : Activity() {
    protected open fun accepts(offer: InterfaceSetupOffer) = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AndroidInterfaceRenderer.install(this)
        val hub = InterfaceHub.shared
        val offers = hub.setupOffers(kind).filter(::accepts)
        if (offers.isEmpty()) {
            Toast.makeText(this, "No flow is waiting in $blockName", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        // the chooser only shows title and flow title
        val choices = offers.map { EntryOffer(it.id, EntryKind.ASSIST, it.title, it.flowTitle, false) }
        EntryChooser.choose(this, choices) { picked ->
            if (picked != null && hub.chooseSetup(picked.id)) {
                Toast.makeText(this, "FlowPilot shows \"${picked.title}\"", Toast.LENGTH_SHORT).show()
            }
            finish()
        }
    }
}

class ScreensaverSetupActivity : InterfaceSetupActivity(InterfaceKind.SCREENSAVER, "Screensaver setup")

class WallpaperSetupActivity : InterfaceSetupActivity(InterfaceKind.WALLPAPER, "Wallpaper setup")
