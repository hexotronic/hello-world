package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/** SMS send: sends an SMS without user interaction (counted by the safety limit). */
class SmsSendBlock(private val hosts: PhoneHosts) : BlockDefinition {
    private val immediately = ProceedMode("immediately", "Immediately", "Proceed at once, before the SMS is sent.")
    private val whenSent = ProceedMode("when_sent", "When sent", "Pause until the SMS was sent to the carrier.")
    private val whenDelivered = ProceedMode("when_delivered", "When delivered",
        "Pause until the SMS was delivered to the recipient (if the carrier reports it).")

    override val typeId = "messaging.sms_send"
    override val displayName = "SMS send"
    override val description = "Sends an SMS without user interaction. A message longer than 160 characters is " +
        "split into several SMS; Multipart limit truncates the message to that many parts. The number of SMS is " +
        "limited, see Settings → Safety. If an SMS isn't delivered, try the number with a + country code."
    override val category = BlockCategory.MESSAGING
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(immediately, whenSent, whenDelivered)
    override val permissions = listOf(PhonePermissions.sendSms)
    override val params = listOf(
        PHONE_NUMBER.copy(help = "Phone number the SMS should be delivered to."),
        subscriptionParam("Id of the subscription (SIM) used to send; default is the default SMS subscription."),
        ParamSpec("message", "Message", ParamType.TEXT, multiline = true, help = "Message text."),
        ParamSpec("multipartLimit", "Multipart limit", ParamType.NUMBER, Value.of(1),
            help = "Maximum number of parts sent when the message is split; default is 1."),
    )
    override val outputs = listOf(OutputSpec("multipartCount", "Number of parts"))

    override fun summary(block: Block) = block.paramText("phoneNumber")?.let { "SMS $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val number = ctx.text("phoneNumber")?.trim()
        if (number.isNullOrEmpty()) invalidArgument("Phone number", "is required")
        val message = ctx.text("message").orEmpty()
        val limit = ctx.number("multipartLimit", "Multipart limit")?.toInt() ?: 1
        if (limit < 1) invalidArgument("Multipart limit", "must be at least 1")
        val messaging = hosts.messaging
        val parts = messaging.divide(message).take(limit).ifEmpty { listOf("") }
        if (!hosts.limits.tryAcquire(LimitKind.SMS, parts.size)) {
            throw BlockFailure("SMS sent limit reached, see Settings → Safety", "LimitExceeded")
        }
        val subscription = ctx.subscriptionId()
        val wait = when (ctx.proceed) {
            whenSent.id -> SmsWait.SENT
            whenDelivered.id -> SmsWait.DELIVERED
            else -> SmsWait.NONE
        }
        if (wait == SmsWait.NONE) {
            messaging.sendSms(number, subscription, parts, wait)
        } else {
            ctx.waitFor { messaging.sendSms(number, subscription, parts, wait) }
        }
        ctx.setOutput("multipartCount", Value.of(parts.size))
        return Port.OK
    }
}

/** Base of SMS received and SMS sent: waits for a message matching number and SIM. */
abstract class SmsAwaitBlock(protected val hosts: PhoneHosts) : BlockDefinition {
    override val category = BlockCategory.MESSAGING
    override val kind = BlockKind.ACTION

    abstract fun messages(): Flow<SmsMessage>

    override fun summary(block: Block) = block.paramText("phoneNumber")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val number = ctx.text("phoneNumber")?.takeIf { it.isNotBlank() }
        val subscription = ctx.subscriptionId()
        val phone = hosts.phone
        val message = ctx.waitFor {
            messages().first { sms ->
                (subscription == null || sms.subscriptionId == null || sms.subscriptionId == subscription) &&
                    (number == null || sms.number == number || phone.sameNumber(sms.number, number))
            }
        }
        ctx.setOutput("number", Value.of(message.number))
        ctx.setOutput("subscriptionId", message.subscriptionId?.let { Value.of(it) } ?: Value.Null)
        ctx.setOutput("message", Value.of(message.text))
        ctx.setOutput("timestamp", message.sentMillis?.let { Value.of(it / 1000.0) } ?: Value.Null)
        return Port.OK
    }
}

/** SMS received: awaits an incoming SMS. */
class SmsReceivedBlock(hosts: PhoneHosts) : SmsAwaitBlock(hosts) {
    override val typeId = "messaging.sms_received"
    override val displayName = "SMS received"
    override val description = "Awaits an incoming SMS. Works for SMS only, not MMS, RCS or chat messages. Some " +
        "messaging apps keep incoming SMS from other apps."
    override val permissions = listOf(PhonePermissions.receiveSms)
    override val params = listOf(
        PHONE_NUMBER.copy(help = "Only proceed when this phone number or sender name sent the message; default is any."),
        subscriptionParam("Id of the subscription (SIM) the message must come through; default is any. Not officially supported by Android."),
    )
    override val outputs = listOf(
        OutputSpec("number", "Phone number"),
        OutputSpec("subscriptionId", "Used subscription id"),
        OutputSpec("message", "Message"),
        OutputSpec("timestamp", "Timestamp sent"),
    )

