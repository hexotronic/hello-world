package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLConnection
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

private fun BlockContext.argText(id: String) = text(id)?.trim()?.ifEmpty { null }

private const val PRIVACY = "Never write a username or password into a flow; only use credentials the running flow " +
    "obtains at run time, e.g. from Dialog input?."

/** Account generic add: adds or replaces a generic credentials account. */
class AccountGenericAddBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "content.account_generic_add"
    override val displayName = "Account generic add"
    override val description = "Adds a generic credentials account, or replaces the username and password of an " +
        "existing one. Blocks such as E-mail send log in with it by its name; flows can't read the password back."
    override val category = BlockCategory.CONTENT
    override val kind = BlockKind.ACTION
    override val notice = PRIVACY
    override val params = listOf(
        ParamSpec("name", "Account name", ParamType.TEXT, help = "Name of a new account, or of an existing one to update."),
        ParamSpec("username", "Username", ParamType.TEXT, help = "Account username."),
        ParamSpec("password", "Password", ParamType.TEXT, help = "Account password."),
    )

    override fun summary(block: Block) = block.paramText("name")?.let { "Add account $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val name = ctx.argText("name") ?: invalidArgument("Account name", "required")
        hosts.credentials.put(name, ctx.text("username").orEmpty(), ctx.text("password").orEmpty())
        return Port.OK
    }
}

/** E-mail send: sends an e-mail through an SMTP server without user interaction. */
class EmailSendBlock(private val hosts: ContentHosts) : BlockDefinition {
    override val typeId = "messaging.email_send"
    override val displayName = "E-mail send"
    override val description = "Sends an e-mail through an SMTP server without user interaction. The fiber pauses " +
        "until it has been sent. To, CC and BCC may hold one address, a comma separated list or an array."
    override val category = BlockCategory.MESSAGING
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("host", "Host or IP address", ParamType.TEXT, help = "Hostname or IP address of the SMTP server."),
        ParamSpec("port", "Port", ParamType.NUMBER, help = "Remote port; default is 25, or 465 for SSL/TLS."),
        ParamSpec("account", "Log in account", ParamType.TEXT,
            help = "Name of a generic credentials account (Account generic add) to log in with; default is no log in.", picker = ParamPicker.ACCOUNT),
        ParamSpec("security", "Connection security", ParamType.CHOICE, Value.Text(MailSecurity.STARTTLS_OPTIONAL.id),
            choices = MailSecurity.entries.map { Choice(it.id, it.label, it.help) },
            help = "Security used or required for the connection; default is STARTTLS if available."),
        ParamSpec("insecure", "Certificate", ParamType.BOOLEAN, Value.FALSE,
            help = "Trust insecure, e.g. self-signed, certificates."),
        ParamSpec("from", "From", ParamType.TEXT, help = "E-mail address of the sender; default is the account username."),
        ParamSpec("to", "To", ParamType.TEXT, help = "E-mail addresses the message is delivered to.", picker = ParamPicker.EMAIL),
        ParamSpec("cc", "CC", ParamType.TEXT, help = "E-mail addresses that get a carbon copy.", picker = ParamPicker.EMAIL),
        ParamSpec("bcc", "BCC", ParamType.TEXT, help = "E-mail addresses that get a blind carbon copy.", picker = ParamPicker.EMAIL),
        ParamSpec("subject", "Subject", ParamType.TEXT, help = "Subject of the message."),
        ParamSpec("message", "Message", ParamType.TEXT, multiline = true, help = "Message body."),
        ParamSpec("attachments", "Attachments", ParamType.TEXT, help = "Path to a file, or an array of paths, to attach.", picker = ParamPicker.FILE),
    )

    override fun summary(block: Block) = block.paramText("to")?.let { "E-mail $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val host = ctx.argText("host") ?: invalidArgument("Host or IP address", "required")
        val text = ctx.argText("security") ?: MailSecurity.STARTTLS_OPTIONAL.id
        val security = MailSecurity.byId(text) ?: invalidArgument("Connection security", "unknown '$text'")
        val port = ctx.number("port", "Port")?.let {
            if (it < 1 || it > 65535 || it != Math.floor(it)) invalidArgument("Port", "must be 1–65535")
            it.toInt()
        } ?: if (security == MailSecurity.TLS) 465 else 25
        val credentials = ctx.argText("account")?.let { name ->
            hosts.credentials.get(name) ?: throw BlockFailure("No generic credentials account '$name'", "IllegalArgumentException")
        }
        val from = ctx.argText("from") ?: credentials?.username?.ifBlank { null } ?: invalidArgument("From", "required without a log in account")
        val message = MailMessage(
            from = from,
            to = ctx.addresses("to"),
            cc = ctx.addresses("cc"),
            bcc = ctx.addresses("bcc"),
            subject = ctx.text("subject"),
            body = ctx.text("message"),
        )
        if (message.to.isEmpty() && message.cc.isEmpty() && message.bcc.isEmpty()) invalidArgument("To", "no recipient")
        val files = attachmentPaths(ctx).map { path ->
            hosts.storage.checkAccess()
            hosts.storage.resolve(path).also { if (!it.isFile) throw BlockFailure("No such file: $it", "FileNotFoundException") }
        }
        val attachments = files.map { file ->
            MailAttachment(file.name, URLConnection.guessContentTypeFromName(file.name) ?: "application/octet-stream") { file.inputStream() }
        }
        val date = Instant.ofEpochMilli(ctx.currentTimeMillis()).atZone(ZoneId.systemDefault())
        val domain = MimeWriter.bareAddress(from).substringAfter('@', "flowpilot").ifBlank { "flowpilot" }
        val id = UUID.randomUUID().toString()
        val client = SmtpClient(SmtpServer(host, port, security, ctx.param("insecure").truthy, credentials))
        ctx.waitFor {
            coroutineScope {
                // closing the socket ends a blocking read when the fiber stops
                val watcher = launch {
                    try {
                        awaitCancellation()
                    } finally {
                        client.close()
                    }
                }
                try {
                    withContext(hosts.io) {
                        client.send(message) { line -> MimeWriter.write(message, attachments, date, "$id@$domain", "fp-$id", line) }
                    }
                } finally {
                    watcher.cancel()
                }
            }
        }
        return Port.OK
    }

    private fun attachmentPaths(ctx: BlockContext): List<String> = when (val value = ctx.param("attachments")) {
        Value.Null -> emptyList()
        is Value.Arr -> value.items.map { it.toText() }
        else -> listOf(value.toText())
    }.map { it.trim() }.filter { it.isNotEmpty() }
}

internal fun mailBlocks(content: ContentHosts): List<BlockDefinition> = listOf(
    AccountGenericAddBlock(content),
    EmailSendBlock(content),
)
