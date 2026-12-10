package app.flowpilot.engine

import app.flowpilot.expression.EvaluationException
import app.flowpilot.expression.Expression
import app.flowpilot.expression.ExpressionException
import app.flowpilot.expression.FunctionRegistry
import app.flowpilot.expression.JsonValues
import app.flowpilot.expression.Value
import app.flowpilot.expression.truthy
import app.flowpilot.model.Block
import app.flowpilot.model.Flow
import app.flowpilot.model.FlowIssue
import app.flowpilot.model.FlowValidator
import app.flowpilot.model.ParamValue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** A resolved input argument. */
internal sealed interface CompiledParam {
    data class Constant(val value: Value) : CompiledParam
    data class Dynamic(val expression: Expression) : CompiledParam
    data class Invalid(val message: String) : CompiledParam
}

/**
 * A flow checked against the registry with all expressions parsed once.
 * Parse errors are kept as [CompiledParam.Invalid] so that a fiber fails only when it reaches
 * the broken block; [issues] lists them for the editor and for [FlowEngine.start].
 */
class CompiledFlow(
    val flow: Flow,
    private val registry: BlockRegistry,
    private val functions: FunctionRegistry = FunctionRegistry.DEFAULT,
) {
    private val params = HashMap<Pair<Int, String>, CompiledParam>()
    val issues: List<FlowIssue>

    init {
        val found = FlowValidator.validate(flow).toMutableList()
        for (block in flow.blocks) {
            val def = registry[block.type]
            if (def == null) {
                found += FlowIssue(FlowIssue.Severity.ERROR, block.id, "Unknown block type '${block.type}'")
                continue
            }
            for ((port, target) in block.exits) {
                if (port !in def.ports) {
                    found += FlowIssue(FlowIssue.Severity.ERROR, block.id, "${def.displayName} has no '${port.id}' port")
                }
                val targetDef = flow.block(target)?.let { registry[it.type] }
                if (targetDef != null && !targetDef.hasInput) {
                    found += FlowIssue(FlowIssue.Severity.ERROR, block.id, "Block $target (${targetDef.displayName}) has no IN port")
                }
            }
            if (block.proceed != null && def.proceedModes.none { it.id == block.proceed }) {
                found += FlowIssue(FlowIssue.Severity.ERROR, block.id, "${def.displayName} has no proceed mode '${block.proceed}'")
            }
            val specs = def.params.associateBy { it.id }
            for ((paramId, value) in block.params) {
                val spec = specs[paramId]
                if (spec == null) {
                    found += FlowIssue(FlowIssue.Severity.WARNING, block.id, "${def.displayName} has no input argument '$paramId'")
                    continue
                }
                val compiled = compile(spec, value)
                params[block.id to paramId] = compiled
                if (compiled is CompiledParam.Invalid) {
                    found += FlowIssue(FlowIssue.Severity.ERROR, block.id, "${spec.label}: ${compiled.message}")
                }
                if (spec.type == ParamType.BLOCK && compiled !is CompiledParam.Invalid) {
                    val ref = blockRef(block, paramId)
                    val target = ref?.let(flow::block)
                    if (ref != null && (target == null || (spec.blockType != null && target.type != spec.blockType))) {
                        val kind = spec.blockType?.let { registry[it]?.displayName } ?: "block"
                        found += FlowIssue(FlowIssue.Severity.WARNING, block.id, "${spec.label}: block $ref is not a $kind")
                    }
                }
            }
            val outputIds = def.outputs.map { it.id }.toSet()
            for (outputId in block.outputs.keys) {
                if (outputId !in outputIds) {
                    found += FlowIssue(FlowIssue.Severity.WARNING, block.id, "${def.displayName} has no output '$outputId'")
                }
            }
        }
        issues = found
    }

    val hasErrors: Boolean get() = issues.any { it.severity == FlowIssue.Severity.ERROR }

    internal fun param(block: Block, spec: ParamSpec): CompiledParam =
        params[block.id to spec.id] ?: CompiledParam.Constant(spec.default)

    /**
     * "Allow parallel launches from this block" of a Flow beginning; only a fixed value counts
     * (it is read before any fiber exists). Off by default, as in Automate's block editor.
     */
    internal fun parallelLaunch(beginning: Block): Boolean {
        val spec = registry[beginning.type]?.params?.firstOrNull { it.id == "parallelLaunch" } ?: return true
        return when (val p = param(beginning, spec)) {
            is CompiledParam.Constant -> p.value.truthy
            else -> false
        }
    }

    internal fun isSet(block: Block, paramId: String): Boolean = block.params.containsKey(paramId)

    /** Names of a VARIABLES argument; null for empty (skipped) positions. */
    internal fun variableNames(block: Block, paramId: String): List<String?> {
        val array = (block.params[paramId] as? ParamValue.Fixed)?.value as? JsonArray ?: return emptyList()
        return array.map { e -> (e as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() } }
    }

    /** Block number of a BLOCK argument, or null. */
    internal fun blockRef(block: Block, paramId: String): Int? {
        val p = (block.params[paramId] as? ParamValue.Fixed)?.value as? JsonPrimitive ?: return null
        if (p.isString) return null
        return p.content.toDoubleOrNull()?.takeIf { it.isFinite() }?.toInt()
    }

    private fun compile(spec: ParamSpec, value: ParamValue): CompiledParam = try {
        if (spec.fixedOnly && value is ParamValue.Expr) return CompiledParam.Invalid("cannot be an expression")
        if (spec.type == ParamType.VARIABLES) {
            val json = (value as ParamValue.Fixed).value
            if (json !is JsonArray || json.any { it !is JsonPrimitive || !it.isString }) {
                return CompiledParam.Invalid("must be a list of variable names")
            }
            val bad = json.map { (it as JsonPrimitive).content.trim() }.firstOrNull { it.isNotEmpty() && !VARIABLE_NAME.matches(it) }
            if (bad != null) return CompiledParam.Invalid("'$bad' is not a valid variable name")
        }
        when (value) {
            is ParamValue.Expr -> {
                val expr = Expression.parse(value.source, functions)
                foldConstant(expr)
            }
            is ParamValue.Fixed -> {
                val json = value.value
                if (spec.type == ParamType.TEXT && json is JsonPrimitive && json.isString) {
                    val template = Expression.parseTemplate(json.content, functions)
                    foldConstant(template)
                } else {
                    CompiledParam.Constant(JsonValues.fromJson(json))
                }
            }
        }
    } catch (e: ExpressionException) {
        CompiledParam.Invalid(e.message ?: "Invalid expression")
    }

    /** Pre-evaluates constant expressions; ones that fail (e.g. `10n / 0n`) fail when executed. */
    private fun foldConstant(expr: Expression): CompiledParam {
        if (!expr.isConstant) return CompiledParam.Dynamic(expr)
        return try {
            CompiledParam.Constant(expr.evaluate(ConstantEnvironment))
        } catch (e: EvaluationException) {
            CompiledParam.Dynamic(expr)
        }
    }

    private companion object {
        /** Same rule as identifiers in expressions (letters, digits, underscore; not a digit first). */
        val VARIABLE_NAME = Regex("^[\\p{L}_][\\p{L}\\p{N}_]*$")
    }

    private object ConstantEnvironment : app.flowpilot.expression.Environment {
        override fun variable(name: String): Value = Value.Null
        override val now: Double get() = 0.0
    }
}
