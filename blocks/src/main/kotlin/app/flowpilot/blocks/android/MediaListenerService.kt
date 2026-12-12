package app.flowpilot.blocks.android

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * FlowPilot's notification listener. It lets FlowPilot read the media sessions of other apps
 * (MediaSessionManager.getActiveSessions needs an enabled listener component) and, since 0.23.0,
 * the status bar notifications for Notification posted?, interact and snooze. The class keeps its
 * old name so access the user already granted stays valid.
 */
class MediaListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn?.let { events.tryEmit(RawNotificationEvent(it, posted = true, reason = null)) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?, reason: Int) {
        sbn?.let { events.tryEmit(RawNotificationEvent(it, posted = false, reason = reason)) }
    }

    /** A notification that was posted or removed, as the system reported it. */
    data class RawNotificationEvent(val sbn: StatusBarNotification, val posted: Boolean, val reason: Int?)

    companion object {
        /** The connected listener, or null while the system hasn't bound it. */
        @Volatile
        var instance: MediaListenerService? = null
            private set

        private val events = MutableSharedFlow<RawNotificationEvent>(
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

        /** Posted and removed notifications from now on. */
        val notificationEvents: SharedFlow<RawNotificationEvent> get() = events

        fun component(context: Context) = ComponentName(context, MediaListenerService::class.java)

        /** True if the user granted notification access to FlowPilot. */
        fun enabled(context: Context): Boolean =
            context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
    }
}
