package app.flowpilot.blocks

import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.Choice
import app.flowpilot.engine.CurrentValue
import app.flowpilot.engine.OutputSpec
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.invalidArgument
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

// Telephony 0.33.0: signal, cells, service state, preferred network, SIM settings (RESEARCH §41).

private val CELL_WHEN_CHANGED = ProceedMode("when_changed", "When changed", "Pause until the state has changed.")
private const val CELL_PRIVILEGED_NOTICE = "Needs the privileged service (Shizuku). Not officially supported by Android; " +
    "may not work on all devices."

private fun cellLive(changes: Flow<Unit>, read: () -> List<CurrentValue>): Flow<List<CurrentValue>> = flow {
    emit(read())
    changes.collect { emit(read()) }
}.catch { }

private fun requirePrivileged(privileged: PrivilegedHost) {
    val state = privileged.state()
    if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
}

/** Waits for [changes], but checks again at least every [pollMillis] (some devices report rarely). */
private suspend fun nextChange(changes: Flow<Unit>, pollMillis: Long) {
    withTimeoutOrNull(pollMillis) { changes.first() }
}

/** Cell signal strength?: the cellular signal in percent, optionally within a range. */
class CellSignalStrengthBlock(private val hosts: PhoneHosts) : BlockDefinition {
    override val typeId = "telephony.cell_signal_strength"
    override val displayName = "Cell signal strength?"
    override val description = "Checks the cellular signal strength in percent. With minimum and maximum it must be within " +
        "the range, with one of them at least/at most; without either the strength is only assigned (YES). With When " +
        "changed the fiber pauses until the strength has moved into or out of the range. Some devices stop reporting " +
        "while the screen is off."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, CELL_WHEN_CHANGED)
    override val permissions = listOf(PhonePermissions.phoneState)
    override val params = listOf(
        ParamSpec("min", "Minimum signal strength", ParamType.NUMBER, help = "Minimum strength in percent."),
        ParamSpec("max", "Maximum signal strength", ParamType.NUMBER, help = "Maximum strength in percent."),
        subscriptionParam("Id of the subscription (SIM); default is the default subscription."),
    )
    override val outputs = listOf(OutputSpec("level", "Current signal strength", "Signal strength in percent (0, 25, 50, 75 or 100)."))

    override fun liveValues(block: Block) = cellLive(hosts.cells.signalChanges(null)) {
        listOf(CurrentValue("Signal", hosts.cells.signalLevel(null)?.let { "${CellSignal.percent(it)} %" }))
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val min = ctx.number("min", "Minimum signal strength")
        val max = ctx.number("max", "Maximum signal strength")
        val sub = ctx.subscriptionId()
        fun percent() = hosts.cells.signalLevel(sub)?.let(CellSignal::percent)
            ?: throw BlockFailure("The signal strength is unknown", "IllegalStateException")
        fun inRange(p: Int) = (min == null || p >= min) && (max == null || p <= max)
        if (ctx.proceed == CELL_WHEN_CHANGED.id) {
            val before = inRange(percent())
            ctx.waitFor { hosts.cells.signalChanges(sub).first { inRange(percent()) != before } }
        }
        val now = percent()
        ctx.setOutput("level", Value.of(now))
        return if (inRange(now)) Port.YES else Port.NO
    }
}

