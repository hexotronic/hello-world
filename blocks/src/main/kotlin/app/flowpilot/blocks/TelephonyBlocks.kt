package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamPicker
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.PermissionSpec
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull

/** Android permission names used by the telephony and messaging blocks. */
object PhonePermissions {
    const val CALL_PHONE = "android.permission.CALL_PHONE"
    const val READ_PHONE_STATE = "android.permission.READ_PHONE_STATE"
    const val READ_CALL_LOG = "android.permission.READ_CALL_LOG"
    const val ANSWER_PHONE_CALLS = "android.permission.ANSWER_PHONE_CALLS"
    const val SEND_SMS = "android.permission.SEND_SMS"
    const val RECEIVE_SMS = "android.permission.RECEIVE_SMS"
    const val READ_SMS = "android.permission.READ_SMS"

    internal val callPhone = PermissionSpec(CALL_PHONE, "make phone calls")
    internal val phoneState = PermissionSpec(READ_PHONE_STATE, "read phone status and identity")
    internal val callLog = PermissionSpec(READ_CALL_LOG, "read call log")
    internal val answerCalls = PermissionSpec(ANSWER_PHONE_CALLS, "answer phone calls")
    internal val sendSms = PermissionSpec(SEND_SMS, "send and view SMS messages")
    internal val receiveSms = PermissionSpec(RECEIVE_SMS, "send and view SMS messages")
    internal val readSms = PermissionSpec(READ_SMS, "send and view SMS messages")
}

internal fun subscriptionParam(help: String) = ParamSpec("subscriptionId", "Subscription id", ParamType.NUMBER, help = help)

internal val SIM_SLOT = ParamSpec("simSlot", "SIM slot", ParamType.NUMBER,
    help = "Slot of the SIM card (0 = first) used instead of a subscription id; default is the slot of the default subscription.")

internal val PHONE_NUMBER = ParamSpec("phoneNumber", "Phone number", ParamType.TEXT, picker = ParamPicker.PHONE)

/** Subscription id argument as Int, or null if unset. */
internal fun BlockContext.subscriptionId(): Int? = number("subscriptionId", "Subscription id")?.toInt()

/** Subscription id from the id argument, else from the (deprecated) SIM slot argument. */
internal fun BlockContext.subscriptionOrSlot(phone: PhoneHost): Int? {
    subscriptionId()?.let { return it }
    val slot = number("simSlot", "SIM slot")?.toInt() ?: return null
    return phone.subscriptions().firstOrNull { it.slot == slot }?.subscriptionId
        ?: throw BlockFailure("No SIM card in slot $slot", "IllegalArgumentException")
}

/**
 * Follows the call state changes of one incoming or outgoing call, as Call incoming and Call
 * outgoing need it: a call is only seen if its first state change happens while waiting.
 */
class CallTracker(
    private var previous: CallState,
    private val phone: PhoneHost,
    private val wantedNumber: String?,
    private val wantedSubscription: Int?,
) {
    enum class Step { RINGING, ANSWERED, MISSED, INCOMING_HUNG_UP, DIALING, OUTGOING_HUNG_UP }

    private var incoming = false
    private var outgoing = false
    private var answered = false
    var number: String? = null
        private set
    var subscriptionId: Int? = null
        private set

    /** The steps this event completes (usually one, a missed call is also hung up). */
    fun onEvent(event: CallEvent): List<Step> {
        val from = previous
        if (event.state == from) return emptyList()
        previous = event.state
        return when (event.state) {
            CallState.RINGING -> if (from == CallState.IDLE && matches(event)) {
                incoming = true
                answered = false
                remember(event)
                listOf(Step.RINGING)
            } else {
                emptyList()
            }
            CallState.OFFHOOK -> when {
                from == CallState.RINGING && incoming -> {
                    answered = true
                    listOf(Step.ANSWERED)
                }
                from == CallState.IDLE && matches(event) -> {
                    outgoing = true
                    remember(event)
                    listOf(Step.DIALING)
                }
                else -> emptyList()
            }
            CallState.IDLE -> {
                val steps = when {
                    incoming && !answered -> listOf(Step.MISSED, Step.INCOMING_HUNG_UP)
                    incoming -> listOf(Step.INCOMING_HUNG_UP)
                    outgoing -> listOf(Step.OUTGOING_HUNG_UP)
                    else -> emptyList()
                }
                incoming = false
                outgoing = false
                steps
            }
        }
    }

    private fun matches(event: CallEvent): Boolean {
        if (wantedSubscription != null && event.subscriptionId != null && event.subscriptionId != wantedSubscription) return false
        if (wantedNumber == null) return true
        val number = event.number ?: return false
        return phone.sameNumber(number, wantedNumber)
    }

    private fun remember(event: CallEvent) {
        number = event.number
        subscriptionId = event.subscriptionId
    }
}

