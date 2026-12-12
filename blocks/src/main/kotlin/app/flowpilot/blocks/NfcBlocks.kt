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
import app.flowpilot.model.Block
import app.flowpilot.model.Port

// Connectivity 0.32.0: NFC tags (RESEARCH §40).

/** NFC tag scanned: waits until the user scanned a tag. */
class NfcTagScannedBlock(private val nfc: NfcHub) : BlockDefinition {
    override val typeId = "connectivity.nfc_tag_scanned"
    override val displayName = "NFC tag scanned"
    override val description = "Waits until the user scanned an NFC tag. The fiber pauses until a tag was scanned. Write " +
        "tags with NFC tag write. Don't rely on the id of unwritten tags: some make up a new one at every scan, some " +
        "have none. Scanning may not work while the device is locked."
    override val category = BlockCategory.CONNECTIVITY
    override val kind = BlockKind.ACTION
    override val notice = "Tags of type Any may open Android's app choice when scanned while no fiber waits."
    override val params = listOf(
        ParamSpec("type", "Tag type", ParamType.CHOICE, Value.Text(NfcTagFilter.FLOWPILOT.id),
            choices = NfcTagFilter.entries.map { Choice(it.id, it.label) },
            help = "Type of tag to wait for: tags written by FlowPilot, or any tag; default is FlowPilot."),
    )
    override val outputs = listOf(
        OutputSpec("id", "Scanned tag ID", "ID of the scanned tag as hexadecimal text."),
        OutputSpec("content", "Scanned tag content", "Content of the tag: the written value, else the first text or URI."),
    )

    override fun summary(block: Block) =
        if (block.paramText("type") == NfcTagFilter.ANY.id) "Any NFC tag scanned" else displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val text = ctx.text("type")?.trim()?.ifEmpty { null }
        val filter = if (text == null) NfcTagFilter.FLOWPILOT else NfcTagFilter.byId(text) ?: invalidArgument("Tag type", "unknown '$text'")
        val tag = ctx.waitFor { nfc.await(filter == NfcTagFilter.ANY) }
        ctx.setOutput("id", Value.of(tag.id))
        ctx.setOutput("content", NfcContent.read(tag.records))
        return Port.OK
    }
}

/** NFC tag write?: lets the user write content to NFC tags. */
class NfcTagWriteBlock(ui: UiHosts) : DialogBlock(ui) {
    override val typeId = "connectivity.nfc_tag_write"
    override val displayName = "NFC tag write?"
    override val description = "Lets the user write content to NFC tags. The fiber pauses until the user has written one " +
        "or more tags and closed the dialog (YES), or cancelled it or the timeout expired (NO). With Text or URI the " +
        "content is converted to text; with FlowPilot any value can be written."
    override val category = BlockCategory.CONNECTIVITY
    override val params = listOf(
        ParamSpec("content", "Content", ParamType.TEXT, help = "Value written to the tags."),
        ParamSpec("ndefType", "NDEF type", ParamType.CHOICE, Value.Text(NdefContentType.FLOWPILOT.id),
            choices = NdefContentType.entries.map { Choice(it.id, it.label) },
            help = "Type of content written to the tags; default is FlowPilot."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("id", "Written tag ID", "ID of the last written tag as hexadecimal text."))

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext): DialogRequest {
        val text = ctx.text("ndefType")?.trim()?.ifEmpty { null }
        val type = if (text == null) NdefContentType.FLOWPILOT else NdefContentType.byId(text) ?: invalidArgument("NDEF type", "unknown '$text'")
        val content = ctx.param("content")
        if (type != NdefContentType.FLOWPILOT && content == Value.Null) invalidArgument("Content", "is required for $text records")
        return DialogRequest.NfcWrite(null, NfcContent.records(content, type), appRecord = type == NdefContentType.FLOWPILOT)
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val id = (result as? DialogResult.Text)?.text ?: return Port.NO
        ctx.setOutput("id", Value.of(id))
        return Port.YES
    }
}

/** The NFC tag blocks, for the registry. */
internal fun nfcBlocks(ui: UiHosts, nfc: NfcHub): List<BlockDefinition> = listOf(
    NfcTagScannedBlock(nfc),
    NfcTagWriteBlock(ui),
)