/** Cell tower near?: whether one of the given cells is nearby. */
class CellTowerNearBlock(private val hosts: PhoneHosts) : BlockDefinition {
    override val typeId = "telephony.cell_tower_near"
    override val displayName = "Cell tower near?"
    override val description = "Checks whether one of the cell towers is nearby. Without cell towers the nearby ones are " +
        "only scanned and assigned (YES). With When changed the fiber pauses until the device came near one of them, or " +
        "none is near any more. Cells: one cell, comma separated cells, an array or a dictionary with cells as keys, e.g. " +
        "lte:ca:ca:427 (network, then hexadecimal properties; empty ones match anything). Needs location on; some " +
        "devices report cells only while the screen is on."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, CELL_WHEN_CHANGED)
    override val permissions = listOf(PhonePermissions.phoneState, NetPermissions.location)
    override val params = listOf(
        ParamSpec("cells", "Cell towers", ParamType.TEXT, help = "Cells to check for, e.g. \"lte:ca:ca:427\"."),
        subscriptionParam("Id of the subscription (SIM) whose cells to check; default is the default subscription (Android 10+)."),
        ParamSpec("connection", "Connection status", ParamType.CHOICES,
            choices = CellConnection.entries.map { Choice(it.id, it.label) },
            help = "Connection of the nearby cells to consider; default is any, including unknown (Android 9+)."),
    )
    override val outputs = listOf(
        OutputSpec("cells", "Nearby cell towers", "Array of nearby cells, strongest first."),
        OutputSpec("strengths", "Signal strengths", "Array of their signal strengths in dBm."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val wanted = CellFormat.cellsOf(ctx.param("cells"))
        wanted.firstOrNull { CellFormat.parse(it) == null }?.let { invalidArgument("Cell towers", "'$it' isn't a cell") }
        val connections = ctx.choiceIds("connection").mapNotNull { id -> CellConnection.entries.firstOrNull { it.id == id } }.toSet()
        val sub = ctx.subscriptionId()
        suspend fun scan() = hosts.cells.cells(sub).filter { connections.isEmpty() || it.connection in connections }
        fun near(towers: List<CellTower>) = wanted.any { w -> towers.any { CellFormat.matches(w, it.cell) } }
        var towers = ctx.waitFor { scan() }
        if (wanted.isNotEmpty() && ctx.proceed == CELL_WHEN_CHANGED.id) {
            val before = near(towers)
            towers = ctx.waitFor {
                var now = towers
                while (near(now) == before) {
                    nextChange(hosts.cells.cellChanges(sub), POLL_MILLIS)
                    now = scan()
                }
                now
            }
        }
        ctx.setOutput("cells", Value.Arr(towers.mapTo(ArrayList()) { Value.of(it.cell) }))
        ctx.setOutput("strengths", Value.Arr(towers.mapTo(ArrayList()) { t -> t.dbm?.let { Value.of(it) } ?: Value.Null }))
        return if (wanted.isEmpty() || near(towers)) Port.YES else Port.NO
    }

    private companion object {
        const val POLL_MILLIS = 30_000L
    }
}

/** Cell tower pick?: lets the user choose nearby cells. */
class CellTowerPickBlock(ui: UiHosts, private val hosts: PhoneHosts) : DialogBlock(ui) {
    override val typeId = "telephony.cell_tower_pick"
    override val displayName = "Cell tower pick?"
    override val description = "Lets the user choose nearby cell towers. The fiber pauses until the user has chosen one " +
        "or more (YES), cancelled the dialog or the timeout expired (NO). Initial cells are shown and selected even if " +
        "not nearby."
    override val category = BlockCategory.TELEPHONY
    override val permissions = listOf(PhonePermissions.phoneState, NetPermissions.location)
    override val params = listOf(
        ParamSpec("initial", "Initial cell towers", ParamType.TEXT, help = "Cells shown and selected at first; default is none."),
        subscriptionParam("Id of the subscription (SIM) to scan; default is the default subscription (Android 10+)."),
    ) + DIALOG_TAIL
    override val outputs = listOf(OutputSpec("cells", "Picked cell towers", "Array of the chosen cells."))

    override fun summary(block: Block) = displayName

    override fun request(ctx: BlockContext): DialogRequest = throw IllegalStateException("Cell tower pick? scans first")

    override suspend fun prepareRequest(ctx: BlockContext): DialogRequest {
        val initial = CellFormat.cellsOf(ctx.param("initial"))
        val towers = ctx.waitFor { hosts.cells.cells(ctx.subscriptionId()) }
        val items = LinkedHashMap<String, ChoiceItem>()
        for (t in towers) {
            items.putIfAbsent(t.cell, ChoiceItem(Value.of(t.cell), t.cell, listOfNotNull(t.dbm?.let { "$it dBm" }, t.connection.label).joinToString(" · ")))
        }
        for (cell in initial) items.putIfAbsent(cell, ChoiceItem(Value.of(cell), cell, "Not nearby"))
        if (items.isEmpty()) throw BlockFailure("No cell towers found", "IllegalStateException")
        return DialogRequest.Choice("Choose cell towers", items.values.toList(), initial.map { Value.of(it) },
            multiSelect = true, allowNone = false, sort = false)
    }

    override fun answer(ctx: BlockContext, result: DialogResult): Port {
        val keys = (result as? DialogResult.Chosen)?.keys ?: return Port.NO
        if (keys.isEmpty()) return Port.NO
        ctx.setOutput("cells", Value.Arr(ArrayList(keys)))
        return Port.YES
    }
}

