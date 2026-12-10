package app.flowpilot.engine

import app.flowpilot.expression.Value
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Wall clock of the engine (injectable for tests). */
fun interface EngineClock {
    fun nowMillis(): Long

    companion object {
        val SYSTEM = EngineClock { System.currentTimeMillis() }
    }
}

/**
 * Waits on behalf of blocks. The JVM default uses coroutine delay; the Android app replaces it
 * with AlarmManager/WorkManager-backed waiting (exact vs. inexact, wake-up) in a later phase.
 */
fun interface EngineTimer {
    suspend fun sleep(millis: Long, exact: Boolean, wakeUp: Boolean)

    companion object {
        val COROUTINE = EngineTimer { millis, _, _ -> delay(millis) }
    }
}

data class EngineSettings(
    /** Flow logging switch used by Log append's "only when logging enabled". */
    val loggingEnabled: Boolean = true,
    /** Steps a single fiber may run per second before it is throttled (endless-loop guard). */
    val maxStepsPerSecond: Int = 1000,
    /** Number of log entries kept in memory. */
    val logCapacity: Int = 2000,
    /** Entries below this level are dropped (Settings → Log level). */
    val logLevel: LogLevel = LogLevel.INFO,
    /** Writes one INFO line per block entry with the block name, as Automate does. */
    val logBlockEntries: Boolean = true,
    val zone: ZoneId = ZoneId.systemDefault(),
    val locale: Locale = Locale.getDefault(),
    /** API level of the device for Android version? (0 on the JVM). */
    val androidSdk: Int = 0,
)

enum class LogLevel(val letter: Char) { DEBUG('D'), INFO('I'), WARNING('W'), FAILURE('F') }

/**
 * One line of the flow log: `time level fiber@block: message` (format as seen in Automate).
 * @property entered the line records a block entry (message = block name).
 */
data class LogEntry(
    val timeMillis: Long,
    val level: LogLevel,
    val flowId: String,
    val fiberId: Long?,
    val blockId: Int?,
    val message: String,
    val entered: Boolean = false,
) {
    fun format(zone: ZoneId = ZoneId.systemDefault()): String {
        val time = TIME.withZone(zone).format(Instant.ofEpochMilli(timeMillis))
        val where = buildString {
            if (fiberId != null) append(fiberId)
            if (blockId != null) append('@').append(blockId)
        }
        return if (where.isEmpty()) "$time ${level.letter} $message" else "$time ${level.letter} $where: $message"
    }

    private companion object {
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS")
    }
}

/** Events for the runtime view and debugger. */
sealed interface EngineEvent {
    val flowId: String

    data class FlowStarted(override val flowId: String) : EngineEvent
    data class FlowStopped(override val flowId: String) : EngineEvent
    data class FiberStarted(override val flowId: String, val fiberId: Long, val parentId: Long?, val blockId: Int) : EngineEvent
    data class BlockEntered(override val flowId: String, val fiberId: Long, val blockId: Int) : EngineEvent
    data class FiberWaiting(override val flowId: String, val fiberId: Long, val blockId: Int) : EngineEvent
    data class FiberResumed(override val flowId: String, val fiberId: Long, val blockId: Int) : EngineEvent

    /** The debugger halted the fiber before it executes [blockId]. */
    data class FiberPaused(override val flowId: String, val fiberId: Long, val blockId: Int) : EngineEvent
    data class VariableChanged(override val flowId: String, val fiberId: Long, val name: String, val value: Value) : EngineEvent
    data class FiberStopped(override val flowId: String, val fiberId: Long, val blockId: Int, val reason: StopReason) : EngineEvent
    data class Logged(override val flowId: String, val entry: LogEntry) : EngineEvent
}

/** Why a fiber ended. */
sealed interface StopReason {
    /** Reached a port without connection, or Fiber stop on itself. */
    data object Completed : StopReason
    data object ByUser : StopReason
    data class ByFiber(val stopperUri: String) : StopReason
    data object WithParent : StopReason
    data class ByFailure(val type: String, val message: String) : StopReason
}

/** Public view of a running fiber. */
data class FiberInfo(
    val flowId: String,
    val fiberId: Long,
    val uri: String,
    val parentId: Long?,
    val blockId: Int,
    val waiting: Boolean,
    val variables: Map<String, Value>,
    /** Halted by the debugger before executing [blockId]. */
    val paused: Boolean = false,
    /** Flow beginning block the fiber (or its ancestor) was launched from. */
    val originBlockId: Int = blockId,
)

object FiberUris {
    private const val PREFIX = "flowpilot://flow/"

    fun of(flowId: String, fiberId: Long): String = "$PREFIX$flowId/fiber/$fiberId"

    /** Returns flow id and fiber id, or null for anything that is not a fiber URI. */
    fun parse(uri: String): Pair<String, Long>? {
        if (!uri.startsWith(PREFIX)) return null
        val rest = uri.removePrefix(PREFIX)
        val idx = rest.lastIndexOf("/fiber/")
        if (idx <= 0) return null
        val fiberId = rest.substring(idx + "/fiber/".length).toLongOrNull() ?: return null
        return rest.substring(0, idx) to fiberId
    }
}
