package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLConnection
import java.util.UUID

private fun BlockContext.argText(id: String) = text(id)?.trim()?.ifEmpty { null }

private val ATTACHMENT = ParamSpec("attachment", "Attachment", ParamType.TEXT, help = "Path to an image or video file to attach.", picker = ParamPicker.FILE)

/** The attachment file and its MIME type, or null without one. */
private fun BlockContext.attachment(content: ContentHosts): Pair<File, String>? {
    val path = argText("attachment") ?: return null
    content.storage.checkAccess()
    val file = content.storage.resolve(path)
    if (!file.isFile) throw BlockFailure("No such file: $file", "FileNotFoundException")
    return file to (URLConnection.guessContentTypeFromName(file.name) ?: "application/octet-stream")
}

/** MMS send: sends an MMS without user interaction (counted by the SMS safety limit). */
class MmsSendBlock(private val phone: PhoneHosts, private val content: ContentHosts) : BlockDefinition {
    override val typeId = "messaging.mms_send"
    override val displayName = "MMS send"
    override val description = "Sends an MMS without user interaction. The fiber pauses until it has been sent. If it " +
        "isn't delivered although no error is reported, check the APN in the system settings, or try the number with a " +
        "+ country code. MMS count towards the SMS limit, see Settings → Safety."
    override val category = BlockCategory.MESSAGING
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PhonePermissions.sendSms)
    override val params = listOf(
        PHONE_NUMBER.copy(help = "Phone number, or e-mail address if the carrier supports it, the MMS is delivered to."),
        subscriptionParam("Id of the subscription (SIM) used to send; default is the default SMS subscription."),
        ParamSpec("subject", "Subject", ParamType.TEXT, help = "Message subject."),
        ParamSpec("message", "Message", ParamType.TEXT, multiline = true, help = "Message text."),
        ATTACHMENT,
        ParamSpec("hidden", "Hidden", ParamType.BOOLEAN, Value.FALSE,
            help = "Deprecated, without effect: MMS sent by FlowPilot never appear in the messaging app."),
    )

    override fun summary(block: Block) = block.paramText("phoneNumber")?.let { "MMS $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val number = ctx.argText("phoneNumber") ?: invalidArgument("Phone number", "is required")
        val message = ctx.text("message").orEmpty()
        val attachment = ctx.attachment(content)
        if (message.isEmpty() && attachment == null) invalidArgument("Message", "an MMS needs a message or an attachment")
        if (!phone.limits.tryAcquire(LimitKind.SMS, 1)) throw BlockFailure("SMS sent limit reached, see Settings → Safety", "LimitExceeded")
        val subscription = ctx.subscriptionId()
        ctx.waitFor {
            val pdu = withContext(content.io) {
                val parts = buildList {
                    if (message.isNotEmpty()) add(MmsPart("text/plain", "text.txt", message.toByteArray(Charsets.UTF_8), utf8Text = true))
                    attachment?.let { (file, type) -> add(MmsPart(type, file.name, file.readBytes())) }
                }
                try {
                    MmsPdu.sendRequest("T" + UUID.randomUUID().toString().replace("-", "").take(12), listOf(number), ctx.text("subject"), parts)
                } catch (e: IllegalArgumentException) {
                    invalidArgument("Phone number", e.message ?: "invalid")
                }
            }
            phone.messaging.sendMms(pdu, subscription)
        }
        return Port.OK
    }
}

/** Compose MMS: opens the messaging app with an MMS; the user sends it. */
class ComposeMmsBlock(private val phone: PhoneHosts, private val content: ContentHosts) : BlockDefinition {
    override val typeId = "messaging.compose_mms"
    override val displayName = "Compose MMS"
    override val description = "Composes an MMS in the messaging app; the user has to send it. From the background " +
        "this needs the \"appear on top\" privilege."
    override val category = BlockCategory.MESSAGING
    override val kind = BlockKind.ACTION
    override val params = listOf(
        PHONE_NUMBER.copy(help = "Phone number the MMS should be delivered to."),
        ParamSpec("subject", "Subject", ParamType.TEXT, help = "Message subject."),
        ParamSpec("message", "Message", ParamType.TEXT, multiline = true, help = "Message body."),
        ATTACHMENT,
        ParamSpec("package", "Package", ParamType.TEXT, picker = ParamPicker.PACKAGE,
            help = "Package name of the messaging app to use; default is the default messaging app."),
    )

    override fun summary(block: Block) = block.paramText("phoneNumber")?.let { "Compose MMS $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val attachment = ctx.attachment(content)
        phone.messaging.composeMms(
            ctx.argText("phoneNumber"), ctx.text("subject"), ctx.text("message"), attachment?.first, attachment?.second, ctx.argText("package"),
        )
        return Port.OK
    }
}

internal fun mmsBlocks(phone: PhoneHosts, content: ContentHosts): List<BlockDefinition> = listOf(
    MmsSendBlock(phone, content),
    ComposeMmsBlock(phone, content),
)