/** Base of Call incoming and Call outgoing: waits for a step of a call, then assigns its number. */
abstract class CallAwaitBlock(protected val hosts: PhoneHosts) : BlockDefinition {
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PhonePermissions.phoneState, PhonePermissions.callLog)

    /** Which tracker step completes each proceed option. */
    abstract val stepFor: Map<String, CallTracker.Step>

    override fun summary(block: Block) = block.paramText("phoneNumber")?.let { "$displayName $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val step = stepFor[ctx.proceed] ?: stepFor.values.first()
        val number = ctx.text("phoneNumber")?.takeIf { it.isNotBlank() }
        val subscription = ctx.subscriptionId()
        val phone = hosts.phone
        val tracker = ctx.waitFor {
            val tracker = CallTracker(phone.callState(null), phone, number, subscription)
            phone.callEvents().mapNotNull { event -> tracker.takeIf { step in tracker.onEvent(event) } }.first()
        }
        ctx.setOutput("number", Value.of(tracker.number))
        ctx.setOutput("subscriptionId", tracker.subscriptionId?.let { Value.of(it) } ?: Value.Null)
        return Port.OK
    }
}

/** Call incoming: awaits an incoming call (ringing, answered, missed or hung up). */
class CallIncomingBlock(hosts: PhoneHosts) : CallAwaitBlock(hosts) {
    override val typeId = "telephony.call_incoming"
    override val displayName = "Call incoming"
    override val description = "Awaits an incoming call. The fiber pauses until a call reached the state of the " +
        "proceed option. Doesn't work when started during a call, since it has to see each state change; use Call " +
        "state then. The caller's number needs the \"read call log\" privilege."
    override val proceedModes = listOf(
        ProceedMode("when_ringing", "When ringing", "The incoming call has begun to ring."),
        ProceedMode("when_answered", "When answered", "The incoming call was answered."),
        ProceedMode("when_missed", "When missed", "The incoming call stopped ringing without being answered."),
        ProceedMode("when_hung_up", "When hung up", "The incoming call ended, answered or missed."),
    )
    override val stepFor = mapOf(
        "when_ringing" to CallTracker.Step.RINGING,
        "when_answered" to CallTracker.Step.ANSWERED,
        "when_missed" to CallTracker.Step.MISSED,
        "when_hung_up" to CallTracker.Step.INCOMING_HUNG_UP,
    )
    override val params = listOf(
        PHONE_NUMBER.copy(help = "Only proceed when this phone number is calling; default is any."),
        subscriptionParam("Id of the subscription (SIM) the call must come through; default is any."),
    )
    override val outputs = listOf(
        OutputSpec("number", "Caller phone number"),
        OutputSpec("subscriptionId", "Used subscription id"),
    )
}

/** Call outgoing: awaits an outgoing call (dialing or hung up). */
class CallOutgoingBlock(hosts: PhoneHosts) : CallAwaitBlock(hosts) {
    override val typeId = "telephony.call_outgoing"
    override val displayName = "Call outgoing"
    override val description = "Awaits an outgoing call. The fiber pauses until a call reached the state of the " +
        "proceed option. Android doesn't tell when an outgoing call is answered. Doesn't work when started during a call."
    override val proceedModes = listOf(
        ProceedMode("when_dialing", "When dialing", "The outgoing call has begun to dial."),
        ProceedMode("when_hung_up", "When hung up", "The outgoing call ended, answered or not."),
    )
    override val stepFor = mapOf(
        "when_dialing" to CallTracker.Step.DIALING,
        "when_hung_up" to CallTracker.Step.OUTGOING_HUNG_UP,
    )
    override val params = listOf(
        PHONE_NUMBER.copy(help = "Only proceed when this phone number is called; default is any."),
        subscriptionParam("Id of the subscription (SIM) the call must use; default is any."),
    )
    override val outputs = listOf(
        OutputSpec("number", "Called phone number"),
        OutputSpec("subscriptionId", "Used subscription id"),
    )
}

