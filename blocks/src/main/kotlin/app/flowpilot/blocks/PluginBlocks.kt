package app.flowpilot.blocks

import app.flowpilot.engine.ArgumentPicker
import app.flowpilot.engine.BlockCategory
import app.flowpilot.engine.BlockContext
import app.flowpilot.engine.BlockDefinition
import app.flowpilot.engine.BlockFailure
import app.flowpilot.engine.BlockKind
import app.flowpilot.engine.ParamSection
import app.flowpilot.engine.ParamSpec
import app.flowpilot.engine.ParamType
import app.flowpilot.engine.PickOption
import app.flowpilot.engine.ProceedMode
import app.flowpilot.engine.blocks.paramText
import app.flowpilot.expression.Value
import app.flowpilot.expression.toText
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Port
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first

/** Kinds of Locale/Tasker plug-ins (RESEARCH §53). */
enum class PluginKind { SETTING, CONDITION, EVENT }

/** An installed plug-in: its edit activity. */
data class PluginInfo(val packageName: String, val editClass: String, val label: String)

/** The configuration a plug-in's edit activity returned: its bundle as typed JSON, and the blurb. */
data class PluginConfig(val bundle: String, val blurb: String?)

enum class PluginState { SATISFIED, UNSATISFIED, UNKNOWN }

/** Answer of a condition or event query, with the variables the plug-in returned (names without %). */
data class PluginAnswer(val state: PluginState, val variables: Map<String, String>)

/** A plug-in asked for a new query (REQUEST_QUERY); [passThrough] is the event data to hand back. */
data class PluginRequest(val editClass: String?, val passThrough: Any?)

/** The Locale/Tasker plug-in protocol (broadcasts to and from other apps). */
interface PluginHost {
    fun plugins(kind: PluginKind): List<PluginInfo>

    /** The intent starting a plug-in's edit activity (platform Intent). */
    fun editIntent(kind: PluginKind, plugin: PluginInfo): Any

    /** The configuration in an edit activity's result, null if none. */
    fun editResult(data: Any?): PluginConfig?

    /** Fires a setting; string values are passed through [replace] first (variables). */
    suspend fun fire(packageName: String, bundle: String, replace: (String) -> String)

    /** Queries a condition (or an event with the [passThrough] of its request). */
    suspend fun query(packageName: String, bundle: String, replace: (String) -> String, passThrough: Any?): PluginAnswer

    /** REQUEST_QUERY broadcasts of plug-ins. */
    fun requests(): Flow<PluginRequest>

    companion object {
        val NONE = object : PluginHost {
            override fun plugins(kind: PluginKind) = emptyList<PluginInfo>()
            override fun editIntent(kind: PluginKind, plugin: PluginInfo): Any = throw BlockFailure("No plug-ins here")
            override fun editResult(data: Any?): PluginConfig? = null
            override suspend fun fire(packageName: String, bundle: String, replace: (String) -> String) =
                throw BlockFailure("Plug-ins aren't supported here", "UnsupportedOperationException")
            override suspend fun query(packageName: String, bundle: String, replace: (String) -> String, passThrough: Any?): PluginAnswer =
                throw BlockFailure("Plug-ins aren't supported here", "UnsupportedOperationException")
            override fun requests(): Flow<PluginRequest> = emptyFlow()
        }
    }
}

/** "%name" in plug-in configurations: replaced by the flow variable's value, Tasker's syntax (RESEARCH §53). */
object PluginVariables {
    private val NAME = Regex("%([A-Za-z_][A-Za-z0-9_]*)")

    fun replace(text: String, lookup: (String) -> Value?): String = NAME.replace(text) { m ->
        val value = lookup(m.groupValues[1])
        if (value == null || value == Value.Null) m.value else value.toText()
    }
}

/** "Pick plug-in": lists plug-ins and opens the chosen one's configuration screen. */
private class PluginPicker(private val host: PluginHost, private val kind: PluginKind) : ArgumentPicker {
    override val label = "Pick plug-in"

    override fun options(): List<PickOption> {
        val plugins = host.plugins(kind).sortedBy { it.label.lowercase() }
        if (plugins.isEmpty()) throw BlockFailure("No ${kind.name.lowercase()} plug-ins installed (apps supporting Locale or Tasker plug-ins)")
        return plugins.map { p ->
            PickOption(p.label, p.packageName, mapOf("plugin" to Value.Text("${p.packageName}/${p.editClass}")), launch = host.editIntent(kind, p))
        }
    }

    override fun result(option: PickOption, data: Any?): Map<String, Value>? {
        val config = host.editResult(data) ?: return null
        return mapOf("bundle" to Value.Text(config.bundle), "blurb" to (config.blurb?.let { Value.Text(it) } ?: Value.Null))
    }
}

private val PRIVACY = "The configuration is stored in the flow and may contain private data of the plug-in; be careful " +
    "when sharing the flow."

private fun pluginParams() = listOf(
    ParamSpec("plugin", "Plug-in", ParamType.TEXT, help = "Package and edit activity of the plug-in; set by Pick plug-in."),
    ParamSpec("bundle", "Configuration", ParamType.TEXT, multiline = true,
        help = "The plug-in's configuration (set by Pick plug-in). %name in texts is replaced by the variable name."),
    ParamSpec("blurb", "Description", ParamType.TEXT, help = "Short description the plug-in gave its configuration."),
    ParamSpec("setVariables", "Allow plug-in to set any variable", ParamType.BOOLEAN, Value.FALSE, section = ParamSection.OPTIONS,
        help = "Variables the plug-in returns are assigned to flow variables of the same name."),
)

