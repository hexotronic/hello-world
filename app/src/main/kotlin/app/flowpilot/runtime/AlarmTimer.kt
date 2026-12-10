package app.flowpilot.runtime

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import app.flowpilot.engine.EngineTimer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Engine timer for Android. Short waits use a coroutine delay; longer ones also set an alarm so
 * that the wait ends even when the device dozes: exact alarms need "Alarms & reminders"
 * (SCHEDULE_EXACT_ALARM, RESEARCH.md §12.1); without it the alarm is inexact. Whichever of
 * delay and alarm comes first ends the wait.
 */
class AlarmTimer(private val context: Context) : EngineTimer {
    override suspend fun sleep(millis: Long, exact: Boolean, wakeUp: Boolean) {
        if (millis < SHORT_MS) {
            delay(millis)
            return
        }
        val id = nextId.incrementAndGet()
        val fired = CompletableDeferred<Unit>()
        pending[id] = fired
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = PendingIntent.getBroadcast(
            context, id,
            Intent(context, AlarmReceiver::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_WAKE, wakeUp),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val at = System.currentTimeMillis() + millis
        val type = if (wakeUp) AlarmManager.RTC_WAKEUP else AlarmManager.RTC
        try {
            when {
                exact && canScheduleExact(alarms) -> alarms.setExactAndAllowWhileIdle(type, at, intent)
                wakeUp -> alarms.setAndAllowWhileIdle(type, at, intent)
                else -> alarms.set(type, at, intent)
            }
            withTimeoutOrNull(millis) { fired.await() }
        } finally {
            pending.remove(id)
            alarms.cancel(intent)
        }
    }

    companion object {
        /** Below this the alarm overhead is not worth it (doze does not start that quickly). */
        const val SHORT_MS = 5_000L
        private const val EXTRA_ID = "id"
        private const val EXTRA_WAKE = "wake"
        private val nextId = AtomicInteger(1000)
        private val pending = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()

        fun canScheduleExact(alarms: AlarmManager): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

        internal fun fire(intent: Intent) {
            pending[intent.getIntExtra(EXTRA_ID, -1)]?.complete(Unit)
        }

        internal fun wantsWake(intent: Intent) = intent.getBooleanExtra(EXTRA_WAKE, false)
    }
}

/** Receives [AlarmTimer] alarms; a wake-up alarm keeps the CPU on briefly so the fiber can run. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (AlarmTimer.wantsWake(intent)) {
            context.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FlowPilot:alarm")
                .acquire(WAKE_MS)
        }
        AlarmTimer.fire(intent)
    }

    private companion object {
        const val WAKE_MS = 10_000L
    }
}
