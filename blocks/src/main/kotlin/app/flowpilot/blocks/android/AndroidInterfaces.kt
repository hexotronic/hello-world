package app.flowpilot.blocks.android

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.Base64
import android.util.TypedValue
import android.widget.RemoteViews
import android.widget.Toast
import app.flowpilot.blocks.InterfaceBounds
import app.flowpilot.blocks.InterfaceClick
import app.flowpilot.blocks.InterfaceContent
import app.flowpilot.blocks.InterfaceCreated
import app.flowpilot.blocks.InterfaceHub
import app.flowpilot.blocks.InterfaceKind
import app.flowpilot.blocks.InterfaceRenderer
import app.flowpilot.blocks.InterfaceUris
import app.flowpilot.blocks.LayoutDimension
import app.flowpilot.blocks.LayoutElement
import app.flowpilot.blocks.LayoutNode
import app.flowpilot.blocks.LayoutUnit
import app.flowpilot.blocks.LayoutValues
import app.flowpilot.blocks.R
import app.flowpilot.blocks.WidgetHosts
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * Builds [RemoteViews] for a custom interface (RESEARCH §37): every element is a resource with a
 * single view (fp_ui_*); children are added with addView and attributes applied with setters.
 */
class RemoteViewsBuilder(
    private val context: Context,
    private val uri: String,
    private val content: InterfaceContent,
    private val sdk: Int = Build.VERSION.SDK_INT,
) {
    private val node = R.id.fp_ui_node
    private val metrics = context.resources.displayMetrics
    private var requestCode = 0

    fun build(): RemoteViews {
        val root = RemoteViews(context.packageName, R.layout.fp_ui_root)
        val layout = content.layout ?: return RemoteViews(context.packageName, R.layout.fp_ui_widget_initial)
        layout.walk().firstOrNull { it.element.minSdk > sdk }?.let {
            throw BlockFailure("<${it.element.tag}> needs Android ${androidVersion(it.element.minSdk)} in a custom interface",
                "UnsupportedOperationException")
        }
        root.addView(node, views(layout, item = null))
        return root
    }

    private fun androidVersion(sdk: Int) = when (sdk) {
        31 -> "12"
        else -> "API $sdk"
    }

    private fun layoutOf(n: LayoutNode): Int {
        val vertical = n.attributes["orientation"]?.trim() == "vertical"
        return when (n.element) {
            LayoutElement.ADAPTER_VIEW_FLIPPER -> R.layout.fp_ui_adapter_view_flipper
            LayoutElement.ANALOG_CLOCK -> R.layout.fp_ui_analog_clock
            LayoutElement.BUTTON -> R.layout.fp_ui_button
            LayoutElement.CHECK_BOX -> R.layout.fp_ui_check_box
            LayoutElement.CHRONOMETER -> R.layout.fp_ui_chronometer
            LayoutElement.FRAME_LAYOUT -> R.layout.fp_ui_frame_layout
            LayoutElement.GRID_LAYOUT -> R.layout.fp_ui_grid_layout
            LayoutElement.GRID_VIEW -> R.layout.fp_ui_grid_view
            LayoutElement.IMAGE_BUTTON -> R.layout.fp_ui_image_button
            LayoutElement.IMAGE_VIEW -> R.layout.fp_ui_image_view
            // LinearLayout is horizontal unless declared vertical, RadioGroup vertical unless horizontal
            LayoutElement.LINEAR_LAYOUT ->
                if (vertical) R.layout.fp_ui_linear_layout_vertical else R.layout.fp_ui_linear_layout_horizontal
            LayoutElement.LIST_VIEW -> R.layout.fp_ui_list_view
            LayoutElement.PROGRESS_BAR ->
                if (n.attributes["style"]?.contains("Horizontal") == true) R.layout.fp_ui_progress_bar_horizontal else R.layout.fp_ui_progress_bar
            LayoutElement.RADIO_BUTTON -> R.layout.fp_ui_radio_button
            LayoutElement.RADIO_GROUP ->
                if (n.attributes["orientation"]?.trim() == "horizontal") R.layout.fp_ui_radio_group_horizontal else R.layout.fp_ui_radio_group_vertical
            LayoutElement.STACK_VIEW -> R.layout.fp_ui_stack_view
            LayoutElement.SWITCH -> R.layout.fp_ui_switch
            LayoutElement.TEXT_CLOCK -> R.layout.fp_ui_text_clock
            LayoutElement.TEXT_VIEW -> R.layout.fp_ui_text_view
            LayoutElement.VIEW_FLIPPER -> R.layout.fp_ui_view_flipper
        }
    }

    /** [n] and its children; [item] is the adapter (id, position) it's an item layout of. */
    private fun views(n: LayoutNode, item: Pair<String, Int>?): RemoteViews {
        val views = RemoteViews(context.packageName, layoutOf(n))
        val a = n.attributes
        common(views, n)
        if (n.element.textual) text(views, n)
        when (n.element) {
            LayoutElement.IMAGE_VIEW, LayoutElement.IMAGE_BUTTON -> {
                a["src"]?.let { views.setImageViewBitmap(node, image(it)) }
                a["tint"]?.let { views.setInt(node, "setColorFilter", color(n, "tint", it)) }
            }
            LayoutElement.PROGRESS_BAR -> {
                val horizontal = a["style"]?.contains("Horizontal") == true
                val indeterminate = a["indeterminate"]?.let { bool(n, "indeterminate", it) } ?: !horizontal
                views.setProgressBar(node, a["max"]?.let { int(n, "max", it) } ?: 100,
                    a["progress"]?.let { int(n, "progress", it) } ?: 0, indeterminate)
            }
            LayoutElement.CHRONOMETER -> {
                views.setChronometer(node, SystemClock.elapsedRealtime(), a["format"], true)
                a["countDown"]?.let { views.setChronometerCountDown(node, bool(n, "countDown", it)) }
            }
            LayoutElement.TEXT_CLOCK -> {
                a["format12Hour"]?.let { views.setCharSequence(node, "setFormat12Hour", it) }
                a["format24Hour"]?.let { views.setCharSequence(node, "setFormat24Hour", it) }
                a["timeZone"]?.let { views.setString(node, "setTimeZone", it) }
            }
            LayoutElement.LINEAR_LAYOUT, LayoutElement.RADIO_GROUP ->
                a["gravity"]?.let { views.setInt(node, "setGravity", gravity(n, it)) }
            LayoutElement.VIEW_FLIPPER, LayoutElement.ADAPTER_VIEW_FLIPPER ->
                a["flipInterval"]?.let { views.setInt(node, "setFlipInterval", int(n, "flipInterval", it)) }
            LayoutElement.GRID_VIEW -> a["numColumns"]?.let { views.setInt(node, "setNumColumns", int(n, "numColumns", it)) }
            else -> Unit
        }
        if (n.element.checkable && sdk >= 31) {
            a["checked"]?.let { views.setCompoundButtonChecked(node, bool(n, "checked", it)) }
        }
        if (n.element.adapter) adapter(views, n)
        if (n.reportsClicks) clicks(views, n, item)
        n.children.forEach { views.addView(node, views(it, item)) }
        return views
    }

    private fun common(views: RemoteViews, n: LayoutNode) {
        val a = n.attributes
        a["visibility"]?.let {
            views.setViewVisibility(node, when (it.trim()) {
                "visible" -> android.view.View.VISIBLE
                "invisible" -> android.view.View.INVISIBLE
                "gone" -> android.view.View.GONE
                else -> invalid(n, "visibility", it)
            })
        }
        val all = a["padding"]?.let { px(n, "padding", it) }
        if (all != null || PADDINGS.any { it in a }) {
            fun side(name: String, fallback: String? = null) =
                a[name]?.let { px(n, name, it) } ?: fallback?.let { f -> a[f]?.let { px(n, f, it) } } ?: all ?: 0
            views.setViewPadding(node, side("paddingLeft", "paddingStart"), side("paddingTop"),
                side("paddingRight", "paddingEnd"), side("paddingBottom"))
        }
        // only colors: other drawables can't be set on any view of another process
        a["background"]?.let { views.setInt(node, "setBackgroundColor", color(n, "background", it)) }
        a["contentDescription"]?.let { views.setContentDescription(node, it) }
        a["enabled"]?.let { views.setBoolean(node, "setEnabled", bool(n, "enabled", it)) }
        if (sdk >= 31) {
            a["layout_width"]?.let { views.setViewLayoutWidth(node, size(n, "layout_width", it).first, size(n, "layout_width", it).second) }
            a["layout_height"]?.let { views.setViewLayoutHeight(node, size(n, "layout_height", it).first, size(n, "layout_height", it).second) }
            MARGINS.forEach { (name, type) ->
                val value = a[name] ?: a["layout_margin"] ?: return@forEach
                val dimension = dimension(n, name, value)
                views.setViewLayoutMargin(node, type, dimension.value, dimension.unit.typedValueUnit)
            }
        }
    }

    private fun text(views: RemoteViews, n: LayoutNode) {
        val a = n.attributes
        a["text"]?.let { text ->
            val style = a["textStyle"]?.split('|')?.map { it.trim() }.orEmpty()
            val typeface = (if ("bold" in style) Typeface.BOLD else 0) or (if ("italic" in style) Typeface.ITALIC else 0)
            val styled: CharSequence = if (typeface == 0) {
                text
            } else {
                SpannableString(text).apply { setSpan(StyleSpan(typeface), 0, text.length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE) }
            }
            views.setTextViewText(node, styled)
        }
        a["textColor"]?.let { views.setTextColor(node, color(n, "textColor", it)) }
        a["textSize"]?.let {
            val size = dimension(n, "textSize", it)
            views.setTextViewTextSize(node, size.unit.typedValueUnit, size.value)
        }
        a["gravity"]?.let { views.setInt(node, "setGravity", gravity(n, it)) }
        a["maxLines"]?.let { views.setInt(node, "setMaxLines", int(n, "maxLines", it)) }
        a["hint"]?.let { views.setCharSequence(node, "setHint", it) }
    }

    private fun adapter(views: RemoteViews, n: LayoutNode) {
        if (sdk < 31) return
        val id = n.id
        val adapter = id?.let { content.adapters[it] }
        val builder = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(VIEW_TYPES)
        if (adapter != null) {
            for (position in 0 until adapter.count) {
                val item = adapter.items[position]?.let { views(it, id to position) }
                    ?: RemoteViews(context.packageName, R.layout.fp_ui_frame_layout)
                builder.addItem(position.toLong(), item)
            }
        }
        views.setRemoteAdapter(node, builder.build())
        if (id != null) {
            val template = Intent(context, InterfaceClickReceiver::class.java)
                .setData(clickData(id, adapter = true))
                .putExtra(InterfaceClickReceiver.EXTRA_URI, uri)
            views.setPendingIntentTemplate(node, PendingIntent.getBroadcast(context, requestCode++, template,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE))
        }
    }

    private fun clicks(views: RemoteViews, n: LayoutNode, item: Pair<String, Int>?) {
        val id = n.id ?: return
        if (item != null) {
            val fillIn = Intent()
                .putExtra(InterfaceClickReceiver.EXTRA_ELEMENT, id)
                .putExtra(InterfaceClickReceiver.EXTRA_POSITION, item.second)
            if (n.element.checkable && sdk >= 31) {
                views.setOnCheckedChangeResponse(node, RemoteViews.RemoteResponse.fromFillInIntent(fillIn))
            } else {
                views.setOnClickFillInIntent(node, fillIn)
            }
            return
        }
        val intent = Intent(context, InterfaceClickReceiver::class.java)
            .setData(clickData(id, adapter = false))
            .putExtra(InterfaceClickReceiver.EXTRA_URI, uri)
            .putExtra(InterfaceClickReceiver.EXTRA_ELEMENT, id)
        if (n.element.checkable && sdk >= 31) {
            // mutable: Android adds the checked state
            val pending = PendingIntent.getBroadcast(context, requestCode++, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            views.setOnCheckedChangeResponse(node, RemoteViews.RemoteResponse.fromPendingIntent(pending))
        } else {
            val pending = PendingIntent.getBroadcast(context, requestCode++, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(node, pending)
        }
    }

    // distinct data per interface and element, so their PendingIntents don't replace each other
    private fun clickData(element: String, adapter: Boolean): Uri = Uri.Builder().scheme("flowpilot-ui")
        .authority(if (adapter) "adapter" else "click").appendQueryParameter("uri", uri)
        .appendQueryParameter("id", element).build()

    private fun image(source: String): Bitmap {
        val value = source.trim()
        if (value.startsWith("data:", ignoreCase = true)) {
            val comma = value.indexOf(',')
            if (comma < 0 || !value.substring(0, comma).endsWith(";base64")) {
                throw BlockFailure("Only base64 data URIs are supported: ${value.take(40)}", "IllegalArgumentException")
            }
            val bytes = Base64.decode(value.substring(comma + 1), Base64.DEFAULT)
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw BlockFailure("Can't decode the image of the data URI (SVG isn't supported)", "IOException")
        }
        return AndroidExtraUiHost.loadIcon(context, value)
    }

    private fun invalid(n: LayoutNode, attribute: String, value: String): Nothing =
        throw BlockFailure("Invalid android:$attribute '$value' of <${n.element.tag}>", "IllegalArgumentException")

    private fun color(n: LayoutNode, attribute: String, value: String) = LayoutValues.color(value) ?: invalid(n, attribute, value)

    private fun bool(n: LayoutNode, attribute: String, value: String) = LayoutValues.bool(value) ?: invalid(n, attribute, value)

    private fun int(n: LayoutNode, attribute: String, value: String) = LayoutValues.integer(value) ?: invalid(n, attribute, value)

    private fun gravity(n: LayoutNode, value: String) = LayoutValues.gravity(value) ?: invalid(n, "gravity", value)

    private fun dimension(n: LayoutNode, attribute: String, value: String) = LayoutValues.dimension(value) ?: invalid(n, attribute, value)

    private fun px(n: LayoutNode, attribute: String, value: String): Int {
        val d = dimension(n, attribute, value)
        return TypedValue.applyDimension(d.unit.typedValueUnit, d.value, metrics).roundToInt()
    }

    /** Layout size as (value, TypedValue unit); match_parent/wrap_content as -1/-2 px. */
    private fun size(n: LayoutNode, attribute: String, value: String): Pair<Float, Int> {
        val d = LayoutValues.dimension(value, layoutSize = true) ?: invalid(n, attribute, value)
        return d.value to if (d.value == LayoutDimension.MATCH_PARENT || d.value == LayoutDimension.WRAP_CONTENT) {
            LayoutUnit.PX.typedValueUnit
        } else {
            d.unit.typedValueUnit
        }
    }

    private companion object {
        const val VIEW_TYPES = 32
        val PADDINGS = listOf("paddingLeft", "paddingTop", "paddingRight", "paddingBottom", "paddingStart", "paddingEnd")
        val MARGINS = listOf(
            "layout_marginLeft" to RemoteViews.MARGIN_LEFT,
            "layout_marginTop" to RemoteViews.MARGIN_TOP,
            "layout_marginRight" to RemoteViews.MARGIN_RIGHT,
            "layout_marginBottom" to RemoteViews.MARGIN_BOTTOM,
        )
    }
}

/** Shows custom interface content in FlowPilot widgets. */
class AndroidInterfaceRenderer(context: Context) : InterfaceRenderer {
    private val context = context.applicationContext

    override fun render(uri: String, content: InterfaceContent): Boolean {
        val (kind, id) = InterfaceUris.parse(uri) ?: return false
        return when (kind) {
            InterfaceKind.WIDGET -> {
                val manager = AppWidgetManager.getInstance(context) ?: return false
                if (id !in FlowPilotWidget.ids(context)) return false
                manager.updateAppWidget(id, RemoteViewsBuilder(context, uri, content).build())
                true
            }
            // screensavers and wallpapers show the views in FlowPilot's own process
            InterfaceKind.SCREENSAVER, InterfaceKind.WALLPAPER -> {
                if (!InterfaceSurfaces.isShown(uri)) return false
                val clickable = content.layout?.walk()?.any { it.reportsClicks || it.element.adapter } == true
                InterfaceSurfaces.show(uri, RemoteViewsBuilder(context, uri, content).build(), clickable)
            }
            // a notification is posted again with the new layout
            InterfaceKind.NOTIFICATION -> AndroidNotificationHost.current?.updateInterface(id, content.layout) ?: false
        }
    }

    companion object {
        /** Connects [hub] to Android once. */
        fun install(context: Context, hub: InterfaceHub = InterfaceHub.shared) {
            synchronized(this) {
                if (hub.renderer != null) return
                hub.renderer = AndroidInterfaceRenderer(context)
                if (hub === InterfaceHub.shared) ChoiceWatcher.start(context.applicationContext, hub)
            }
        }

        internal fun bounds(manager: AppWidgetManager, id: Int): InterfaceBounds {
            val options = manager.getAppWidgetOptions(id)
            return InterfaceBounds(
                minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).toDouble(),
                minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT).toDouble(),
                maxWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH).toDouble(),
                maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).toDouble(),
                displayId = null,
            )
        }
    }
}

