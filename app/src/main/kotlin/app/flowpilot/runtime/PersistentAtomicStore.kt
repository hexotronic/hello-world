package app.flowpilot.runtime

import android.util.Log
import app.flowpilot.data.AtomicDao
import app.flowpilot.data.AtomicEntity
import app.flowpilot.engine.AtomicStore
import app.flowpilot.expression.Value
import app.flowpilot.expression.ValueCodec
import app.flowpilot.expression.deepCopy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

/**
 * Atomic variables in the database with an in-memory cache. The engine calls this on its own
 * thread and expects no suspension (compare & store must be atomic), so:
 * - the first access to a flow reads its rows once (blocking, off the main thread),
 * - every change updates the cache at once and is written in order by one background coroutine.
 */
class PersistentAtomicStore(private val dao: AtomicDao, scope: CoroutineScope) : AtomicStore {
    private class Entry(val stamp: Long, val value: Value)

    private val cache = HashMap<String, HashMap<String, Entry>>()
    private val writes = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch(Dispatchers.IO) {
            for (write in writes) {
                runCatching { write() }.onFailure { Log.w(TAG, "Saving atomic variables failed", it) }
            }
        }
    }

    private fun flowCache(flowId: String): HashMap<String, Entry> = cache.getOrPut(flowId) {
        val rows = runCatching { runBlocking(Dispatchers.IO) { dao.forFlow(flowId) } }
            .onFailure { Log.w(TAG, "Reading atomic variables failed", it) }
            .getOrDefault(emptyList())
        rows.associateTo(HashMap()) { row ->
            row.name to Entry(row.stamp, runCatching { ValueCodec.decode(Json.parseToJsonElement(row.value)) }.getOrDefault(Value.Null))
        }
    }

    @Synchronized
    override fun load(flowId: String, stamp: Long, name: String): Value =
        flowCache(flowId)[name]?.takeIf { it.stamp == stamp }?.value?.deepCopy() ?: Value.Null

    @Synchronized
    override fun store(flowId: String, stamp: Long, name: String, value: Value) {
        val atomics = flowCache(flowId)
        if (atomics.values.any { it.stamp != stamp }) {
            // the flow was altered since these values were stored: they count as cleared
            atomics.clear()
            writes.trySend { dao.clear(flowId) }
        }
        if (value === Value.Null) {
            atomics.remove(name)
            writes.trySend { dao.delete(flowId, name) }
        } else {
            val copy = value.deepCopy()
            atomics[name] = Entry(stamp, copy)
            val json = ValueCodec.encode(copy).toString()
            writes.trySend { dao.upsert(AtomicEntity(flowId, name, stamp, json)) }
        }
    }

    @Synchronized
    override fun clear(flowId: String) {
        cache[flowId] = HashMap()
        writes.trySend { dao.clear(flowId) }
    }

    private companion object {
        const val TAG = "AtomicStore"
    }
}
