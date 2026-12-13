package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port

private const val EXPERIMENTAL = "Experimental: custom interfaces may still change."

private fun BlockContext.argText(id: String) = text(id)?.trim()?.ifEmpty { null }

private fun BlockContext.interfaceUri(): String {
    val uri = argText("uri") ?: invalidArgument("Interface URI", "required")
    if (InterfaceUris.parse(uri) == null) invalidArgument("Interface URI", "'$uri' isn't a FlowPilot interface URI")
    return uri
}

private fun interfaceUriParam() = ParamSpec("uri", "Interface URI", ParamType.TEXT,
    help = "URI of the interface, from Widget configure or Notification show, e.g. flowpilot://interface/widget/12.")

private fun BlockContext.adapterId(required: Boolean): String? {
    val raw = argText("adapter") ?: if (required) invalidArgument("Adapter UI element id", "required") else return null
    return LayoutValues.idName(raw) ?: raw.takeIf { Regex("[A-Za-z_][A-Za-z0-9_.]*").matches(it) }
        ?: invalidArgument("Adapter UI element id", "'$raw' isn't an identifier name")
}

private fun adapterParam(help: String) = ParamSpec("adapter", "Adapter UI element id", ParamType.TEXT, help = help)

/** Widget configure: waits until the user added a FlowPilot widget and chose this block for it. */
class WidgetConfigureBlock(private val hub: InterfaceHub) : BlockDefinition {
    override val typeId = "interface.widget_configure"
    override val displayName = "Widget configure"
    override val description = "Waits until the user added the \"FlowPilot\" home screen widget and chose this block for it. " +
        "An Interface request? block in the same fiber must follow; it completes the setup. To await another widget, " +
        "connect the NEW path of a Fork to this block."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val notice = EXPERIMENTAL
    override val params = listOf(
        ParamSpec("title", "Title", ParamType.TEXT, help = "Shown when choosing the flow for a widget; default is the flow title."),
        ParamSpec("hosts", "Host categories", ParamType.CHOICES,
            choices = listOf(Choice("home_screen", "Home screen"), Choice("keyguard", "Lock screen"), Choice("search_box", "Search box")),
            help = "Where the widget may be added; default is any host."),
    )
    override val outputs = listOf(
        OutputSpec("uri", "Interface URI", "URI of the new widget interface."),
        OutputSpec("host", "Host category", "Where it was added: 1 home screen, 2 lock screen, 4 search box."),
    )

    override fun summary(block: Block) = block.paramText("title")?.let { "Widget $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val hosts = if (ctx.isParamSet("hosts") && ctx.param("hosts") != Value.Null) {
            ctx.choiceIds("hosts").fold(0) { flags, id ->
                flags or when (id) {
                    "home_screen" -> WidgetHosts.HOME_SCREEN
                    "keyguard" -> WidgetHosts.KEYGUARD
                    "search_box" -> WidgetHosts.SEARCH_BOX
                    else -> invalidArgument("Host categories", "unknown host '$id'")
                }
            }
        } else {
            0
        }
        val title = ctx.argText("title") ?: ctx.flow.title
        val created = ctx.waitFor { hub.awaitSetup(InterfaceKind.WIDGET, title, ctx.flow.title, hosts) }
        ctx.setOutput("uri", Value.Text(created.uri))
        ctx.setOutput("host", Value.of(created.flags.toDouble()))
        return Port.OK
    }
}

