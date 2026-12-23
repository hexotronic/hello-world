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

// Telephony 0.34.0: Call screening and Call screening response (RESEARCH §42).

private const val SCREENING_NOTICE = "FlowPilot must be the call screening app (Android 10+); the privilege dialog asks for it."

/** Call screening: waits for an incoming call before it rings. */
class CallScreeningBlock(private val hosts: PhoneHosts, private val hub: ScreeningHub) : BlockDefinition {
    override val typeId = "telephony.call_screening"
    override val displayName = "Call screening"
    override val description = "Waits for an incoming call before the phone app shows it. The OK path should reach Call " +
        "screening response within 4 seconds, else the call is allowed. Android 10+."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.ACTION
    override val notice = SCREENING_NOTICE
    override val permissions = listOf(ScreeningPermissions.role)
    override val params = listOf(
        ParamSpec("number", "Phone number", ParamType.TEXT, help = "Only screen calls from this number; default is any.", picker = ParamPicker.PHONE),
        ParamSpec("verification", "Verification status", ParamType.CHOICE,
            choices = CallerVerification.entries.map { Choice(it.id, it.label) },
            help = "Only screen callers with this STIR/SHAKEN verification status; default is any."),
    )
    override val outputs = listOf(
        OutputSpec("number", "Caller phone number", "Number of the caller; empty if hidden."),
        OutputSpec("verification", "Caller verification status", "not_verified, passed or failed."),
    )

    override fun summary(block: Block) = block.paramText("number")?.let { "Screen calls from $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val number = ctx.text("number")?.trim()?.ifEmpty { null }
        val text = ctx.text("verification")?.trim()?.ifEmpty { null }
        val verification = text?.let { CallerVerification.byId(it) ?: invalidArgument("Verification status", "unknown '$it'") }
        val call = ctx.waitFor {
            hub.await { call ->
                (number == null || (call.number != null && hosts.phone.sameNumber(number, call.number))) &&
                    (verification == null || call.verification == verification)
            }
        }
        hub.hold(ctx.fiberUri, call)
        ctx.setOutput("number", Value.of(call.number.orEmpty()))
        ctx.setOutput("verification", Value.of(call.verification.id))
        return Port.OK
    }
}

/** Call screening response: allows, blocks or rejects the call of the preceding Call screening. */
class CallScreeningResponseBlock(private val hub: ScreeningHub) : BlockDefinition {
    override val typeId = "telephony.call_screening_response"
    override val displayName = "Call screening response"
    override val description = "Answers the call screened by a preceding Call screening block of the same fiber: allow it " +
        "(optionally without ringtone), block it (the caller isn't told) or reject it as if the user declined it. Android 10+."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.ACTION
    override val notice = SCREENING_NOTICE
    override val params = listOf(
        ParamSpec("action", "Action", ParamType.CHOICE, Value.Text(ScreeningAction.ALLOW.id),
            choices = ScreeningAction.entries.map { Choice(it.id, it.label) }, help = "What to do with the call; default is Allow."),
        ParamSpec("silence", "Silence", ParamType.BOOLEAN, Value.FALSE, help = "Silence the ringtone of an allowed call."),
    )

    override fun summary(block: Block) =
        block.paramText("action")?.let { id -> ScreeningAction.byId(id)?.let { "${it.label} call" } } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val text = ctx.text("action")?.trim()?.ifEmpty { null } ?: ScreeningAction.ALLOW.id
        val action = ScreeningAction.byId(text) ?: invalidArgument("Action", "unknown '$text'")
        val answered = hub.respond(ctx.fiberUri, ScreeningResponse(action, ctx.param("silence").truthy))
        if (!answered) ctx.log("No screened call to answer (too late, or no Call screening before)", LogLevel.WARNING)
        return Port.OK
    }
}

internal fun screeningBlocks(hosts: PhoneHosts, hub: ScreeningHub): List<BlockDefinition> = listOf(
    CallScreeningBlock(hosts, hub),
    CallScreeningResponseBlock(hub),
)
