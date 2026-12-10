package app.flowpilot.data

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.Flow as CoFlow

/** A log line as the UI shows it. */
data class LogLine(
    val time: Long,
    val level: Char,
    val fiberId: Long?,
    val blockId: Int?,
    val message: String,
    val entered: Boolean,
)

/**
 * Persistent flow logs. Lines are written in batches; each flow keeps at most [keepPerFlow] lines
 * (older ones are dropped on every write).
 */
class LogRepository(private val dao: LogDao, private val keepPerFlow: Int = DEFAULT_KEEP) {
    fun observe(flowId: String, limit: Int = keepPerFlow): CoFlow<List<LogLine>> =
        dao.observe(flowId, limit).map { rows -> rows.map(::toLine) }

    suspend fun latest(flowId: String, limit: Int = keepPerFlow): List<LogLine> = dao.latest(flowId, limit).map(::toLine)

    suspend fun append(rows: List<LogEntity>) {
        if (rows.isEmpty()) return
        dao.insert(rows)
        for (flowId in rows.map { it.flowId }.distinct()) dao.trim(flowId, keepPerFlow)
    }

    suspend fun clear(flowId: String) = dao.clear(flowId)

    private fun toLine(e: LogEntity) = LogLine(e.time, e.level.firstOrNull() ?: 'I', e.fiberId, e.blockId, e.message, e.entered)

    companion object {
        const val DEFAULT_KEEP = 1000
    }
}