/** Call state: checks (or awaits a change of) the call state. */
class CallStateBlock(private val hosts: PhoneHosts) : BlockDefinition {
    private val whenChanged = ProceedMode("when_changed", "When changed", "Pause until a call got to or left the state.")

    override val typeId = "telephony.call_state"
    override val displayName = "Call state"
    override val description = "Checks the phone call state: YES if a call is in the state. To await incoming or " +
        "outgoing calls use Call incoming or Call outgoing."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenChanged)
    override val permissions = listOf(PhonePermissions.phoneState)
    override val params = listOf(
        ParamSpec("state", "State", ParamType.CHOICE, Value.Text(CallState.IDLE.id),
            choices = CallState.entries.map { Choice(it.id, it.label) },
            help = "Call state to check for; default is Idle. Off-hook means a call is dialing or active."),
        subscriptionParam("Id of the subscription (SIM) to check; default is the default call subscription."),
    )

    override fun summary(block: Block) = block.paramText("state")?.let { id ->
        CallState.entries.firstOrNull { it.id == id }?.let { "Call ${it.label.lowercase()}?" }
    } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.text("state") ?: CallState.IDLE.id
        val wanted = CallState.entries.firstOrNull { it.id == id } ?: invalidArgument("State", "unknown call state '$id'")
        val subscription = ctx.subscriptionId()
        val phone = hosts.phone
        val inState = if (ctx.proceed == whenChanged.id) {
            ctx.waitFor {
                val initial = phone.callState(subscription) == wanted
                phone.callEvents()
                    .mapNotNull { event ->
                        if (subscription != null && event.subscriptionId != null && event.subscriptionId != subscription) {
                            null
                        } else {
                            (event.state == wanted).takeIf { it != initial }
                        }
                    }
                    .first()
            }
        } else {
            phone.callState(subscription) == wanted
        }
        return if (inState) Port.YES else Port.NO
    }
}

/** Call number: calls a phone number without user interaction (counted by the safety limit). */
class CallNumberBlock(private val hosts: PhoneHosts) : BlockDefinition {
    override val typeId = "telephony.call_number"
    override val displayName = "Call number"
    override val description = "Calls a phone number without user interaction; the fiber proceeds at once. Can't " +
        "call emergency numbers. The number of calls is limited, see Settings → Safety. Since Android 14 MMI codes " +
        "such as call forwarding may only be entered, not executed."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PhonePermissions.callPhone, PhonePermissions.phoneState)
    override val params = listOf(
        PHONE_NUMBER.copy(help = "Phone number to call."),
        subscriptionParam("Id of the subscription (SIM) used for the call; default is the default call subscription."),
        SIM_SLOT,
    )

    override fun summary(block: Block) = block.paramText("phoneNumber")?.let { "Call $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val number = ctx.text("phoneNumber")?.trim()
        if (number.isNullOrEmpty()) invalidArgument("Phone number", "is required")
        val phone = hosts.phone
        if (phone.isEmergencyNumber(number)) throw BlockFailure("Emergency numbers can't be called by a flow", "SecurityException")
        val subscription = ctx.subscriptionOrSlot(phone)
        if (!hosts.limits.tryAcquire(LimitKind.CALL, 1)) {
            throw BlockFailure("Outgoing call limit reached, see Settings → Safety", "LimitExceeded")
        }
        phone.placeCall(number, subscription)
        return Port.OK
    }
}

/** Dial number: enters a phone number in the phone app without calling. */
class DialNumberBlock(private val hosts: PhoneHosts) : BlockDefinition {
    override val typeId = "telephony.dial_number"
    override val displayName = "Dial number"
    override val description = "Enters a phone number into the phone app without starting the call. From the " +
        "background this needs the \"appear on top\" privilege."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.ACTION
    override val params = listOf(
        PHONE_NUMBER.copy(help = "Phone number to enter."),
        subscriptionParam("Id of the subscription (SIM) to use; default is the default call subscription."),
        SIM_SLOT,
    )

    override fun summary(block: Block) = block.paramText("phoneNumber")?.let { "Dial $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val number = ctx.text("phoneNumber")?.trim().orEmpty()
        hosts.phone.dial(number, ctx.subscriptionOrSlot(hosts.phone))
        return Port.OK
    }
}

/** Call end: ends the ongoing call or rejects the ringing one. */
class CallEndBlock(private val hosts: PhoneHosts) : BlockDefinition {
    override val typeId = "telephony.call_end"
    override val displayName = "Call end"
    override val description = "Ends an ongoing call or rejects a ringing call. If it doesn't work right after Call " +
        "incoming, insert a short Delay first. Not officially supported by Android, may not work on every device."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PhonePermissions.answerCalls)

    override suspend fun execute(ctx: BlockContext): Port {
        if (!hosts.phone.endCall()) ctx.log("No call to end")
        return Port.OK
    }
}

