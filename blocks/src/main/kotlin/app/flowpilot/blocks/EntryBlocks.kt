package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.model.Block
import app.flowpilot.model.Port

private fun BlockContext.entryTitle() = text("title")?.trim()?.ifEmpty { null } ?: flow.title

private const val REPLY_KEY = "process_text_reply"

/** Process text selection: awaits text the user sends to FlowPilot from another app's selection menu. */
class ProcessTextSelectionBlock(private val hub: EntryHub) : BlockDefinition {
    override val typeId = "interface.process_text_selection"
    override val displayName = "Process text selection"
    override val description = "Waits until text selected in another app was sent to this flow: select text, then " +
        "choose \"FlowPilot\" in the menu. If the text can be replaced, the SET path runs; a Process text set block in " +
        "the same fiber completes it. OK runs for read-only text or when SET isn't connected."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.SPECIAL
    override val ports = listOf(Port.OK, Port.SET)
    override val params = listOf(
        ParamSpec("title", "Title", ParamType.TEXT, help = "Shown when choosing the flow; default is the flow title."),
    )
    override val outputs = listOf(OutputSpec("text", "Selected text"))

    override fun summary(block: Block) = block.paramText("title")?.let { "Process text $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val request = ctx.waitFor { hub.await(EntryKind.PROCESS_TEXT, ctx.entryTitle(), ctx.flow.title, onLockScreen = false) }
            as? ProcessTextRequest ?: throw BlockFailure("Unexpected text selection", "IllegalStateException")
        ctx.setOutput("text", Value.Text(request.text))
        if (request.readOnly || ctx.block.exit(Port.SET) == null) {
            request.reply.complete(null)
            return Port.OK
        }
        hub.holdReply(ctx.fiberUri, request)
        ctx.onFiberStop(REPLY_KEY) { hub.takeReply(ctx.fiberUri)?.reply?.complete(null) }
        return Port.SET
    }
}

/** Process text set: replaces the text a preceding Process text selection got. */
class ProcessTextSetBlock(private val hub: EntryHub) : BlockDefinition {
    override val typeId = "interface.process_text_set"
    override val displayName = "Process text set"
    override val description = "Replaces the selected text a preceding Process text selection of the same fiber got, " +
        "and completes it. The fiber proceeds immediately. Only needed on the SET path."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("text", "Replacement text", ParamType.TEXT, multiline = true, help = "Default keeps the original text."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val request = hub.takeReply(ctx.fiberUri)
            ?: throw BlockFailure("No text selection to replace in this fiber", "IllegalStateException")
        ctx.removeOnFiberStop(REPLY_KEY)
        val replacement = if (ctx.isParamSet("text") && ctx.param("text") != Value.Null) ctx.text("text").orEmpty() else request.text
        request.reply.complete(replacement)
        return Port.OK
    }
}

/** Assist request: awaits the user's assist gesture with FlowPilot as assistant app. */
class AssistRequestBlock(private val hub: EntryHub) : BlockDefinition {
    override val typeId = "interface.assist_request"
    override val displayName = "Assist request"
    override val description = "Waits until the user asked for assistance, e.g. a long press on Home, a diagonal swipe " +
        "from a bottom corner or a long press on Power, depending on the device. FlowPilot must be the default " +
        "digital assistant app. The outputs tell what the app in the foreground showed."
    override val category = BlockCategory.INTERFACE
    override val kind = BlockKind.ACTION
    override val notice = "Most outputs are only available if the assistant may \"Use text from screen\" (Android settings)."
    override val params = listOf(
        ParamSpec("title", "Title", ParamType.TEXT, help = "Shown when choosing the flow; default is the flow title."),
        ParamSpec("visibility", "Visibility", ParamType.CHOICE, Value.Text("private"),
            choices = listOf(Choice("private", "Private"), Choice("public", "Public")),
            help = "Public also offers it on the lock screen; default is Private."),
    )
    override val outputs = listOf(
        OutputSpec("package", "Context package", "Package of the app the request was made in."),
        OutputSpec("activityClass", "Context activity class"),
        OutputSpec("action", "Context action", "Action of the intent of the shown content."),
        OutputSpec("dataUri", "Context data URI"),
        OutputSpec("mimeType", "Context MIME type"),
        OutputSpec("categories", "Context categories", "Array of categories."),
        OutputSpec("extras", "Context extras", "Dictionary of the extras; entries that can't be converted are left out."),
        OutputSpec("webUrl", "Context web URL"),
    )

    override fun summary(block: Block) = block.paramText("title")?.let { "Assist $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val public = when (val id = ctx.text("visibility") ?: "private") {
            "private" -> false
            "public" -> true
            else -> invalidArgument("Visibility", "unknown visibility '$id'")
        }
        val assist = ctx.waitFor { hub.await(EntryKind.ASSIST, ctx.entryTitle(), ctx.flow.title, public) }
            as? AssistContext ?: throw BlockFailure("Unexpected assist request", "IllegalStateException")
        ctx.setOutput("package", Value.of(assist.packageName))
        ctx.setOutput("activityClass", Value.of(assist.activityClass))
        ctx.setOutput("action", Value.of(assist.action))
        ctx.setOutput("dataUri", Value.of(assist.dataUri))
        ctx.setOutput("mimeType", Value.of(assist.mimeType))
        ctx.setOutput("categories", Value.Arr(assist.categories.mapTo(ArrayList()) { Value.Text(it) }))
        ctx.setOutput("extras", assist.extras)
        ctx.setOutput("webUrl", Value.of(assist.webUri))
        return Port.OK
    }
}
