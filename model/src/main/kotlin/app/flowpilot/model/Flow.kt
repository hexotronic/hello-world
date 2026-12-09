package app.flowpilot.model

import kotlinx.serialization.Serializable
import java.time.Instant

/** A flow: a directed graph of [blocks] connected through their exits. */
@Serializable
data class Flow(
    val id: String,
    val title: String,
    val description: String = "",
    @Serializable(with = InstantSerializer::class)
    val createdAt: Instant? = null,
    @Serializable(with = InstantSerializer::class)
    val modifiedAt: Instant? = null,
    val blocks: List<Block> = emptyList(),
    val nextBlockNumber: Int = (blocks.maxOfOrNull { it.id } ?: 0) + 1,
    val editor: EditorState = EditorState(),
) {
    private val byId: Map<Int, Block> by lazy { blocks.associateBy { it.id } }

    fun block(id: Int): Block? = byId[id]

    /** All blocks of the given type id, in document order. */
    fun blocksOfType(type: String): List<Block> = blocks.filter { it.type == type }
}

/** View state of the flowchart editor; has no influence on execution. */
@Serializable
data class EditorState(
    val locked: Boolean = false,
    val zoom: Double = 1.0,
    val panX: Double = 0.0,
    val panY: Double = 0.0,
)
