package app.flowpilot.runtime

import android.content.Context
import android.content.SharedPreferences
import app.flowpilot.blocks.LimitKind
import app.flowpilot.blocks.SafetyLimits
import app.flowpilot.settings.AppSettings
import app.flowpilot.settings.SafetyLimit

/**
 * Sliding-window limits of Settings → Safety. The times of recent calls and SMS are stored, so
 * the limit holds across restarts of the app.
 */
class SafetyLimiter(
    private val prefs: SharedPreferences,
    private val settings: AppSettings,
    private val now: () -> Long = System::currentTimeMillis,
) : SafetyLimits {
    constructor(context: Context, settings: AppSettings) :
        this(context.getSharedPreferences(FILE, Context.MODE_PRIVATE), settings)

    @Synchronized
    override fun tryAcquire(kind: LimitKind, count: Int): Boolean {
        val limit = when (kind) {
            LimitKind.CALL -> settings.state.value.callLimit
            LimitKind.SMS -> settings.state.value.smsLimit
        }
        if (limit == SafetyLimit.NONE) return true
        val time = now()
        val since = time - limit.hours * HOUR
        val recent = read(kind).filter { it > since }
        if (recent.size + count > limit.max) {
            write(kind, recent)
            return false
        }
        write(kind, recent + List(count) { time })
        return true
    }

    private fun read(kind: LimitKind): List<Long> =
        prefs.getString(kind.name, null)?.split(',')?.mapNotNull { it.toLongOrNull() }.orEmpty()

    private fun write(kind: LimitKind, times: List<Long>) {
        prefs.edit().putString(kind.name, times.joinToString(",")).apply()
    }

    private companion object {
        const val FILE = "safety"
        const val HOUR = 3_600_000L
    }
}
