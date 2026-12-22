package app.flowpilot.runtime

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import app.flowpilot.R
import app.flowpilot.blocks.PrivilegedHost
import app.flowpilot.blocks.ShellHosts
import app.flowpilot.blocks.android.OwnPrivilegedService
import app.flowpilot.blocks.android.WirelessAdb
import app.flowpilot.engine.BlockFailure
import app.flowpilot.ui.privileged.PrivilegedSetupActivity
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/** What the set-up of the privileged service is doing. */
sealed interface SetupStep {
    data object Idle : SetupStep
    data object Pairing : SetupStep
    data object Starting : SetupStep
    data class Failed(val message: String) : SetupStep
}

/** What the user typed as pairing code: the six digits, and the port if the search doesn't find it. */
data class PairingInput(val code: String, val port: Int?) {
    companion object {
        /** Reads "123456", "37155 123456" or "192.168.0.5:37155 123456"; null if there is no code. */
        fun parse(text: String): PairingInput? {
            val words = text.trim().split(Regex("[\\s,;]+"))
            val code = words.last().takeIf { it.length == 6 && it.all(Char::isDigit) } ?: return null
            if (words.size == 1) return PairingInput(code, null)
            val port = words[words.size - 2].substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return PairingInput(code, port)
        }
    }
}

/**
 * Sets up and starts FlowPilot's own privileged service (RESEARCH §59): pairing with this device's
 * wireless debugging, starting through it or with root, and starting again after a restart.
 */
