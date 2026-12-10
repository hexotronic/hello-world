package app.flowpilot.blocks.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import androidx.core.app.NotificationCompat
import app.flowpilot.blocks.NotificationHost
import app.flowpilot.blocks.NotificationSpec
import app.flowpilot.blocks.UiOrigin
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/**
 * Notifications of Notification show. Clicks and dismissals arrive through
 * [NotificationEventReceiver]. Ids derive from the fiber URI, so a resumed fiber updates its old
 * notification instead of adding a second one.
 */
class AndroidNotificationHost(
    private val context: Context,
    @param:DrawableRes private val smallIcon: Int,
) : NotificationHost {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val responses = ConcurrentHashMap<Int, CompletableDeferred<Boolean>>()

    init {
        ensureFlowChannel(context)
        NotificationEventReceiver.listener = { id, clicked -> responses.remove(id)?.complete(clicked) }
    }

    override fun idFor(fiberUri: String): Int = ID_BASE or (fiberUri.hashCode() and 0x3FFFFFFF)

    override fun post(id: Int, origin: UiOrigin, spec: NotificationSpec) {
        if (!manager.areNotificationsEnabled()) {
            throw BlockFailure("Notifications are disabled for FlowPilot", "NotificationsDisabled")
        }
        val channel = spec.channel?.takeIf { manager.getNotificationChannel(it) != null } ?: FLOW_CHANNEL
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(smallIcon)
            .setContentTitle(spec.title)
            .setContentText(spec.message)
            .setStyle(spec.message?.let { NotificationCompat.BigTextStyle().bigText(it) })
            .setOnlyAlertOnce(true)
            .setAutoCancel(!spec.keepOnClick)
            .setOngoing(spec.ongoing)
            .setVisibility(
                when (spec.visibility) {
                    "public" -> NotificationCompat.VISIBILITY_PUBLIC
                    "secret" -> NotificationCompat.VISIBILITY_SECRET
                    else -> NotificationCompat.VISIBILITY_PRIVATE
                },
            )
            .setContentIntent(event(id, clicked = true))
            .setDeleteIntent(event(id, clicked = false))
            .setSubText(origin.flowTitle)
        spec.groupKey?.let { builder.setGroup("${origin.flowId}:$it") }
        spec.category?.let(builder::setCategory)
        spec.whenMillis?.let { builder.setWhen(it).setShowWhen(true) } ?: builder.setShowWhen(false)
        spec.progress?.let { p -> if (p < 0) builder.setProgress(0, 0, true) else builder.setProgress(100, p, false) }
        spec.color?.let(builder::setColor)
        val notification = builder.build()
        if (!spec.cancellable && !spec.ongoing) notification.flags = notification.flags or Notification.FLAG_NO_CLEAR
        manager.notify(id, notification)
    }

    override suspend fun awaitResponse(id: Int): Boolean {
        val response = responses.getOrPut(id) { CompletableDeferred() }
        try {
            return response.await()
        } finally {
            responses.remove(id, response)
        }
    }

    override fun cancel(id: Int) {
        manager.cancel(id)
        responses.remove(id)?.complete(false)
    }

    private fun event(id: Int, clicked: Boolean): PendingIntent {
        val intent = Intent(context, NotificationEventReceiver::class.java)
            .setAction(if (clicked) NotificationEventReceiver.ACTION_CLICKED else NotificationEventReceiver.ACTION_DISMISSED)
            .putExtra(NotificationEventReceiver.EXTRA_ID, id)
        return PendingIntent.getBroadcast(
            context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        /** Default channel of flow notifications and dialogs, named "Flow" as in Automate. */
        const val FLOW_CHANNEL = "flow"

        /** Bit 30 keeps ids positive and clear of the app's own notification ids. */
        private const val ID_BASE = 0x40000000

        fun ensureFlowChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(FLOW_CHANNEL) != null) return
            val channel = NotificationChannel(FLOW_CHANNEL, "Flow", NotificationManager.IMPORTANCE_DEFAULT)
            channel.description = "Notifications and dialogs shown by flows"
            manager.createNotificationChannel(channel)
        }

    }
}

/** Receives clicks and dismissals of flow notifications. */
class NotificationEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(EXTRA_ID, 0)
        when (intent.action) {
            ACTION_CLICKED -> listener?.invoke(id, true)
            ACTION_DISMISSED -> listener?.invoke(id, false)
        }
    }

    companion object {
        const val ACTION_CLICKED = "app.flowpilot.blocks.NOTIFICATION_CLICKED"
        const val ACTION_DISMISSED = "app.flowpilot.blocks.NOTIFICATION_DISMISSED"
        const val EXTRA_ID = "id"

        /** Set by [AndroidNotificationHost]; events before it exists are dropped. */
        @Volatile
        internal var listener: ((Int, Boolean) -> Unit)? = null
    }
}
