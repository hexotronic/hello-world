package app.flowpilot.editor

/** Immutable undo/redo history. */
data class EditHistory<T>(
    val present: T,
    val past: List<T> = emptyList(),
    val future: List<T> = emptyList(),
    val limit: Int = 100,
) {
    val canUndo: Boolean get() = past.isNotEmpty()
    val canRedo: Boolean get() = future.isNotEmpty()

    /** Records a change; identical states are ignored. */
    fun push(next: T): EditHistory<T> {
        if (next == present) return this
        return copy(present = next, past = (past + present).takeLast(limit), future = emptyList())
    }

    fun undo(): EditHistory<T> {
        if (!canUndo) return this
        return copy(present = past.last(), past = past.dropLast(1), future = listOf(present) + future)
    }

    fun redo(): EditHistory<T> {
        if (!canRedo) return this
        return copy(present = future.first(), past = past + present, future = future.drop(1))
    }

    /** Replaces the present without history (e.g. after saving stamped a new modification time). */
    fun replace(value: T): EditHistory<T> = copy(present = value)
}