    override fun messages() = hosts.messaging.received()
}

/** SMS sent: awaits an SMS sent by any app. */
class SmsSentBlock(hosts: PhoneHosts) : SmsAwaitBlock(hosts) {
    override val typeId = "messaging.sms_sent"
    override val displayName = "SMS sent"
    override val description = "Awaits an outgoing SMS, sent by any app. The timestamp may be missing or inexact."
    override val permissions = listOf(PhonePermissions.readSms)
    override val params = listOf(
        PHONE_NUMBER.copy(help = "Only proceed when the message is sent to this phone number; default is any."),
        subscriptionParam("Id of the subscription (SIM) used to send; default is any."),
    )
    override val outputs = listOf(
        OutputSpec("number", "Phone number"),
        OutputSpec("subscriptionId", "Used subscription id"),
        OutputSpec("message", "Message"),
        OutputSpec("timestamp", "Timestamp sent"),
    )

    override fun messages() = hosts.messaging.sent()
}

private val PACKAGE = ParamSpec("package", "Package", ParamType.TEXT, picker = ParamPicker.PACKAGE)

/** Compose SMS: opens the messaging app with an SMS; the user sends it. */
class ComposeSmsBlock(private val hosts: PhoneHosts) : BlockDefinition {
    override val typeId = "messaging.compose_sms"
    override val displayName = "Compose SMS"
    override val description = "Composes an SMS in the messaging app; the user has to send it. From the background " +
        "this needs the \"appear on top\" privilege."
    override val category = BlockCategory.MESSAGING
    override val kind = BlockKind.ACTION
    override val params = listOf(
        PHONE_NUMBER.copy(help = "Phone number the SMS should be delivered to."),
        ParamSpec("message", "Message", ParamType.TEXT, multiline = true, help = "Message text."),
        PACKAGE.copy(help = "Package name of the messaging app to use; default is the default messaging app."),
    )

    override fun summary(block: Block) = block.paramText("phoneNumber")?.let { "Compose SMS $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        hosts.messaging.composeSms(ctx.text("phoneNumber")?.trim(), ctx.text("message"), ctx.text("package"))
        return Port.OK
    }
}

/** Compose e-mail: opens the e-mail app with a message; the user sends it. */
class ComposeEmailBlock(private val hosts: PhoneHosts) : BlockDefinition {
    override val typeId = "messaging.compose_email"
    override val displayName = "Compose e-mail"
    override val description = "Composes a message in the e-mail app; the user has to send it. To, CC and BCC may be " +
        "one address, a comma separated list or an array. From the background this needs the \"appear on top\" privilege."
    override val category = BlockCategory.MESSAGING
    override val kind = BlockKind.ACTION
    override val params = listOf(
        ParamSpec("to", "To", ParamType.TEXT, help = "E-mail address(es) the message should be delivered to.", picker = ParamPicker.EMAIL),
        ParamSpec("cc", "CC", ParamType.TEXT, help = "E-mail address(es) that get a carbon copy.", picker = ParamPicker.EMAIL),
        ParamSpec("bcc", "BCC", ParamType.TEXT, help = "E-mail address(es) that get a blind carbon copy.", picker = ParamPicker.EMAIL),
        ParamSpec("subject", "Subject", ParamType.TEXT, help = "Message subject."),
        ParamSpec("message", "Message", ParamType.TEXT, multiline = true, help = "Message body."),
        PACKAGE.copy(help = "Package name of the e-mail app to use; default is the user's choice."),
    )

    override fun summary(block: Block) = block.paramText("to")?.let { "Compose e-mail $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        hosts.messaging.composeEmail(
            to = ctx.addresses("to"),
            cc = ctx.addresses("cc"),
            bcc = ctx.addresses("bcc"),
            subject = ctx.text("subject"),
            body = ctx.text("message"),
            packageName = ctx.text("package"),
        )
        return Port.OK
    }
}

/** Addresses of a To/CC/BCC argument: an array, or text with comma separated addresses. */
internal fun BlockContext.addresses(id: String): List<String> {
    val raw = when (val value = param(id)) {
        Value.Null -> return emptyList()
        is Value.Arr -> value.items.map { it.toText() }
        else -> value.toText().split(',')
    }
    return raw.map { it.trim() }.filter { it.isNotEmpty() }
}