/** Interface request?: waits until a custom interface asks for an update. */
class InterfaceRequestBlock(private val hub: InterfaceHub) : BlockDefinition {
    override val typeId = "interface.interface_request"
    override val displayName = "Interface request?"
    override val description = "Waits until the interface asks for an update: when it was created, after a reboot and " +
        "when its size changed. Then submit a layout with Interface layout update?. NO when the interface was removed. " +
        "After Widget configure, this block completes the widget setup."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val notice = EXPERIMENTAL
    override val params = listOf(interfaceUriParam())
    override val outputs = listOf(
        OutputSpec("minWidth", "Minimum width", "Smallest expected width in dip."),
        OutputSpec("minHeight", "Minimum height", "Smallest expected height in dip."),
        OutputSpec("maxWidth", "Maximum width", "Largest expected width in dip."),
        OutputSpec("maxHeight", "Maximum height", "Largest expected height in dip."),
        OutputSpec("displayId", "Display id", "Display showing the interface, null if unknown."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.interfaceUri()
        val bounds = ctx.waitFor { hub.awaitRequest(uri) } ?: return Port.NO
        ctx.setOutput("minWidth", Value.of(bounds.minWidth))
        ctx.setOutput("minHeight", Value.of(bounds.minHeight))
        ctx.setOutput("maxWidth", Value.of(bounds.maxWidth))
        ctx.setOutput("maxHeight", Value.of(bounds.maxHeight))
        ctx.setOutput("displayId", bounds.displayId?.let { Value.of(it.toDouble()) } ?: Value.Null)
        return Port.YES
    }
}

/** Interface layout update?: shows a layout XML document in a custom interface or one adapter item. */
class InterfaceLayoutUpdateBlock(private val hub: InterfaceHub) : BlockDefinition {
    override val typeId = "interface.interface_layout_update"
    override val displayName = "Interface layout update?"
    override val description = "Shows a layout in the interface, or in one item of an adapter element (ListView, GridView, " +
        "StackView, AdapterViewFlipper) when both adapter id and item position are given. NO when the interface was removed."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val notice = EXPERIMENTAL
    override val params = listOf(
        interfaceUriParam(),
        ParamSpec("layout", "Layout XML", ParamType.TEXT, multiline = true,
            help = "Layout document: UI elements such as LinearLayout, TextView, Button, ImageView with android: attributes."),
        adapterParam("Adapter element whose item to update; requires item position. Default updates the interface layout."),
        ParamSpec("position", "Item position", ParamType.NUMBER, help = "Position of the adapter item; requires the adapter id."),
    )

    override fun summary(block: Block) = block.paramText("adapter")?.let { "Layout update item of $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.interfaceUri()
        val layout = CustomLayout.parse(ctx.text("layout")?.ifBlank { null } ?: invalidArgument("Layout XML", "required"))
        val adapter = ctx.adapterId(required = false)
        val hasPosition = ctx.isParamSet("position") && ctx.param("position") != Value.Null
        if ((adapter != null) != hasPosition) {
            invalidArgument(if (adapter == null) "Adapter UI element id" else "Item position", "required with the other one")
        }
        val shown = if (adapter != null) {
            val position = ctx.number("position", "Item position")!!
            if (position < 0 || position != Math.floor(position)) invalidArgument("Item position", "must be a whole number ≥ 0")
            ctx.waitFor { hub.updateItem(uri, adapter, position.toInt(), layout) }
        } else {
            ctx.waitFor { hub.updateLayout(uri, layout) }
        }
        return if (shown) Port.YES else Port.NO
    }
}

/** Interface clicked?: waits until a UI element of a custom interface was clicked. */
class InterfaceClickedBlock(private val hub: InterfaceHub) : BlockDefinition {
    override val typeId = "interface.interface_clicked"
    override val displayName = "Interface clicked?"
    override val description = "Waits until a UI element of the interface was clicked. Elements need an android:id and " +
        "must be buttons or have android:clickable=\"true\". NO when the interface was removed. Connect it to the NEW " +
        "path of a Fork, so the interface can still handle update requests."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val notice = EXPERIMENTAL
    override val params = listOf(interfaceUriParam())
    override val outputs = listOf(
        OutputSpec("id", "UI element id", "Identifier name of the clicked element."),
        OutputSpec("position", "Item position", "Position of the clicked adapter item; null for other elements."),
        OutputSpec("checked", "Checked", "Checked state of a CheckBox, Switch or RadioButton; null for other elements."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.interfaceUri()
        val click = ctx.waitFor { hub.awaitClick(uri) } ?: return Port.NO
        ctx.setOutput("id", Value.Text(click.elementId))
        ctx.setOutput("position", click.position?.let { Value.of(it.toDouble()) } ?: Value.Null)
        ctx.setOutput("checked", click.checked?.let { if (it) Value.TRUE else Value.FALSE } ?: Value.Null)
        return Port.YES
    }
}

/** Interface item request?: waits until an adapter element needs the layout of an item. */
class InterfaceItemRequestBlock(private val hub: InterfaceHub) : BlockDefinition {
    override val typeId = "interface.interface_item_request"
    override val displayName = "Interface item request?"
    override val description = "Waits until an adapter element of the interface needs an item; submit its layout with " +
        "Interface layout update? (adapter id and item position). NO when the interface was removed. Connect it to the " +
        "NEW path of a Fork."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val notice = EXPERIMENTAL
    override val params = listOf(interfaceUriParam(), adapterParam("Identifier name of the adapter element (android:id)."))
    override val outputs = listOf(OutputSpec("position", "Item position", "Position of the requested item."))

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.interfaceUri()
        val adapter = ctx.adapterId(required = true)!!
        val position = ctx.waitFor { hub.awaitItemRequest(uri, adapter) } ?: return Port.NO
        ctx.setOutput("position", Value.of(position.toDouble()))
        return Port.YES
    }
}

/** Interface adapter update?: sets the number of items of an adapter element and/or invalidates them. */
class InterfaceAdapterUpdateBlock(private val hub: InterfaceHub) : BlockDefinition {
    override val typeId = "interface.interface_adapter_update"
    override val displayName = "Interface adapter update?"
    override val description = "Sets how many items an adapter element of the interface shows and/or invalidates them; " +
        "Interface item request? then proceeds for each item that needs a layout. Leave item count empty and invalidate " +
        "off to read the current count. NO when the interface was removed."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val notice = EXPERIMENTAL
    override val params = listOf(
        interfaceUriParam(),
        adapterParam("Identifier name of the adapter element (android:id)."),
        ParamSpec("count", "Item count", ParamType.NUMBER, help = "Number of items; default is to not change it."),
        ParamSpec("invalidate", "Invalidate", ParamType.BOOLEAN, Value.FALSE, help = "Request all items again."),
    )
    override val outputs = listOf(OutputSpec("count", "Item count", "Number of items before the update."))