/** The "FlowPilot" home screen widget: reports updates, size changes and removal to the hub. */
class FlowPilotWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        AndroidInterfaceRenderer.install(context)
        ids.forEach { InterfaceHub.shared.requestUpdate(InterfaceUris.of(InterfaceKind.WIDGET, it), AndroidInterfaceRenderer.bounds(manager, it)) }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle) {
        AndroidInterfaceRenderer.install(context)
        InterfaceHub.shared.requestUpdate(InterfaceUris.of(InterfaceKind.WIDGET, id), AndroidInterfaceRenderer.bounds(manager, id))
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        ids.forEach { InterfaceHub.shared.dismiss(InterfaceUris.of(InterfaceKind.WIDGET, it)) }
    }

    companion object {
        fun ids(context: Context): Set<Int> = AppWidgetManager.getInstance(context)
            ?.getAppWidgetIds(ComponentName(context, FlowPilotWidget::class.java))?.toSet().orEmpty()
    }
}

/** Clicks on custom interface elements → [InterfaceHub.click]. */
class InterfaceClickReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uri = intent.getStringExtra(EXTRA_URI) ?: return
        val element = intent.getStringExtra(EXTRA_ELEMENT) ?: return
        val position = if (intent.hasExtra(EXTRA_POSITION)) intent.getIntExtra(EXTRA_POSITION, 0) else null
        val checked = if (intent.hasExtra(RemoteViews.EXTRA_CHECKED)) intent.getBooleanExtra(RemoteViews.EXTRA_CHECKED, false) else null
        InterfaceHub.shared.click(uri, InterfaceClick(element, position, checked))
    }

    companion object {
        const val EXTRA_URI = "app.flowpilot.extra.INTERFACE_URI"
        const val EXTRA_ELEMENT = "app.flowpilot.extra.ELEMENT_ID"
        const val EXTRA_POSITION = "app.flowpilot.extra.ITEM_POSITION"
    }
}