/** Mobile service state?: in service, out of service, emergency only or radio off. */
class MobileServiceStateBlock(private val hosts: PhoneHosts) : BlockDefinition {
    override val typeId = "telephony.mobile_service_state"
    override val displayName = "Mobile service state?"
    override val description = "Checks the mobile service state: YES if it is one of the chosen states. Without states it is " +
        "only assigned (YES). With When changed the fiber pauses until the state has changed."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, CELL_WHEN_CHANGED)
    override val permissions = listOf(PhonePermissions.phoneState)
    override val params = listOf(
        ParamSpec("states", "Mobile service states", ParamType.CHOICES,
            choices = MobileServiceState.entries.map { Choice(it.id, it.label) }, help = "States considered YES; default is none."),
        subscriptionParam("Id of the subscription (SIM); default is the default subscription."),
    )
    override val outputs = listOf(OutputSpec("state", "Current mobile service state", "in_service, out_of_service, emergency_only or power_off."))

    override fun liveValues(block: Block) = cellLive(hosts.phone.serviceChanges(null)) {
        listOf(CurrentValue("Service", hosts.cells.serviceState(null)?.label))
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val wanted = ctx.choiceIds("states").map { MobileServiceState.byId(it) ?: invalidArgument("Mobile service states", "unknown '$it'") }
        val sub = ctx.subscriptionId()
        if (ctx.proceed == CELL_WHEN_CHANGED.id) {
            val before = hosts.cells.serviceState(sub)
            ctx.waitFor { hosts.phone.serviceChanges(sub).first { hosts.cells.serviceState(sub) != before } }
        }
        val state = hosts.cells.serviceState(sub)
        ctx.setOutput("state", Value.of(state?.id))
        return if (wanted.isEmpty() || state in wanted) Port.YES else Port.NO
    }
}

private val NETWORK_CHOICES = PreferredNetwork.entries.map { Choice(it.id, it.label) }

/** Reads the preferred network: without privileges where Android allows, else through the service. */
private suspend fun BlockContext.preferredNetwork(hosts: PhoneHosts, privileged: PrivilegedHost, sub: Int?): PreferredNetwork? {
    val code = hosts.cells.preferredNetwork(sub) ?: run {
        requirePrivileged(privileged)
        waitFor { privileged.systemResult(PrivilegedSysOp.PREFERRED_NETWORK_GET, sub?.toString().orEmpty()) }?.trim()?.toIntOrNull()
    }
    return PreferredNetwork.of(code)
}

/** Mobile network preferred?: the preferred mobile network type. */
class MobileNetworkPreferredBlock(private val hosts: PhoneHosts, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "telephony.mobile_network_preferred"
    override val displayName = "Mobile network preferred?"
    override val description = "Checks the preferred mobile network type: YES if it is the chosen one. Without a choice it " +
        "is only assigned (YES). With When changed the fiber pauses until it has changed (checked every 10 seconds)."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, CELL_WHEN_CHANGED)
    override val notice = "Android 12+ needs the privileged service (Shizuku). Not officially supported by Android; may not work on all devices."
    override val params = listOf(
        ParamSpec("network", "Mobile network", ParamType.CHOICE, choices = NETWORK_CHOICES, help = "Network to check for; default is any."),
        subscriptionParam("Id of the subscription (SIM); default is the default subscription."),
    )
    override val outputs = listOf(OutputSpec("current", "Current mobile network", "Preferred network type, e.g. lte_gsm_wcdma."))

    override fun summary(block: Block) =
        block.paramText("network")?.let { id -> PreferredNetwork.byId(id)?.let { "Preferred ${it.label}?" } } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val text = ctx.text("network")?.trim()?.ifEmpty { null }
        val wanted = text?.let { PreferredNetwork.byId(it) ?: invalidArgument("Mobile network", "unknown '$it'") }
        val sub = ctx.subscriptionId()
        var current = ctx.preferredNetwork(hosts, privileged, sub)
        if (ctx.proceed == CELL_WHEN_CHANGED.id) {
            val before = current
            while (current == before) {
                ctx.waitFor { kotlinx.coroutines.delay(POLL_MILLIS) }
                current = ctx.preferredNetwork(hosts, privileged, sub)
            }
        }
        ctx.setOutput("current", Value.of(current?.id))
        return if (wanted == null || current == wanted) Port.YES else Port.NO
    }

    private companion object {
        const val POLL_MILLIS = 10_000L
    }
}

/** Mobile network preferred set: sets the preferred mobile network type. */
class MobileNetworkPreferredSetBlock(private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "telephony.mobile_network_preferred_set"
    override val displayName = "Mobile network preferred set"
    override val description = "Sets the preferred mobile network type. May fail during a call (check with Call state)."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.ACTION
    override val notice = CELL_PRIVILEGED_NOTICE
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("network", "Mobile network", ParamType.CHOICE, choices = NETWORK_CHOICES,
            help = "Network to prefer; default is the default of the device or subscription."),
        subscriptionParam("Id of the subscription (SIM); default is the default subscription."),
    )

    override fun summary(block: Block) =
        block.paramText("network")?.let { id -> PreferredNetwork.byId(id)?.let { "Prefer ${it.label}" } } ?: displayName

    override suspend fun execute(ctx: BlockContext): Port {
        val text = ctx.text("network")?.trim()?.ifEmpty { null }
        val network = text?.let { PreferredNetwork.byId(it) ?: invalidArgument("Mobile network", "unknown '$it'") }
        requirePrivileged(privileged)
        ctx.waitFor { privileged.system(PrivilegedSysOp.PREFERRED_NETWORK_SET, ctx.subscriptionId()?.toString().orEmpty(), network?.code ?: -1) }
        return Port.OK
    }
}

