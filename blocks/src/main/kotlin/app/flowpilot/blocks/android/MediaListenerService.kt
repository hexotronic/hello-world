package app.flowpilot.blocks.android

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat

/**
 * Notification listener that only exists so FlowPilot may read the media sessions of other apps
 * (MediaSessionManager.getActiveSessions needs an enabled listener component). It ignores every
 * notification.
 */
class MediaListenerService : NotificationListenerService() {
    companion object {
        fun component(context: Context) = ComponentName(context, MediaListenerService::class.java)

        /** True if the user granted notification access to FlowPilot. */
        fun enabled(context: Context): Boolean =
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
    }
}