/**
 * Shown when the FlowPilot widget is added: the user picks a fiber waiting in Widget configure;
 * the widget is kept once that fiber reached Interface request? (RESEARCH §37).
 */
class WidgetConfigureActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        // only widgets bound to FlowPilot, not any id another app passes
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID || id !in FlowPilotWidget.ids(this)) {
            finish()
            return
        }
        AndroidInterfaceRenderer.install(this)
        val manager = AppWidgetManager.getInstance(this)
        val host = manager.getAppWidgetOptions(id)
            .getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, WidgetHosts.HOME_SCREEN)
        val offers = InterfaceHub.shared.setupOffers(InterfaceKind.WIDGET, host)
        if (offers.isEmpty()) {
            Toast.makeText(this, "No flow is waiting in Widget configure", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        // the chooser only shows title and flow title
        val choices = offers.map { app.flowpilot.blocks.EntryOffer(it.id, app.flowpilot.blocks.EntryKind.ASSIST, it.title, it.flowTitle, false) }
        EntryChooser.choose(this, choices) { picked ->
            val offer = picked?.let { p -> offers.firstOrNull { it.id == p.id } }
            if (offer == null) {
                finish()
                return@choose
            }
            val uri = InterfaceUris.of(InterfaceKind.WIDGET, id)
            if (!InterfaceHub.shared.deliverSetup(offer.id, InterfaceCreated(uri, host))) {
                finish()
                return@choose
            }
            InterfaceHub.shared.requestUpdate(uri, AndroidInterfaceRenderer.bounds(manager, id))
            scope.launch {
                val configured = withTimeoutOrNull(CONFIGURE_TIMEOUT_MS) { InterfaceHub.shared.awaitConfigured(uri) } == true
                if (configured) {
                    setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                } else {
                    InterfaceHub.shared.dismiss(uri)
                    Toast.makeText(this@WidgetConfigureActivity, "The flow didn't reach Interface request", Toast.LENGTH_LONG).show()
                }
                finish()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val CONFIGURE_TIMEOUT_MS = 30_000L
    }
}
