package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.LogLevel
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port

private fun BlockContext.argText(id: String) = text(id)?.trim()?.ifEmpty { null }

private fun texts(values: List<String?>) = Value.Arr(values.mapTo(ArrayList()) { Value.of(it) })

private val SHARE_TITLE = ParamSpec("title", "Title", ParamType.TEXT,
    help = "Title shown when choosing the target flow; default is the flow's title.")

/** Content shared: waits for content another app shares with FlowPilot. */
class ContentSharedBlock(private val hub: ShareHub) : BlockDefinition {
    override val typeId = "content.content_shared"
    override val displayName = "Content shared"
    override val description = "Waits for content shared from another app, usually with its \"share\" button and " +
        "FlowPilot as target. Shared files are copied into FlowPilot, so the content URI stays readable; use Content " +
        "read to save it elsewhere. With Multiple the outputs are arrays of equal length."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val params = listOf(
        SHARE_TITLE,
        ParamSpec("mimeType", "Content MIME type", ParamType.TEXT, help = "MIME type of content to accept, e.g. image/*; default is any.", picker = ParamPicker.MIME_TYPE),
        ParamSpec("multiple", "Multiple", ParamType.BOOLEAN, Value.FALSE, help = "Accept several items at once; the outputs become arrays."),
    )
    override val outputs = listOf(
        OutputSpec("uri", "Content URI", "URI of the shared content, or an array if Multiple."),
        OutputSpec("mimeType", "Content MIME type", "Actual MIME type, or an array if Multiple."),
        OutputSpec("text", "Content text", "Shared text, or an array if Multiple."),
        OutputSpec("subject", "Content subject", "Subject of the shared text, or an array if Multiple."),
    )

    override fun summary(block: Block) = block.paramText("mimeType")?.let { "Content shared $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val multiple = ctx.param("multiple").truthy
        val items = ctx.waitFor { hub.awaitShare(ctx.argText("title") ?: ctx.flow.title, ctx.argText("mimeType"), multiple) }
        if (multiple) {
            ctx.setOutput("uri", texts(items.map { it.uri }))
            ctx.setOutput("mimeType", texts(items.map { it.mimeType }))
            ctx.setOutput("text", texts(items.map { it.text }))
            ctx.setOutput("subject", texts(items.map { it.subject }))
        } else {
            val item = items.first()
            ctx.setOutput("uri", Value.of(item.uri))
            ctx.setOutput("mimeType", Value.of(item.mimeType))
            ctx.setOutput("text", Value.of(item.text))
            ctx.setOutput("subject", Value.of(item.subject))
        }
        return Port.OK
    }
}

/** Content offer: waits until another app requests content from FlowPilot. */
class ContentOfferBlock(private val hub: ShareHub) : BlockDefinition {
    override val typeId = "content.content_offer"
    override val displayName = "Content offer"
    override val description = "Offers content to other apps: waits until an app requests content, usually with its " +
        "\"attach\" button and FlowPilot as source. The OK path should reach Content offer result, otherwise the " +
        "request stays open until the fiber stops or the user cancels it."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val params = listOf(
        SHARE_TITLE,
        ParamSpec("mimeType", "Content MIME type", ParamType.TEXT, help = "MIME type of the content on offer; default is any.", picker = ParamPicker.MIME_TYPE),
    )
    override val outputs = listOf(OutputSpec("mimeType", "Content MIME type", "MIME type the other app requested."))

    override fun summary(block: Block) = block.paramText("mimeType")?.let { "Content offer $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val owner = ctx.fiberUri
        val request = ctx.waitFor { hub.awaitRequest(ctx.argText("title") ?: ctx.flow.title, ctx.argText("mimeType"), owner) }
        ctx.onFiberStop(STOP_KEY) { hub.release(owner) }
        ctx.setOutput("mimeType", Value.of(request.mimeType))
        return Port.OK
    }

    companion object {
        const val STOP_KEY = "content_offer"
    }
}