    override suspend fun execute(ctx: BlockContext): Port {
        val uri = ctx.interfaceUri()
        val adapter = ctx.adapterId(required = true)!!
        val count = if (ctx.isParamSet("count") && ctx.param("count") != Value.Null) {
            val value = ctx.number("count", "Item count")!!
            if (value < 0 || value != Math.floor(value) || value > MAX_ITEMS) {
                invalidArgument("Item count", "must be a whole number from 0 to $MAX_ITEMS")
            }
            value.toInt()
        } else {
            null
        }
        val before = ctx.waitFor { hub.updateAdapter(uri, adapter, count, ctx.param("invalidate").truthy) } ?: return Port.NO
        ctx.setOutput("count", Value.of(before.toDouble()))
        return Port.YES
    }

    private companion object {
        // widgets hold all item layouts in memory
        const val MAX_ITEMS = 1000
    }
}

private fun BlockContext.setupTitle() = argText("title") ?: flow.title

/** Screensaver setup: waits until the user chose this block for FlowPilot's screensaver. */
class ScreensaverSetupBlock(private val hub: InterfaceHub) : BlockDefinition {
    override val typeId = "interface.screensaver_setup"
    override val displayName = "Screensaver setup"
    override val description = "Waits until the user chose this block for the \"FlowPilot\" screensaver: Android settings → " +
        "Display → Screen saver → FlowPilot → settings. If it's the only one waiting, starting the screensaver chooses it. " +
        "A Screensaver created? block in the same fiber must follow."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val notice = EXPERIMENTAL
    override val params = listOf(
        ParamSpec("title", "Title", ParamType.TEXT, help = "Shown when choosing the flow; default is the flow title."),
        ParamSpec("flags", "Flags", ParamType.CHOICES, choices = listOf(Choice("no_clock", "Without clock")),
            help = "Without clock: only for the screensaver \"FlowPilot (no clock)\", which hides clock and complications " +
                "(Android 13+, mostly tablets)."),
    )

