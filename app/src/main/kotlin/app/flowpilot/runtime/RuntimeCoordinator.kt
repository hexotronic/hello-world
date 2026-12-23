package app.flowpilot.runtime

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import android.util.Log
import app.flowpilot.blocks.android.AndroidSystemHost
import app.flowpilot.data.FlowRepository
import app.flowpilot.data.LoadedFlow
import app.flowpilot.data.LogEntity
import app.flowpilot.data.LogRepository
import app.flowpilot.data.RuntimeStateDao
import app.flowpilot.data.RuntimeStateEntity
import app.flowpilot.di.ApplicationScope
import app.flowpilot.engine.EngineEvent
import app.flowpilot.engine.FiberSnapshot
import app.flowpilot.engine.FlowEngine
import app.flowpilot.engine.FlowStartException
import app.flowpilot.engine.LogEntry
import app.flowpilot.engine.LogLevel
import app.flowpilot.settings.AppSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Connects the engine to the rest of the app:
 * - writes log lines to the database in batches,
 * - saves the fibers of running flows (so they survive process death and, with "Run on system
 *   startup", a reboot) and restores them when the process starts,
 * - keeps [EngineService] in the foreground while any flow runs,
 * - applies the log settings and the device time zone to the engine.
 */
@Singleton
class RuntimeCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: FlowEngine,
    private val flows: FlowRepository,
    private val logs: LogRepository,
    private val states: RuntimeStateDao,
    private val settings: AppSettings,
    private val system: AndroidSystemHost,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val prefs: SharedPreferences = context.getSharedPreferences("runtime", Context.MODE_PRIVATE)
    private val restoreLock = Mutex()
    private var started = false
    private var restored = false

    /** Called once from Application.onCreate. */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            settings.state.collect { s ->
                synchronized(engine) {
                    engine.settings = engine.settings.copy(logLevel = s.logLevel, logBlockEntries = s.logBlockEntries)
                }
            }
        }
        scope.launch {
            // expressions and time blocks follow the device time zone
            system.timeZoneChanges().collect { zone ->
                synchronized(engine) { engine.settings = engine.settings.copy(zone = zone) }
            }
        }
        persistLogs()
        persistFibers()
        scope.launch {
            engine.running.map { it.isNotEmpty() }.distinctUntilChanged().collect { busy ->
                if (busy) EngineService.start(context)
            }
        }
        scope.launch { restore() }
    }

    /**
     * Resumes saved fibers once per process. After a reboot (different boot count) this only
     * happens with "Run on system startup"; otherwise the saved fibers are discarded, as Automate
     * does. After a plain process restart they are always resumed.
     */
    suspend fun restore() = restoreLock.withLock {
        if (restored) return@withLock
        restored = true
        val saved = states.all()
        if (saved.isEmpty()) return@withLock
        val rebooted = prefs.getInt(KEY_BOOT, -1) != bootCount()
        if (rebooted && !settings.state.value.runOnStartup) {
            states.clear()
            return@withLock
        }
        for (state in saved) {
            if (engine.isRunning(state.flowId)) continue
            val flow = (flows.load(state.flowId) as? LoadedFlow.Ok)?.flow
            if (flow == null) {
                states.delete(state.flowId)
                continue
            }
            val snapshots = runCatching {
                Json.parseToJsonElement(state.fibers).jsonArray.map { FiberSnapshot.fromJson(it.jsonObject) }
            }.getOrDefault(emptyList())
            try {
                engine.resume(flow, snapshots)
            } catch (e: FlowStartException) {
                states.delete(state.flowId)
                logs.append(listOf(entity(LogEntry(System.currentTimeMillis(), LogLevel.WARNING, flow.id, null, null, "Not resumed: ${e.message}"))))
            }
        }
    }

    private fun persistLogs() {
        val buffer = Channel<LogEntity>(Channel.UNLIMITED)
        scope.launch {
            engine.events.collect {
                if (it is EngineEvent.Logged && it.flowId !in settings.state.value.logOffFlows) buffer.trySend(entity(it.entry))
            }
        }
        scope.launch {
            while (true) {
                val batch = mutableListOf(buffer.receive())
                delay(LOG_BATCH_MS)
                while (true) batch += buffer.tryReceive().getOrNull() ?: break
                runCatching { logs.append(batch) }.onFailure { Log.w(TAG, "Writing the log failed", it) }
            }
        }
    }

    private fun persistFibers() {
        val dirty = Channel<String>(Channel.UNLIMITED)
        scope.launch {
            engine.events.collect { e ->
                when (e) {
                    is EngineEvent.FiberStarted, is EngineEvent.FiberWaiting, is EngineEvent.FiberPaused,
                    is EngineEvent.FiberStopped, is EngineEvent.FlowStopped -> dirty.trySend(e.flowId)
                    else -> Unit
                }
            }
        }
        scope.launch {
            while (true) {
                val ids = mutableSetOf(dirty.receive())
                delay(SNAPSHOT_DELAY_MS)
                while (true) ids += dirty.tryReceive().getOrNull() ?: break
                for (id in ids) runCatching { saveFibers(id) }.onFailure { Log.w(TAG, "Saving fibers failed", it) }
            }
        }
    }

    private suspend fun saveFibers(flowId: String) {
        val snapshots = engine.snapshot(flowId)
        if (snapshots.isEmpty()) {
            states.delete(flowId)
        } else {
            states.upsert(RuntimeStateEntity(flowId, JsonArray(snapshots.map { it.toJson() }).toString(), System.currentTimeMillis()))
            prefs.edit().putInt(KEY_BOOT, bootCount()).apply()
        }
    }

    private fun bootCount(): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    private fun entity(e: LogEntry) = LogEntity(
        flowId = e.flowId,
        time = e.timeMillis,
        level = e.level.letter.toString(),
        fiberId = e.fiberId,
        blockId = e.blockId,
        message = e.message,
        entered = e.entered,
    )

    private companion object {
        const val TAG = "FlowPilot"
        const val KEY_BOOT = "boot_count"
        const val LOG_BATCH_MS = 250L
        const val SNAPSHOT_DELAY_MS = 500L
    }
}