/** Call answer: answers the ringing call. */
class CallAnswerBlock(private val hosts: PhoneHosts) : BlockDefinition {
    override val typeId = "telephony.call_answer"
    override val displayName = "Call answer"
    override val description = "Answers a ringing incoming call. If it doesn't work right after Call incoming, insert " +
        "a short Delay first. May not work on every device."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PhonePermissions.answerCalls)

    override suspend fun execute(ctx: BlockContext): Port {
        hosts.phone.answerCall()
        return Port.OK
    }
}

/** USSD request: sends a USSD code to the operator and awaits the response. */
class UssdRequestBlock(private val hosts: PhoneHosts) : BlockDefinition {
    override val typeId = "telephony.ussd_request"
    override val displayName = "USSD request"
    override val description = "Sends a USSD message, e.g. *100#, to the mobile operator and awaits the response. " +
        "Call forwarding codes are blocked by Android."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.ACTION
    override val permissions = listOf(PhonePermissions.callPhone)
    override val params = listOf(
        ParamSpec("request", "USSD request", ParamType.TEXT, help = "USSD message as defined by the operator."),
        subscriptionParam("Id of the subscription (SIM) used; default is the default call subscription."),
    )
    override val outputs = listOf(OutputSpec("response", "Response"))

    override fun summary(block: Block) = block.paramText("request")?.let { "USSD $it" } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val request = ctx.text("request")?.trim()
        if (request.isNullOrEmpty()) invalidArgument("USSD request", "is required")
        val subscription = ctx.subscriptionId()
        val response = ctx.waitFor { hosts.phone.ussd(request, subscription) }
        ctx.setOutput("response", Value.of(response))
        return Port.OK
    }
}

/** Mobile operator: checks (or awaits a change of) the mobile network operator. */
class MobileOperatorBlock(private val hosts: PhoneHosts) : BlockDefinition {
    private val whenChanged = ProceedMode("when_changed", "When changed", "Pause until the mobile operator has changed.")

    override val typeId = "telephony.mobile_operator"
    override val displayName = "Mobile operator"
    override val description = "Checks the mobile network operator: YES if it matches the given name and/or code. " +
        "If both are empty the current operator is only assigned to the variables."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenChanged)
    override val params = listOf(
        ParamSpec("name", "Operator name", ParamType.TEXT, help = "Name of the operator to check."),
        ParamSpec("code", "Operator code", ParamType.TEXT, help = "Code (MCC+MNC, e.g. 26201) of the operator to check."),
        subscriptionParam("Id of the subscription (SIM) to check; default is the default subscription."),
    )
    override val outputs = listOf(
        OutputSpec("currentName", "Current operator name"),
        OutputSpec("currentCode", "Current operator code"),
        OutputSpec("currentCountry", "Current operator country code"),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val name = ctx.text("name")?.takeIf { it.isNotEmpty() }
        val code = ctx.text("code")?.takeIf { it.isNotEmpty() }
        val subscription = ctx.subscriptionId()
        val phone = hosts.phone
        val current = if (ctx.proceed == whenChanged.id) {
            ctx.waitFor {
                val initial = phone.operator(subscription)
                phone.serviceChanges(subscription).mapNotNull { phone.operator(subscription).takeIf { it != initial } }.first()
            }
        } else {
            phone.operator(subscription)
        }
        ctx.setOutput("currentName", Value.of(current.name))
        ctx.setOutput("currentCode", Value.of(current.code))
        ctx.setOutput("currentCountry", Value.of(current.countryCode?.uppercase()))
        val matches = (name == null || name.equals(current.name, ignoreCase = true)) && (code == null || code == current.code)
        return if (matches) Port.YES else Port.NO
    }
}

/** Roaming: checks (or awaits a change of) whether the device is roaming. */
class RoamingBlock(private val hosts: PhoneHosts) : BlockDefinition {
    private val whenChanged = ProceedMode("when_changed", "When changed", "Pause until roaming has started or stopped.")

