package app.flowpilot.blocks

import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicLong

/** The work profile as seen from the personal one (RESEARCH §49). */
data class WorkProfile(val userId: Int, val quietMode: Boolean)

/** Managed (work) profiles: quiet mode ("pause work apps"). */
interface ProfileHost {
    /** True if FlowPilot itself runs in a managed profile (it can't quiet itself). */
    fun runsInWorkProfile(): Boolean

    /** The work profile beside FlowPilot's own, or null if there is none. */
    fun workProfile(): WorkProfile?

    /** Suspends until a work profile was paused or resumed (or added or removed). */
    suspend fun awaitQuietModeChange()

    /**
     * Asks Android to pause ([enable]) or resume the work profile. False if resuming needs the
     * user's credentials: then a confirm screen is shown, unless [noCredentials].
     */
    suspend fun requestQuietMode(enable: Boolean, noCredentials: Boolean): Boolean

    /** The uid of an installed package, for Log await; null if not installed. */
    fun packageUid(packageName: String): Int?

    companion object {
        /** No work profiles and no package uids (tests, previews). */
        val NONE = object : ProfileHost {
            override fun runsInWorkProfile() = false
            override fun workProfile(): WorkProfile? = null
            override suspend fun awaitQuietModeChange() = awaitCancellation()
            override suspend fun requestQuietMode(enable: Boolean, noCredentials: Boolean): Boolean =
                throw BlockFailure("No work profile", "IllegalStateException")
            override fun packageUid(packageName: String): Int? = null
        }
    }
}

/** A fiber waiting in Alternative launch, as offered when the activity is started. */
data class LaunchTarget(val id: Long, val title: String)

/**
 * Alternative launch (RESEARCH §49): fibers waiting for the alternative "FlowPilot flow" activity;
 * [waiting] enables that activity while > 0.
 */
class LaunchHub {
    private val ids = AtomicLong(1)
    private val lock = Any()
    private val waiters = LinkedHashMap<Long, Pair<LaunchTarget, CompletableDeferred<Unit>>>()
    private val _waiting = MutableStateFlow(0)

    val waiting: StateFlow<Int> = _waiting

    suspend fun await(title: String) {
        val target = LaunchTarget(ids.getAndIncrement(), title)
        val done = CompletableDeferred<Unit>()
        synchronized(lock) {
            waiters[target.id] = target to done
            _waiting.value = waiters.size
        }
        try {
            done.await()
        } finally {
            synchronized(lock) {
                waiters.remove(target.id)
                _waiting.value = waiters.size
            }
        }
    }

    fun targets(): List<LaunchTarget> = synchronized(lock) { waiters.values.map { it.first } }

    fun launch(id: Long): Boolean = synchronized(lock) { waiters[id] }?.second?.complete(Unit) ?: false

    companion object {
        val shared = LaunchHub()
    }
}

/** Log await: one matching log line (RESEARCH §49). */
data class LogLine(val epochMillis: Long, val uidName: String?, val priority: Char, val tag: String, val message: String)

/** logcat command lines and output for Log await. */
object Logcat {
    val BUFFERS = listOf("main" to "Main", "system" to "System", "radio" to "Radio", "events" to "Events", "crash" to "Crash")
    val PRIORITIES = listOf("V" to "Verbose", "D" to "Debug", "I" to "Info", "W" to "Warning", "E" to "Error", "F" to "Fatal")

    /**
     * Arguments of one logcat run: lines of [buffer] from [sinceMillis] on, the first that matches
     * [tag], [priority] and [uid] (logcat's own -e is left out: its regex dialect differs ⚠).
     */
    fun command(buffer: String, tag: String?, priority: String?, uid: Int?, sinceMillis: Long): List<String> {
        val since = "%d.%03d".format(sinceMillis / 1000, sinceMillis % 1000)
        val filter = if (tag == null && priority == null) {
            emptyList()
        } else {
            listOf("${tag ?: "*"}:${priority ?: "V"}") + if (tag != null) listOf("*:S") else emptyList()
        }
        return listOf("logcat", "-b", buffer, "-v", "epoch", "-v", "uid", "-T", since) +
            (uid?.let { listOf("--uid=$it") } ?: emptyList()) + filter
    }

    private val LINE = Regex("""^\s*(\d+)\.(\d{3})\d*\s+(\S+)\s+\d+\s+\d+\s+([VDIWEFS])\s+(.*?)\s*:\s(.*)$""")
    private val LINE_EMPTY = Regex("""^\s*(\d+)\.(\d{3})\d*\s+(\S+)\s+\d+\s+\d+\s+([VDIWEFS])\s+(.*?)\s*:$""")

    /** One line of `logcat -v epoch -v uid`; null for "--------- beginning of main" and the like. */
    fun parse(line: String): LogLine? {
        val m = LINE.find(line) ?: LINE_EMPTY.find(line) ?: return null
        val g = m.groupValues
        return LogLine(g[1].toLong() * 1000 + g[2].toLong(), g[3], g[4][0], g[5].trim(), g.getOrElse(6) { "" })
    }
}
