package app.flowpilot.model

/** Problems found in a flow. Errors prevent starting; warnings are shown in the editor. */
data class FlowIssue(
    val severity: Severity,
    val blockId: Int?,
    val message: String,
) {
    enum class Severity { ERROR, WARNING }
}

/**
 * Structural checks that do not need the block registry. Block-type specific checks (unknown
 * type, missing required parameter, expression syntax) live in the engine.
 */
object FlowValidator {
    private val TYPE_ID = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$")
    private val VARIABLE_NAME = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
    const val FLOW_BEGINNING_TYPE = "flow.flow_beginning"

    fun validate(flow: Flow): List<FlowIssue> {
        val issues = mutableListOf<FlowIssue>()
        val ids = HashSet<Int>()
        for (block in flow.blocks) {
            if (block.id < 1) issues += error(block.id, "Block number must be at least 1")
            if (!ids.add(block.id)) issues += error(block.id, "Duplicate block number ${block.id}")
            if (!TYPE_ID.matches(block.type)) issues += error(block.id, "Invalid block type id '${block.type}'")
            if (block.typeVersion < 1) issues += error(block.id, "typeVersion must be at least 1")
            for ((output, variable) in block.outputs) {
                if (variable.isNotEmpty() && !VARIABLE_NAME.matches(variable)) {
                    issues += error(block.id, "Output '$output' has invalid variable name '$variable'")
                }
            }
        }
        for (block in flow.blocks) {
            for ((port, target) in block.exits) {
                if (target !in ids) {
                    issues += error(block.id, "Port '${port.id}' points to missing block $target")
                }
            }
        }
        val maxId = flow.blocks.maxOfOrNull { it.id } ?: 0
        if (flow.nextBlockNumber <= maxId) {
            issues += error(null, "nextBlockNumber ${flow.nextBlockNumber} must be greater than $maxId")
        }
        if (flow.blocks.none { it.type == FLOW_BEGINNING_TYPE }) {
            issues += FlowIssue(FlowIssue.Severity.WARNING, null, "Flow has no Flow beginning block and cannot be started")
        }
        return issues
    }

    private fun error(blockId: Int?, message: String) = FlowIssue(FlowIssue.Severity.ERROR, blockId, message)
}
