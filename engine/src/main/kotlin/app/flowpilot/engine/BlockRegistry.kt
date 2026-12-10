package app.flowpilot.engine

import app.flowpilot.engine.blocks.CoreBlocks
import app.flowpilot.engine.blocks.StandardBlocks

/** All known block types by type id. On Android it is filled through a Hilt multibinding. */
class BlockRegistry(definitions: Collection<BlockDefinition>) {
    private val byType: Map<String, BlockDefinition> = definitions.associateBy { it.typeId }

    init {
        val duplicates = definitions.groupBy { it.typeId }.filterValues { it.size > 1 }.keys
        require(duplicates.isEmpty()) { "Duplicate block type ids: $duplicates" }
        for (d in definitions) {
            require(TYPE_ID.matches(d.typeId)) { "Invalid type id ${d.typeId}" }
            val paramIds = d.params.map { it.id }
            require(paramIds.size == paramIds.toSet().size) { "Duplicate parameter ids in ${d.typeId}" }
            val outputIds = d.outputs.map { it.id }
            require(outputIds.size == outputIds.toSet().size) { "Duplicate output ids in ${d.typeId}" }
            d.ports // forces the port declaration check of special blocks
        }
    }

    operator fun get(typeId: String): BlockDefinition? = byType[typeId]

    val all: Collection<BlockDefinition> get() = byType.values

    fun byCategory(): Map<BlockCategory, List<BlockDefinition>> =
        all.groupBy { it.category }.mapValues { (_, list) -> list.sortedBy { it.displayName } }

    operator fun plus(more: Collection<BlockDefinition>) = BlockRegistry(all + more)

    companion object {
        private val TYPE_ID = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$")

        /** Registry with the flow-control blocks contained in the engine module. */
        fun core() = BlockRegistry(CoreBlocks.all)

        /** Registry with every block of the engine module (core blocks and package 1). */
        fun standard() = BlockRegistry(StandardBlocks.all)
    }
}
