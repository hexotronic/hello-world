package app.flowpilot.runtime

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import app.flowpilot.R
import app.flowpilot.blocks.DialogHost
import app.flowpilot.blocks.DialogRequest
import app.flowpilot.blocks.DialogResult
import app.flowpilot.blocks.UiOrigin
import app.flowpilot.blocks.android.AndroidNotificationHost
import app.flowpilot.engine.BlockFailure
import app.flowpilot.ui.dialog.DialogActivity
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** A dialog waiting for an answer. */
data class PendingDialog(val id: Int, val origin: UiOrigin, val request: DialogRequest) {
    internal val answer = CompletableDeferred<DialogResult>()
}

/**
 * Shows the dialogs of flows like Automate (RESEARCH §14): first a notification, tapping it opens
 * [DialogActivity]. With "Show window" and the "appear on top" privilege the window opens at once;
 * that privilege also allows the start from the background (Android 10+).
 * Dismissing the notification cancels the dialog; a stopped fiber closes notification and window.
 */
@Singleton
class DialogController @Inject constructor(
    @param:ApplicationContext private val context: Context,
) : DialogHost {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val nextId = AtomicInteger(1)
    private val _pending = MutableStateFlow<Map<Int, PendingDialog>>(emptyMap())

    /** Dialogs waiting for an answer, by id; [DialogActivity] closes when its id disappears. */
    val pending: StateFlow<Map<Int, PendingDialog>> = _pending.asStateFlow()

    override suspend fun show(origin: UiOrigin, request: DialogRequest, channel: String?, showWindow: Boolean): DialogResult {
        val window = showWindow && canShowWindow()
        if (!window && !manager.areNotificationsEnabled()) {
            throw BlockFailure("Notifications are disabled, so the dialog cannot be shown", "NotificationsDisabled")
        }
        val dialog = PendingDialog(nextId.getAndIncrement(), origin, request)
        _pending.update { it + (dialog.id to dialog) }
        try {
            notify(dialog, channel)
            if (window) context.startActivity(windowIntent(dialog.id))
            return dialog.answer.await()
        } finally {
            _pending.update { it - dialog.id }
            manager.cancel(notificationId(dialog.id))
        }
    }

    /** Called by the dialog window or the notification. */
    fun answer(id: Int, result: DialogResult) {
        _pending.value[id]?.answer?.complete(result)
    }

    fun canShowWindow(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(context)

    private fun notify(dialog: PendingDialog, channel: String?) {
        AndroidNotificationHost.ensureFlowChannel(context)
        val channelId = channel?.takeIf { manager.getNotificationChannel(it) != null } ?: AndroidNotificationHost.FLOW_CHANNEL
        val open = PendingIntent.getActivity(
            context, dialog.id, windowIntent(dialog.id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismiss = PendingIntent.getBroadcast(
            context, dialog.id,
            Intent(context, DialogDismissReceiver::class.java).putExtra(EXTRA_ID, dialog.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_flowpilot)
            .setContentTitle(dialog.request.title ?: dialog.origin.flowTitle)
            .setContentText(context.getString(R.string.dialog_tap_to_respond))
            .setSubText(dialog.origin.flowTitle)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setDeleteIntent(dismiss)
            .setOnlyAlertOnce(true)
            .build()
        manager.notify(notificationId(dialog.id), notification)
    }

    private fun windowIntent(id: Int) = Intent(context, DialogActivity::class.java)
        .setData(Uri.parse("flowpilot-dialog:$id"))
        .putExtra(EXTRA_ID, id)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    companion object {
        const val EXTRA_ID = "dialog_id"

        /** Below the ids of Notification show (bit 30) and above the engine's own. */
        private const val NOTIFICATION_BASE = 0x20000000

        fun notificationId(id: Int) = NOTIFICATION_BASE + id
    }
}

/** The dialog notification was swiped away: the dialog counts as cancelled. */
@AndroidEntryPoint
class DialogDismissReceiver : BroadcastReceiver() {
    @Inject lateinit var dialogs: DialogController

    override fun onReceive(context: Context, intent: Intent) {
        dialogs.answer(intent.getIntExtra(DialogController.EXTRA_ID, 0), DialogResult.Cancelled)
    }
}
