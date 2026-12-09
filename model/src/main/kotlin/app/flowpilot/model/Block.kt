package app.flowpilot.model

import kotlinx.serialization.Serializable

/**
 * One block instance inside a flow.
 *
 * @property id block number shown top-left in the editor; unique in the flow and never reused.
 * @property type registry type id such as `flow.fork` or `general.variable_set`.
 * @property typeVersion version of the parameter layout of [type], used for per-block migration.
 * @property proceed proceed mode id (e.g. `immediately`, `when_changed`); null = block default.
 * @property params input arguments by parameter id; missing = default of the block type.
 * @property outputs output id → variable name; missing = output not assigned.
 * @property exits port → target block number. At most one connection per port.
 */
@Serializable
data class Block(
    val id: Int,
    val type: String,
    val typeVersion: Int = 1,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val comment: String? = null,
    val proceed: String? = null,
    val params: Map<String, ParamValue> = emptyMap(),
    val outputs: Map<String, String> = emptyMap(),
    val exits: Map<Port, Int> = emptyMap(),
) {
    fun exit(port: Port): Int? = exits[port]

    fun outputVariable(outputId: String): String? = outputs[outputId]?.takeIf { it.isNotEmpty() }
}
