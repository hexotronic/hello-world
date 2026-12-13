package app.flowpilot.blocks.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.annotation.DrawableRes
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import app.flowpilot.blocks.InterfaceContent
import app.flowpilot.blocks.InterfaceHub
import app.flowpilot.blocks.LayoutNode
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
    private val actionWaits = ConcurrentHashMap<Int, CompletableDeferred<Int?>>()
    private val shown = ConcurrentHashMap<Int, Pair<UiOrigin, NotificationSpec>>()

    init {
        ensureFlowChannel(context)
        current = this
        NotificationEventReceiver.listener = { id, clicked ->
            responses.remove(id)?.complete(clicked)
            val spec = shown[id]?.second
            // a dismissed (or auto-cancelled) notification takes its custom layouts along
            if (!clicked || spec?.keepOnClick == false) spec?.interfaceUri?.let { InterfaceHub.shared.dismissIfShown(it) }
            if (!clicked) {
                shown.remove(id)
                actionWaits.remove(id)?.complete(null)
            }
        }
        NotificationEventReceiver.actionListener = { id, index -> actionWaits.remove(id)?.complete(index) }
    }

    /** Interface layout update? on a notification's interface URI: posts it again with [layout]. */
    internal fun updateInterface(id: Int, layout: LayoutNode?): Boolean {
        val (origin, spec) = shown[id] ?: return false
        if (manager.activeNotifications.none { it.id == id }) {
            shown.remove(id)
            return false
        }
        if (layout == null) return true
        val updated = spec.copy(layouts = spec.layouts.withPrimary(layout))
        notify(id, origin, updated, emptyList())
        shown[id] = origin to updated
        return true
    }

    override fun idFor(fiberUri: String): Int = ID_BASE or (fiberUri.hashCode() and 0x3FFFFFFF)

    override fun post(id: Int, origin: UiOrigin, spec: NotificationSpec) {
        notify(id, origin, spec, emptyList())
        shown[id] = origin to spec
    }

    private fun notify(id: Int, origin: UiOrigin, spec: NotificationSpec, actions: List<String>) {
        if (!manager.areNotificationsEnabled()) {
            throw BlockFailure("Notifications are disabled for FlowPilot", "NotificationsDisabled")
        }
        val channel = spec.channel?.takeIf { manager.getNotificationChannel(it) != null } ?: FLOW_CHANNEL
        val builder = NotificationCompat.Builder(context, channel)
            .setContentTitle(spec.title)
            .setContentText(spec.message)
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
        appearance(builder, spec)
        actions.forEachIndexed { i, label -> builder.addAction(0, label, action(id, i)) }
        val notification = builder.build()
        if (!spec.cancellable && !spec.ongoing) notification.flags = notification.flags or Notification.FLAG_NO_CLEAR
        manager.notify(id, notification)
    }

    /** Icons, picture, person, custom layouts and live update (RESEARCH §43). */
    private fun appearance(builder: NotificationCompat.Builder, spec: NotificationSpec) {
        spec.smallIcon?.let { builder.setSmallIcon(IconCompat.createWithBitmap(AndroidExtraUiHost.loadIcon(context, it, ICON_SIDE))) }
            ?: builder.setSmallIcon(smallIcon)
        spec.largeIcon?.let { builder.setLargeIcon(AndroidExtraUiHost.loadIcon(context, it)) }
        spec.person?.let { uri ->
            val person = Person.Builder().setUri(uri)
            if (uri.startsWith("name:", ignoreCase = true)) person.setName(uri.substring(5))
            builder.addPerson(person.build())
        }
        val layouts = spec.layouts
        when {
            // custom layouts win over picture and text styles
            layouts.any -> {
                val uri = spec.interfaceUri.orEmpty()
                fun views(layout: LayoutNode?) = layout?.let { RemoteViewsBuilder(context, uri, InterfaceContent(it, emptyMap())).build() }
                builder.setStyle(NotificationCompat.DecoratedCustomViewStyle())
                views(layouts.collapsed)?.let(builder::setCustomContentView)
                views(layouts.expanded)?.let(builder::setCustomBigContentView)
                views(layouts.headsUp)?.let(builder::setCustomHeadsUpContentView)
            }
            spec.picture != null -> builder.setStyle(
                NotificationCompat.BigPictureStyle().bigPicture(AndroidExtraUiHost.loadIcon(context, spec.picture, PICTURE_SIDE))
                    .setSummaryText(spec.message),
            )
            spec.message != null -> builder.setStyle(NotificationCompat.BigTextStyle().bigText(spec.message))
        }
        spec.shortCriticalText?.let(builder::setShortCriticalText)
        // a live update needs an ongoing notification with a title and without custom layouts
        if (Build.VERSION.SDK_INT >= LIVE_UPDATES && spec.ongoing && spec.title != null && !layouts.any) {
            builder.setRequestPromotedOngoing(true)
        }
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
        shown.remove(id)?.second?.interfaceUri?.let { InterfaceHub.shared.dismissIfShown(it) }
        responses.remove(id)?.complete(false)
        actionWaits.remove(id)?.complete(null)
    }

    override suspend fun awaitAction(id: Int, labels: List<String>): Int? {
        val (origin, spec) = shown[id] ?: throw BlockFailure("No notification shown by this fiber", "IllegalStateException")
        if (manager.activeNotifications.none { it.id == id }) {
            shown.remove(id)
            return null
        }
        val wait = CompletableDeferred<Int?>()
        actionWaits.put(id, wait)?.complete(null)
        try {
            notify(id, origin, spec, labels)
            val index = wait.await()
            // the notification stays, without buttons
            if (index != null) notify(id, origin, spec, emptyList())
            return index
        } finally {
            actionWaits.remove(id, wait)
        }
    }

    private fun action(id: Int, index: Int): PendingIntent {
        val intent = Intent(context, NotificationEventReceiver::class.java)
            .setAction(NotificationEventReceiver.ACTION_BUTTON)
            .putExtra(NotificationEventReceiver.EXTRA_ID, id)
            .putExtra(NotificationEventReceiver.EXTRA_INDEX, index)
        return PendingIntent.getBroadcast(
            context, id * 8 + index + 1, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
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
        /** The host the app created; Interface layout update? reaches notifications through it. */
        @Volatile
        internal var current: AndroidNotificationHost? = null
            private set

        private const val ICON_SIDE = 96
        private const val PICTURE_SIDE = 1024
        private const val LIVE_UPDATES = 36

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
            ACTION_BUTTON -> actionListener?.invoke(id, intent.getIntExtra(EXTRA_INDEX, 0))
        }
    }

    companion object {
        const val ACTION_CLICKED = "app.flowpilot.blocks.NOTIFICATION_CLICKED"
        const val ACTION_DISMISSED = "app.flowpilot.blocks.NOTIFICATION_DISMISSED"
        const val ACTION_BUTTON = "app.flowpilot.blocks.NOTIFICATION_BUTTON"
        const val EXTRA_ID = "id"
        const val EXTRA_INDEX = "index"

        /** Set by [AndroidNotificationHost]; events before it exists are dropped. */
        @Volatile
        internal var listener: ((Int, Boolean) -> Unit)? = null

        /** Clicks of action buttons (Notification action): notification id, button index. */
        @Volatile
        internal var actionListener: ((Int, Int) -> Unit)? = null
    }
}