    override fun summary(block: Block) = block.paramText("title")?.let { "Screensaver $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val flags = ctx.choiceIds("flags").fold(0) { flags, id ->
            flags or when (id) {
                "no_clock" -> InterfaceFeatures.NO_CLOCK
                else -> invalidArgument("Flags", "unknown flag '$id'")
            }
        }
        ctx.waitFor { hub.awaitSetup(InterfaceKind.SCREENSAVER, ctx.setupTitle(), ctx.flow.title, flags, ctx.fiberUri) }
        return Port.OK
    }
}

/** Wallpaper setup: waits until the user chose this block for FlowPilot's live wallpaper. */
class WallpaperSetupBlock(private val hub: InterfaceHub) : BlockDefinition {
    override val typeId = "interface.wallpaper_setup"
    override val displayName = "Wallpaper setup"
    override val description = "Waits until the user chose this block for the \"FlowPilot\" live wallpaper (its settings in the " +
        "wallpaper picker). If it's the only one waiting, showing the wallpaper chooses it. A Wallpaper created? block in the " +
        "same fiber must follow. To open the picker, use App start with action android.service.wallpaper.CHANGE_LIVE_WALLPAPER " +
        "and the extra android.service.wallpaper.extra.LIVE_WALLPAPER_COMPONENT as ComponentName " +
        "app.flowpilot/app.flowpilot.blocks.android.FlowPilotWallpaperService."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val notice = EXPERIMENTAL
    override val params = listOf(
        ParamSpec("title", "Title", ParamType.TEXT, help = "Shown when choosing the flow; default is the flow title."),
        ParamSpec("interactive", "Interactive", ParamType.BOOLEAN, Value.FALSE, help = "The wallpaper handles touches such as clicks."),
    )

    override fun summary(block: Block) = block.paramText("title")?.let { "Wallpaper $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val flags = if (ctx.param("interactive").truthy) InterfaceFeatures.INTERACTIVE else 0
        ctx.waitFor { hub.awaitSetup(InterfaceKind.WALLPAPER, ctx.setupTitle(), ctx.flow.title, flags, ctx.fiberUri) }
        return Port.OK
    }
}

/** Screensaver/Wallpaper created?: waits for a new interface of the setup chosen in this fiber. */
abstract class InterfaceCreatedBlock(private val hub: InterfaceHub, private val interfaceKind: InterfaceKind) : BlockDefinition {
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.DECISION
    override val notice = EXPERIMENTAL

    override suspend fun execute(ctx: BlockContext): Port {
        val created = ctx.waitFor { hub.awaitCreated(interfaceKind, ctx.fiberUri) } ?: return Port.NO
        ctx.setOutput("uri", Value.Text(created.uri))
        ctx.setOutput("features", Value.of(created.flags.toDouble()))
        return Port.YES
    }
}

class ScreensaverCreatedBlock(hub: InterfaceHub) : InterfaceCreatedBlock(hub, InterfaceKind.SCREENSAVER) {
    override val typeId = "interface.screensaver_created"
    override val displayName = "Screensaver created?"
    override val description = "Waits until the screensaver set up by the Screensaver setup block before (same fiber) starts. " +
        "NO when another flow's setup or another screensaver was chosen. To await the next start, connect the NEW path of a " +
        "Fork to this block."
    override val outputs = listOf(
        OutputSpec("uri", "Interface URI", "URI of the new screensaver interface."),
        OutputSpec("features", "Features", "Bitwise flags: 1 = without clock and complications."),
    )
}

class WallpaperCreatedBlock(hub: InterfaceHub) : InterfaceCreatedBlock(hub, InterfaceKind.WALLPAPER) {
    override val typeId = "interface.wallpaper_created"
    override val displayName = "Wallpaper created?"
    override val description = "Waits until the live wallpaper set up by the Wallpaper setup block before (same fiber) is shown, " +
        "also as preview in the picker. NO when another flow's setup or another wallpaper was chosen. To await the next one, " +
        "connect the NEW path of a Fork to this block."
    override val outputs = listOf(
        OutputSpec("uri", "Interface URI", "URI of the new wallpaper interface."),
        OutputSpec("features", "Features", "Bitwise flags: 1 = home screen, 2 = lock screen; 0 for a preview."),
    )
}
