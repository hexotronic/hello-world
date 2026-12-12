package app.flowpilot.runtime

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.flowpilot.MainActivity
import app.flowpilot.R
import app.flowpilot.engine.FlowEngine
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Keeps the process in the foreground while flows run (ARCHITECTURE.md §4). Type `specialUse`:
 * an automation engine fits none of the specific types, and `specialUse` may also be started from
 * BOOT_COMPLETED (RESEARCH.md §12.1). Stops itself shortly after the last fiber ends.
 */
@AndroidEntryPoint
class EngineService : Service() {
    @Inject lateinit var engine: FlowEngine
    @Inject lateinit var coordinator: RuntimeCoordinator

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground(engine.running.value.size)
        if (intent?.action == ACTION_STOP_ALL) scope.launch { engine.stopAll() }
        if (!watching) {
            watching = true
            scope.launch {
                coordinator.restore() // no-op unless the process just started
                engine.running.collectLatest { running ->
                    if (running.isEmpty()) {
                        delay(IDLE_STOP_MS)
                        ServiceCompat.stopForeground(this@EngineService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        notify(running.size)
                    }
                }
            }
        }
        // restarted by the system after process death: Application.onCreate resumes the fibers
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        watching = false
        super.onDestroy()
    }

    private fun goForeground(flows: Int) {
        createChannel(this)
        val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        // Android 11+ gives a background service the microphone only with the microphone type; Android 14+
        // refuses that type when started from the background (while-in-use rule), then specialUse alone remains.
        val microphone = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (microphone) {
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(flows), base or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                return
            } catch (e: SecurityException) {
                Log.i(TAG, "Foreground service without the microphone type: ${e.message}")
            }
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(flows), base)
    }

    private fun notify(flows: Int) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(flows))
    }

    private fun notification(flows: Int): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, EngineService::class.java).setAction(ACTION_STOP_ALL), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_flowpilot)
            .setContentTitle(resources.getQuantityString(R.plurals.service_running, flows, flows))
            .setContentText(getString(R.string.service_text))
            .setContentIntent(open)
            .addAction(0, getString(R.string.service_stop_all), stop)
            .setOngoing(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val TAG = "FlowPilot"
        private const val CHANNEL_ID = "engine"
        private const val NOTIFICATION_ID = 1
        private const val IDLE_STOP_MS = 3_000L
        const val ACTION_STOP_ALL = "app.flowpilot.action.STOP_ALL"

        /** Starts (or keeps) the service in the foreground; refused starts are logged, not fatal. */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, EngineService::class.java))
            } catch (e: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException: the app is in the background (MISSING.md §3)
                Log.w(TAG, "Engine service not started", e)
            }
        }

        fun createChannel(context: Context) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.service_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = context.getString(R.string.service_channel_description) }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }
}
