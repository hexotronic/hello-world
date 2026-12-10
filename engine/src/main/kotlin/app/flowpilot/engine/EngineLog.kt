package app.flowpilot.engine

/** In-memory ring buffer of recent log entries. The app also persists them (data module, LogDao). */
class EngineLog(private val capacity: Int) {
    private val entries = ArrayDeque<LogEntry>()

    @Synchronized
    fun add(entry: LogEntry) {
        entries.addLast(entry)
        while (entries.size > capacity) entries.removeFirst()
    }

    /** Entries of one flow (or all when [flowId] is null), oldest first. */
    @Synchronized
    fun entries(flowId: String? = null): List<LogEntry> =
        if (flowId == null) entries.toList() else entries.filter { it.flowId == flowId }

    @Synchronized
    fun clear(flowId: String? = null) {
        if (flowId == null) entries.clear() else entries.removeAll { it.flowId == flowId }
    }
}