@Singleton
class PrivilegedSetup @Inject constructor(
    @param:ApplicationContext private val context: Context,
    shells: ShellHosts,
) {
    private val privileged: PrivilegedHost = shells.privileged
    private val wireless = WirelessAdb(context)
    private val prefs = context.getSharedPreferences("privileged_setup", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val busy = Mutex()

    private val _step = MutableStateFlow<SetupStep>(SetupStep.Idle)
    val step: StateFlow<SetupStep> = _step.asStateFlow()

    private val _paired = MutableStateFlow(wireless.paired)
    val paired: StateFlow<Boolean> = _paired.asStateFlow()

    private val _autoStart = MutableStateFlow(prefs.getBoolean(KEY_AUTO_START, false))
    val autoStart: StateFlow<Boolean> = _autoStart.asStateFlow()

    fun computerCommand(): String = "adb shell \"${WirelessAdb.command(context)}\""

    /** Pairs with the typed code and then starts the service; reports in [step]. Returns after pairing. */
    suspend fun pair(input: PairingInput): Boolean {
        val done = run(SetupStep.Pairing) { wireless.pair(input.code, input.port) }
        _paired.value = wireless.paired
        if (done) start()
        return done
    }

    fun start() {
        scope.launch { run(SetupStep.Starting) { wireless.startService() } }
    }

    fun startWithRoot() {
        scope.launch { run(SetupStep.Starting) { wireless.startWithRoot() } }
    }

    fun stop() = OwnPrivilegedService.stop()

    /**
     * "Start after a restart": lets the service grant FlowPilot WRITE_SECURE_SETTINGS, with which it
     * can switch wireless debugging on again. The permission stays when this is switched off.
     */
    fun setAutoStart(value: Boolean) {
        scope.launch {
            val done = !value || canSwitchDebugging() || run(SetupStep.Starting) {
                val result = privileged.exec(listOf("pm", "grant", context.packageName, Manifest.permission.WRITE_SECURE_SETTINGS))
                if (!canSwitchDebugging()) {
                    throw BlockFailure("Android refused the permission: ${result.error.ifBlank { result.output }.trim().take(200)}", "SecurityException")
                }
            }
            if (done) {
                prefs.edit().putBoolean(KEY_AUTO_START, value).apply()
                _autoStart.value = value
            }
        }
    }

    /** At the app's start: brings the service back if the user wants that and it isn't running. */
    fun restore() {
        if (!autoStart.value || !wireless.paired) return
        scope.launch(Dispatchers.IO) {
            if (OwnPrivilegedService.awaitBinder() != null || !canSwitchDebugging()) return@launch
            // wireless debugging only works in a Wi-Fi network
            if (withTimeoutOrNull(WIFI_WAIT_MILLIS) { awaitWifi() } == null) return@launch
            try {
                if (Settings.Global.getInt(context.contentResolver, ADB_WIFI, 0) != 1) Settings.Global.putInt(context.contentResolver, ADB_WIFI, 1)
            } catch (e: SecurityException) {
                Log.w(TAG, "Wireless debugging not switched on", e)
                return@launch
            }
            run(SetupStep.Starting) { wireless.startService(searchMillis = 20_000) }
        }
    }

    private fun canSwitchDebugging() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private suspend fun awaitWifi(): Unit = suspendCancellableCoroutine { cont ->
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runCatching { manager.unregisterNetworkCallback(this) }
                if (cont.isActive) cont.resume(Unit)
            }
        }
        manager.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback)
        cont.invokeOnCancellation { runCatching { manager.unregisterNetworkCallback(callback) } }
    }

    /** One action at a time; true if it succeeded. */
    private suspend fun run(step: SetupStep, action: suspend () -> Unit): Boolean {
        if (!busy.tryLock()) return false
        return try {
            _step.value = step
            withContext(Dispatchers.IO) { action() }
            _step.value = SetupStep.Idle
            true
        } catch (e: CancellationException) {
            _step.value = SetupStep.Idle
            throw e
        } catch (e: Exception) {
            _step.value = SetupStep.Failed(e.message ?: e.javaClass.simpleName)
            false
        } finally {
            busy.unlock()
        }
    }

    /**
     * Android closes its dialog with the code when the user leaves it, so the code is typed into a
     * notification, which can be pulled down over the dialog.
     */
    fun showCodeNotification(error: String? = null) {
        val input = RemoteInput.Builder(KEY_CODE).setLabel(context.getString(R.string.privileged_code_hint)).build()
        val reply = PendingIntent.getBroadcast(
            context, 0, Intent(context, PairingCodeReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0,
        )
        val action = NotificationCompat.Action.Builder(0, context.getString(R.string.privileged_code_enter), reply)
            .addRemoteInput(input).setAllowGeneratedReplies(false).build()
        post(error ?: context.getString(R.string.privileged_code_text)) { addAction(action).setOngoing(error == null) }
    }

    fun showResult(text: String) = post(text) { setAutoCancel(true).setTimeoutAfter(30_000) }

    fun hideNotification() = NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)

    private fun post(text: String, more: NotificationCompat.Builder.() -> NotificationCompat.Builder) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.privileged_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, PrivilegedSetupActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification: Notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_flowpilot)
            .setContentTitle(context.getString(R.string.privileged_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .more()
            .build()
        // without the permission nothing is shown; the setup screen has fields for the code as well
        manager.notify(NOTIFICATION_ID, notification)
    }

    companion object {
        private const val TAG = "FlowPilot"
        private const val KEY_AUTO_START = "auto_start"
        private const val CHANNEL = "privileged_setup"
        private const val NOTIFICATION_ID = 59
        private const val WIFI_WAIT_MILLIS = 120_000L
        const val KEY_CODE = "code"

        /** Settings.Global.ADB_WIFI_ENABLED, a hidden constant. */
        const val ADB_WIFI = "adb_wifi_enabled"
    }
}

/** The pairing code typed into the notification. */
@AndroidEntryPoint
class PairingCodeReceiver : BroadcastReceiver() {
    @Inject lateinit var setup: PrivilegedSetup

    override fun onReceive(context: Context, intent: Intent) {
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(PrivilegedSetup.KEY_CODE)?.toString() ?: return
        val input = PairingInput.parse(text)
        if (input == null) {
            setup.showCodeNotification(context.getString(R.string.privileged_code_invalid))
            return
        }
        setup.showResult(context.getString(R.string.privileged_pairing))
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                // Android gives a receiver about 10 seconds
                val paired = withTimeoutOrNull(9_000) { setup.pair(input) }
                if (paired == true) {
                    setup.showResult(context.getString(R.string.privileged_paired))
                } else {
                    val reason = (setup.step.value as? SetupStep.Failed)?.message ?: context.getString(R.string.privileged_timeout)
                    setup.showCodeNotification(reason)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