/** Content offer result: gives content to the app whose request the preceding Content offer took. */
class ContentOfferResultBlock(private val hub: ShareHub, private val content: ContentHosts) : BlockDefinition {
    override val typeId = "content.content_offer_result"
    override val displayName = "Content offer result"
    override val description = "Gives content to the app that requested it from the preceding Content offer of the " +
        "same fiber. Files are handed out through FlowPilot with read access; for other URIs set the grant flags."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("uri", "Content URI", ParamType.TEXT, help = "URI or file to give; default cancels the request without content.", picker = ParamPicker.FILE),
        ParamSpec("mimeType", "Content MIME type", ParamType.TEXT, help = "Actual MIME type of the content; default is resolved from the URI.", picker = ParamPicker.MIME_TYPE),
        ParamSpec("flags", "Flags", ParamType.CHOICES,
            choices = listOf(
                Choice("read", "Grant read"), Choice("write", "Grant write"),
                Choice("persistable", "Grant persistable"), Choice("prefix", "Grant prefix"),
            ),
            help = "URI permissions granted to the requesting app."),
    )

    override fun summary(block: Block) = block.paramText("uri")?.let { "Offer $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val flags = ctx.choiceIds("flags").fold(0) { acc, id ->
            acc or when (id) {
                "read" -> ShareHub.GRANT_READ
                "write" -> ShareHub.GRANT_WRITE
                "persistable" -> ShareHub.GRANT_PERSISTABLE
                "prefix" -> ShareHub.GRANT_PREFIX
                else -> invalidArgument("Flags", "unknown '$id'")
            }
        }
        val raw = ctx.argText("uri")
        // a path (no scheme) is a file on the shared storage
        val uri = raw?.let { if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(it)) it else content.storage.resolve(it).path }
        val offered = uri?.let { OfferedContent(it, ctx.argText("mimeType"), flags) }
        ctx.removeOnFiberStop(ContentOfferBlock.STOP_KEY)
        if (!hub.respond(ctx.fiberUri, offered)) ctx.log("No content request to answer (cancelled, or no Content offer before)", LogLevel.WARNING)
        return Port.OK
    }
}

/** Keychain credentials pick: lets the user choose credentials (key and certificate) of the system keychain. */
class KeychainCredentialsPickBlock(ui: UiHosts) : DialogBlock(ui) {
    override val typeId = "content.keychain_alias_pick"
    override val displayName = "Keychain credentials pick?"
    override val description = "Lets the user choose credentials (private key and certificate) stored in the system " +
        "keychain. FlowPilot may then use them, but the key itself stays inaccessible. Credentials are managed in " +
        "Android's security settings."
    override val category = BlockCategory.CONTENT
    override val params = listOf(
        ParamSpec("keyTypes", "Key types", ParamType.CHOICES,
            choices = listOf(Choice("RSA", "RSA"), Choice("EC", "EC")), help = "Types of key to choose from; default is any."),
        ParamSpec("issuer", "Issuer", ParamType.TEXT,
            help = "Issuer of the certificate as X.500 distinguished name, e.g. CN=Example; default is any."),
        ParamSpec("alias", "Pre-selected alias", ParamType.TEXT, help = "Alias of credentials to pre-select; default is none."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("alias", "Alias", "Alias of the chosen credentials."))

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext) = DialogRequest.KeychainPick(
        null, ctx.choiceIds("keyTypes").toList(), ctx.argText("issuer")?.let { listOf(it) }.orEmpty(), ctx.argText("alias"),
    )

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val alias = (result as? DialogResult.Text)?.text ?: return Port.NO
        ctx.setOutput("alias", Value.of(alias))
        return Port.YES
    }
}

internal fun shareBlocks(ui: UiHosts, content: ContentHosts, hub: ShareHub): List<BlockDefinition> = listOf(
    ContentSharedBlock(hub),
    ContentOfferBlock(hub),
    ContentOfferResultBlock(hub, content),
    KeychainCredentialsPickBlock(ui),
)
