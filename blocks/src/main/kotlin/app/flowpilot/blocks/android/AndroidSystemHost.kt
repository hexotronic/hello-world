package app.flowpilot.blocks.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import app.flowpilot.blocks.SystemHost
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import java.time.DateTimeException
import java.time.ZoneId
import java.util.TimeZone

/** Device state the Date & time blocks read. */
class AndroidSystemHost(private val context: Context) : SystemHost {
    override fun timeZone(): ZoneId = TimeZone.getDefault().toZoneId()

    override suspend fun awaitTimeZoneChange(): ZoneId = timeZoneChanges().first()

    /** Emits the new zone each time the device time zone changes (system broadcast). */
    fun timeZoneChanges(): Flow<ZoneId> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val id = intent.getStringExtra(Intent.EXTRA_TIMEZONE)
                val zone = id?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: timeZone()
                // the process-wide default follows, so expressions see the new zone too
                try {
                    TimeZone.setDefault(TimeZone.getTimeZone(zone))
                } catch (e: DateTimeException) {
                    // keep the old default
                }
                trySend(zone)
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(Intent.ACTION_TIMEZONE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        awaitClose { context.unregisterReceiver(receiver) }
    }
}