/** Ringer silence: silences the ringtone and vibration of a ringing call. */
class RingerSilenceBlock(private val hosts: PhoneHosts, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "telephony.ringer_silence"
    override val displayName = "Ringer silence"
    override val description = "Silences the ringtone and stops the vibration of a ringing call. Nothing happens without a " +
        "ringing call."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.ACTION
    override val notice = "Android lets only the phone app or the privileged service (Shizuku) do this. Not officially supported; may not work on all devices."

    override suspend fun execute(ctx: BlockContext): Port {
        if (hosts.cells.silenceRinger()) return Port.OK
        requirePrivileged(privileged)
        ctx.waitFor { privileged.system(PrivilegedSysOp.SILENCE_RINGER, "") }
        return Port.OK
    }
}

private val SETTABLE_USAGES = listOf(SubscriptionUsage.VOICE, SubscriptionUsage.SMS, SubscriptionUsage.DATA)

/** Subscription default set: the default SIM for calls, SMS or mobile data. */
class SubscriptionDefaultSetBlock(private val hosts: PhoneHosts, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "telephony.subscription_default_set"
    override val displayName = "Subscription default set"
    override val description = "Sets the default SIM card for calls, SMS or mobile data."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.ACTION
    override val notice = CELL_PRIVILEGED_NOTICE
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("usage", "Usage", ParamType.CHOICE, Value.Text(SubscriptionUsage.VOICE.id),
            choices = SETTABLE_USAGES.map { Choice(it.id, it.label) }, help = "What to set the default SIM for; default is Voice calls."),
        subscriptionParam("Id of the subscription (SIM) to make the default; default is the current default."),
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val text = ctx.text("usage")?.trim()?.ifEmpty { null } ?: SubscriptionUsage.VOICE.id
        val usage = SETTABLE_USAGES.firstOrNull { it.id == text } ?: invalidArgument("Usage", "unknown '$text'")
        val sub = ctx.subscriptionId() ?: return Port.OK
        if (hosts.phone.defaultSubscription(usage) == sub) return Port.OK
        requirePrivileged(privileged)
        ctx.waitFor { privileged.system(PrivilegedSysOp.SUBSCRIPTION_DEFAULT, usage.id, sub) }
        return Port.OK
    }
}

/** Subscription set state: enables or disables a SIM. */
class SubscriptionSetStateBlock(private val hosts: PhoneHosts, private val privileged: PrivilegedHost) : BlockDefinition {
    override val typeId = "telephony.subscription_set_state"
    override val displayName = "Subscription set state"
    override val description = "Enables or disables a SIM card (subscription). Android 10+."
    override val category = BlockCategory.TELEPHONY
    override val kind = BlockKind.ACTION
    override val notice = CELL_PRIVILEGED_NOTICE
    override val permissions = listOf(PrivilegedPermissions.privileged)
    override val params = listOf(
        ParamSpec("state", "Subscription state", ParamType.BOOLEAN, Value.FALSE, help = "Enable (checked) or disable."),
        subscriptionParam("Id of the subscription (SIM); default is the default subscription."),
    )

    override fun summary(block: Block) = when (block.paramText("state")) {
        "true" -> "Enable SIM"
        "false" -> "Disable SIM"
        else -> displayName
    }

    override suspend fun execute(ctx: BlockContext): Port {
        val on = ctx.param("state").truthy
        val sub = ctx.subscriptionId() ?: hosts.phone.defaultSubscription(SubscriptionUsage.GENERIC)
            ?: throw BlockFailure("No SIM card", "IllegalStateException")
        requirePrivileged(privileged)
        ctx.waitFor { privileged.system(PrivilegedSysOp.SUBSCRIPTION_ENABLED, sub.toString(), if (on) 1 else 0) }
        return Port.OK
    }
}

/** The Telephony blocks of 0.33.0, for the registry. */
internal fun cellBlocks(ui: UiHosts, hosts: PhoneHosts, privileged: PrivilegedHost): List<BlockDefinition> = listOf(
    CellSignalStrengthBlock(hosts),
    CellTowerNearBlock(hosts),
    CellTowerPickBlock(ui, hosts),
    MobileNetworkPreferredBlock(hosts, privileged),
    MobileNetworkPreferredSetBlock(privileged),
    MobileServiceStateBlock(hosts),
    RingerSilenceBlock(hosts, privileged),
    SubscriptionDefaultSetBlock(hosts, privileged),
    SubscriptionSetStateBlock(hosts, privileged),
)