/** Base of the plug-in blocks. */
abstract class PluginBlock(protected val host: PluginHost, kind: PluginKind) : BlockDefinition {
    override val category = BlockCategory.APPS
    override val argumentPicker: ArgumentPicker = PluginPicker(host, kind)

    override fun summary(block: Block) =
        block.paramText("blurb") ?: block.paramText("plugin")?.substringBefore('/')?.let { "$displayName $it" } ?: displayName

    protected fun packageName(ctx: BlockContext): String =
        ctx.text("plugin")?.trim()?.substringBefore('/')?.ifEmpty { null }
            ?: throw BlockFailure("No plug-in configured, use Pick plug-in", "IllegalArgumentException")

    protected fun editClass(ctx: BlockContext): String? = ctx.text("plugin")?.substringAfter('/', "")?.ifEmpty { null }

    protected fun bundle(ctx: BlockContext): String = ctx.text("bundle")?.ifBlank { null } ?: "{}"

    protected fun replacer(ctx: BlockContext): (String) -> String = { text ->
        PluginVariables.replace(text) { name -> runCatching { ctx.readVariable(name) }.getOrNull() }
    }

    protected fun assign(ctx: BlockContext, variables: Map<String, String>) {
        if (!ctx.param("setVariables").truthy) return
        for ((name, value) in variables) {
            if (name.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) ctx.writeVariable(name, Value.Text(value))
        }
    }
}

/** Plug-in action: fires a "setting" of a Locale/Tasker plug-in. */
class PluginActionBlock(host: PluginHost) : PluginBlock(host, PluginKind.SETTING) {
    override val typeId = "apps.plugin_action"
    override val displayName = "Plug-in action"
    override val description = "Performs a \"setting\" action of an app supporting the Tasker and Locale plug-in " +
        "architecture. The fiber proceeds immediately. $PRIVACY"
    override val kind = BlockKind.ACTION
    override val params = pluginParams().filter { it.id != "setVariables" } + ParamSpec(
        "ignoreTimeout", "Ignore timeout", ParamType.BOOLEAN, Value.FALSE, section = ParamSection.OPTIONS,
        help = "Ignore a timeout the plug-in asks for (FlowPilot never waits for a setting to finish).",
    )

    override suspend fun execute(ctx: BlockContext): Port {
        val pkg = packageName(ctx)
        ctx.waitFor { host.fire(pkg, bundle(ctx), replacer(ctx)) }
        return Port.OK
    }
}

/** Plug-in decision?: checks a "condition" of a Locale/Tasker plug-in. */
class PluginDecisionBlock(host: PluginHost) : PluginBlock(host, PluginKind.CONDITION) {
    private val whenChanged = ProceedMode("when_changed", "When changed", "Pause until the plug-in reports a changed condition.")

    override val typeId = "apps.plugin_decision"
    override val displayName = "Plug-in decision?"
    override val description = "Checks a \"condition\" of an app supporting the Tasker and Locale plug-in architecture: " +
        "YES if satisfied, NO otherwise (also when the plug-in doesn't know). With When changed the fiber pauses until " +
        "the plug-in reports a change. $PRIVACY"
    override val kind = BlockKind.DECISION
    override val proceedModes = listOf(ProceedMode.IMMEDIATELY, whenChanged)
    override val params = pluginParams()

    override suspend fun execute(ctx: BlockContext): Port {
        val pkg = packageName(ctx)
        val cls = editClass(ctx)
        var answer = ctx.waitFor { host.query(pkg, bundle(ctx), replacer(ctx), null) }
        if (ctx.proceed == whenChanged.id) {
            val initial = answer.state == PluginState.SATISFIED
            ctx.waitFor {
                while ((answer.state == PluginState.SATISFIED) == initial || answer.state == PluginState.UNKNOWN) {
                    host.requests().first { it.editClass == null || cls == null || it.editClass == cls }
                    answer = host.query(pkg, bundle(ctx), replacer(ctx), null)
                }
            }
        }
        assign(ctx, answer.variables)
        return if (answer.state == PluginState.SATISFIED) Port.YES else Port.NO
    }
}

/** Plug-in event: waits for an "event" of a Tasker plug-in. */
class PluginEventBlock(host: PluginHost) : PluginBlock(host, PluginKind.EVENT) {
    override val typeId = "apps.plugin_event"
    override val displayName = "Plug-in event"
    override val description = "Waits for an \"event\" triggered by an app supporting the Tasker plug-in architecture. " +
        "The fiber pauses until the plug-in triggers the event. $PRIVACY"
    override val kind = BlockKind.ACTION
    override val params = pluginParams()

    override suspend fun execute(ctx: BlockContext): Port {
        val pkg = packageName(ctx)
        val cls = editClass(ctx)
        val answer = ctx.waitFor {
            var result: PluginAnswer? = null
            while (result == null) {
                val request = host.requests().first { it.editClass == null || cls == null || it.editClass == cls }
                val answer = host.query(pkg, bundle(ctx), replacer(ctx), request.passThrough)
                if (answer.state == PluginState.SATISFIED) result = answer
            }
            result
        }
        assign(ctx, answer.variables)
        return Port.OK
    }
}

internal fun pluginBlocks(host: PluginHost): List<BlockDefinition> = listOf(
    PluginActionBlock(host),
    PluginDecisionBlock(host),
    PluginEventBlock(host),
)
