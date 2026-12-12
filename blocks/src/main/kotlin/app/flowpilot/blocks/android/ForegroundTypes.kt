package app.flowpilot.blocks.android

import androidx.annotation.MainThread

/**
 * Extra foreground service types that blocks need for a while (e.g. `mediaProjection` for a
 * screenshot). The engine's foreground service registers an [applier] while it runs; it restarts
 * the foreground state with its own types plus [current] and tells whether Android accepted them.
 * Only touched on the main thread.
 */
object ForegroundTypes {
    /** Applies the extra types (ServiceInfo.FOREGROUND_SERVICE_TYPE_* bits); true if Android accepted all of them. */
    var applier: ((Int) -> Boolean)? = null

    private val counts = HashMap<Int, Int>()

    /** The extra types requested right now. */
    val current: Int get() = counts.keys.fold(0) { acc, type -> acc or type }

    /** Requests [type] until [remove]; false (and nothing kept) if the service isn't running or Android refused it. */
    @MainThread
    fun add(type: Int): Boolean {
        val apply = applier ?: return false
        counts[type] = (counts[type] ?: 0) + 1
        if (apply(current)) return true
        release(type)
        apply(current)
        return false
    }

    @MainThread
    fun remove(type: Int) {
        release(type)
        applier?.invoke(current)
    }

    private fun release(type: Int) {
        val n = (counts[type] ?: return) - 1
        if (n <= 0) counts.remove(type) else counts[type] = n
    }
}
