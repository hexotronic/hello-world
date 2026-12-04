package com.hexotronic.fluxplayer.lan

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.hexotronic.fluxplayer.MainActivity
import com.hexotronic.fluxplayer.R
import com.hexotronic.fluxplayer.data.Prefs

/**
 * „Im Hintergrund erreichbar“: hält FluxLink (Server + Gerätesuche) am Leben, auch wenn FluxPlayer geschlossen ist –
 * sonst friert Android die App nach kurzer Zeit ein und der PC findet das Handy nicht mehr (Fernsteuern, Senden,
 * Videos abrufen). Läuft als Vordergrunddienst „verbundenes Gerät“ mit dauerhafter Benachrichtigung.
 */
class FluxLinkService : Service() {
    companion object {
        private const val CHANNEL = "fluxlink_background"
        private const val ID = 32
        const val ACTION_STOP = "com.hexotronic.fluxplayer.FLUXLINK_STOP"

        /** Nur aufrufen, während die App sichtbar ist (Android erlaubt den Start sonst nicht). */
        fun sync(context: Context) {
            val p = Prefs(context)
            val i = Intent(context, FluxLinkService::class.java)
            if (p.lanEnabled && p.lanBackground) {
                try {
                    if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
                } catch (e: Exception) {
                    Log.w("FluxLink", "Hintergrund-Dienst nicht gestartet", e)
                }
            } else {
                context.stopService(i)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Prefs(this).lanBackground = false
            stopSelf()
            return START_NOT_STICKY
        }
        val n = notification()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(ID, n)
        } catch (e: Exception) {
            // z. B. Start aus dem Hintergrund verboten – dann eben nur, solange die App offen ist
            Log.w("FluxLink", "Vordergrunddienst nicht erlaubt", e)
            stopSelf()
            return START_NOT_STICKY
        }
        LanManager.ensureStarted(this)
        return START_STICKY
    }

    private fun notification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "FluxLink im Hintergrund", NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 4, Intent(this, FluxLinkService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("FluxLink bereit")
            .setContentText("PC und andere Geräte erreichen dieses Handy (Fernsteuern, Senden, Videos)")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Ausschalten", stop)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }
}