    override val typeId = "telephony.roaming"
    override val displayName = "Roaming"
    override val description = "Checks whether the device is roaming: YES if it is."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenChanged)
    override val params = listOf(
        subscriptionParam("Id of the subscription (SIM) to check; default is the default subscription."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val subscription = ctx.subscriptionId()
        val phone = hosts.phone
        val roaming = if (ctx.proceed == whenChanged.id) {
            ctx.waitFor {
                val initial = phone.roaming(subscription)
                phone.serviceChanges(subscription).mapNotNull { phone.roaming(subscription).takeIf { it != initial } }.first()
            }
        } else {
            phone.roaming(subscription)
        }
        return if (roaming) Port.YES else Port.NO
    }
}

/** Subscription pick: lets the user choose a SIM card in a dialog. */
class SubscriptionPickBlock(ui: UiHosts, private val hosts: PhoneHosts) : DialogBlock(ui) {
    override val typeId = "telephony.subscription_pick"
    override val displayName = "Subscription pick"
    override val description = "Lets the user choose a SIM card. The fiber pauses until the user has chosen one (YES), " +
        "cancelled the dialog or the timeout expired (NO)."
    override val category = BlockCategory.TELEPHONY
    override val permissions = listOf(PhonePermissions.phoneState)
    override val params = listOf(TITLE) + DIALOG_TAIL
    override val outputs = listOf(
        OutputSpec("subscriptionId", "Picked subscription id"),
        OutputSpec("simSlot", "Picked SIM slot"),
    )

    override fun request(ctx: BlockContext): DialogRequest {
        val list = hosts.phone.subscriptions()
        if (list.isEmpty()) throw BlockFailure("No SIM card", "IllegalStateException")
        return DialogRequest.Choice(
            title = ctx.text("title") ?: "Choose SIM card",
            items = list.map { sim ->
                ChoiceItem(Value.of(sim.subscriptionId), sim.name, listOfNotNull("SIM ${sim.slot + 1}", sim.number).joinToString(" · "))
            },
            preselected = emptyList(),
            multiSelect = false,
            allowNone = false,
            sort = false,
        )
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val key = (result as? DialogResult.Chosen)?.keys?.firstOrNull() ?: return Port.NO
        val id = (key as? Value.Num)?.value?.toInt() ?: return Port.NO
        val sim = hosts.phone.subscriptions().firstOrNull { it.subscriptionId == id }
        ctx.setOutput("subscriptionId", Value.of(id))
        ctx.setOutput("simSlot", sim?.let { Value.of(it.slot) } ?: Value.Null)
        return Port.YES
    }
}

/** Subscription default get: gets the default SIM card for calls, SMS, data or in general. */
class SubscriptionDefaultGetBlock(private val hosts: PhoneHosts) : BlockDefinition {
    private val whenChanged = ProceedMode("when_changed", "When changed", "Pause until the default subscription has changed.")

    override val typeId = "telephony.subscription_default_get"
    override val displayName = "Subscription default get"
    override val description = "Gets the default SIM card / subscription for a usage."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.ACTION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenChanged)
    override val permissions = listOf(PhonePermissions.phoneState)
    override val params = listOf(
        ParamSpec("usage", "Usage", ParamType.CHOICE, Value.Text(SubscriptionUsage.GENERIC.id),
            choices = SubscriptionUsage.entries.map { Choice(it.id, it.label) },
            help = "Usage to get the default subscription for; default is Generic."),
    )
    override val outputs = listOf(
        OutputSpec("subscriptionId", "Subscription id"),
        OutputSpec("simSlot", "SIM slot"),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val id = ctx.text("usage") ?: SubscriptionUsage.GENERIC.id
        val usage = SubscriptionUsage.entries.firstOrNull { it.id == id } ?: invalidArgument("Usage", "unknown usage '$id'")
        val phone = hosts.phone
        val subscription = if (ctx.proceed == whenChanged.id) {
            ctx.waitFor {
                val initial = phone.defaultSubscription(usage)
                phone.defaultSubscriptionChanges().mapNotNull {
                    phone.defaultSubscription(usage).let { now -> if (now != initial) Box(now) else null }
                }.first().value
            }
        } else {
            phone.defaultSubscription(usage)
        }
        ctx.setOutput("subscriptionId", subscription?.let { Value.of(it) } ?: Value.Null)
        val slot = subscription?.let { s -> phone.subscriptions().firstOrNull { it.subscriptionId == s }?.slot }
        ctx.setOutput("simSlot", slot?.let { Value.of(it) } ?: Value.Null)
        return Port.OK
    }

    /** Wraps a nullable result so that "changed to none" is not taken for "no change". */
    private class Box(val value: Int?)
}
