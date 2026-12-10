package app.flowpilot.engine

import app.flowpilot.expression.Value
import app.flowpilot.expression.deepCopy
import app.flowpilot.model.Flow

/** Gives the engine access to stored flows (Flow start of another flow). */
fun interface FlowSource {
    /** The current saved version of the flow, or null if it does not exist (or is broken). */
    suspend fun flow(flowId: String): Flow?

    companion object {
        val NONE = FlowSource { null }
    }
}

/**
 * Storage of atomic variables. Automate keeps them "until the flow has been altered, or
 * explicitly cleared" (RESEARCH §13). Every call names the flow's [stamp] (its modification
 * time); values stored under another stamp count as cleared.
 *
 * Calls happen on the engine thread and must not suspend, so a compare & store is atomic.
 * The Android implementation caches in memory and writes to the database in the background.
 */
interface AtomicStore {
    fun load(flowId: String, stamp: Long, name: String): Value
    fun store(flowId: String, stamp: Long, name: String, value: Value)
    fun clear(flowId: String)
}

/** Atomic variables kept in memory only (JVM tests, previews). */
class InMemoryAtomicStore : AtomicStore {
    private class FlowAtomics(val stamp: Long) {
        val values = HashMap<String, Value>()
    }

    private val flows = HashMap<String, FlowAtomics>()

    @Synchronized
    override fun load(flowId: String, stamp: Long, name: String): Value =
        flows[flowId]?.takeIf { it.stamp == stamp }?.values?.get(name)?.deepCopy() ?: Value.Null

    @Synchronized
    override fun store(flowId: String, stamp: Long, name: String, value: Value) {
        val atomics = flows[flowId]?.takeIf { it.stamp == stamp } ?: FlowAtomics(stamp).also { flows[flowId] = it }
        if (value === Value.Null) atomics.values.remove(name) else atomics.values[name] = value.deepCopy()
    }

    @Synchronized
    override fun clear(flowId: String) {
        flows.remove(flowId)
    }
}

/** The stamp used for [AtomicStore]: the modification time of the flow version. */
val Flow.atomicStamp: Long get() = modifiedAt?.toEpochMilli() ?: 0L

/**
 * URIs of flows and their beginnings, used by Flow start, Flow stop and the `runtime` function.
 * Two forms, as in Automate: with a beginning block (Flow start) and without (Flow stop).
 */
object FlowUris {
    private const val PREFIX = "flowpilot://flow/"
    private const val BEGINNING = "/beginning/"

    fun flow(flowId: String): String = "$PREFIX$flowId"

    fun beginning(flowId: String, blockId: Int): String = "$PREFIX$flowId$BEGINNING$blockId"

    /** Flow id of a flow URI without beginning; null for anything else. */
    fun parseFlow(uri: String): String? {
        if (!uri.startsWith(PREFIX)) return null
        val rest = uri.removePrefix(PREFIX)
        return rest.takeIf { it.isNotEmpty() && '/' !in it }
    }

    /** Flow id and block number of a beginning URI; null for anything else. */
    fun parseBeginning(uri: String): Pair<String, Int>? {
        if (!uri.startsWith(PREFIX)) return null
        val rest = uri.removePrefix(PREFIX)
        val idx = rest.lastIndexOf(BEGINNING)
        if (idx <= 0) return null
        val blockId = rest.substring(idx + BEGINNING.length).toIntOrNull() ?: return null
        val flowId = rest.substring(0, idx)
        return if ('/' in flowId) null else flowId to blockId
    }
}
