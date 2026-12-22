package app.flowpilot.blocks.android

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.util.Log
import app.flowpilot.blocks.PrivilegedState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The connection to FlowPilot's own privileged service ([PrivilegedMain]) in this process. */
object OwnPrivilegedService {
    enum class User { SHELL, ROOT }

    private const val TAG = "FlowPilot"
    private const val FILE = "privileged_service"
    private const val KEY_PORT = "port"

    @Volatile
    private var binder: IBinder? = null
    private val _user = MutableStateFlow<User?>(null)

    /** The user the service runs as; null while it isn't connected. */
    val user: StateFlow<User?> = _user.asStateFlow()

    /** Open until a service that was running before this process started had time to answer. */
    private val firstContact = CountDownLatch(1)

    fun binder(): IBinder? = binder?.takeIf { it.isBinderAlive }

    /** Like [binder], but right after the app's start waits a moment for a running service; not on the main thread. */
    fun awaitBinder(): IBinder? {
        if (Looper.myLooper() != Looper.getMainLooper()) firstContact.await(2, TimeUnit.SECONDS)
        return binder()
    }

    /** Asks a service of an earlier app process for its binder. */
    fun reconnect(context: Context) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        thread(isDaemon = true, name = "privileged-reconnect") {
            val port = prefs.getInt(KEY_PORT, 0)
            val running = port != 0 && runCatching { Socket(InetAddress.getByName("127.0.0.1"), port).close() }.isSuccess
            if (running) firstContact.await(2, TimeUnit.SECONDS)
            firstContact.countDown()
        }
    }

    /** Takes the binder from the service; false if it is of another FlowPilot version, which is then ended. */
    internal fun accept(context: Context, service: IBinder, version: Int, port: Int, uid: Int): Boolean {
        if (version != PrivilegedProtocol.VERSION) {
            end(service)
            return false
        }
        val old = binder
        try {
            service.linkToDeath({ if (binder === service) forget() }, 0)
        } catch (_: android.os.RemoteException) {
            return false
        }
        binder = service
        _user.value = if (uid == Process.ROOT_UID) User.ROOT else User.SHELL
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt(KEY_PORT, port).apply()
        firstContact.countDown()
        if (old != null && old != service) end(old)
        return true
    }

    /** Ends the service. */
    fun stop() {
        val service = binder
        forget()
        service?.let(::end)
    }

    private fun forget() {
        binder = null
        _user.value = null
    }

    private fun end(service: IBinder) {
        val data = Parcel.obtain()
        try {
            service.transact(PrivilegedProtocol.DESTROY, data, null, IBinder.FLAG_ONEWAY)
        } catch (e: android.os.RemoteException) {
            Log.d(TAG, "Privileged service was gone already", e)
        } finally {
            data.recycle()
        }
    }
}

/**
 * Receives the binder of [PrivilegedMain]. Exported, since the service runs as another user, but only
 * the shell and root get in: the permission in the manifest and the check of the caller's uid.
 */
class PrivilegedProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        context?.let(OwnPrivilegedService::reconnect)
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val uid = Binder.getCallingUid()
        if (uid != Process.ROOT_UID && uid != Process.SHELL_UID) throw SecurityException("Only for FlowPilot's privileged service")
        val binder = extras?.getBinder(EXTRA_BINDER)
        if (method != METHOD || binder == null) return null
        val accepted = OwnPrivilegedService.accept(requireNotNull(context), binder, extras.getInt(EXTRA_VERSION), extras.getInt(EXTRA_PORT), uid)
        return Bundle().apply { putBoolean(RESULT_ACCEPTED, accepted) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    internal companion object {
        const val AUTHORITY_SUFFIX = ".privileged"
        const val METHOD = "service"
        const val EXTRA_BINDER = "binder"
        const val EXTRA_VERSION = "version"
        const val EXTRA_PORT = "port"
        const val RESULT_ACCEPTED = "accepted"
    }
}

/** FlowPilot's own service if it runs, otherwise Shizuku if the user has set that up. */
class FlowPilotPrivilegedHost(context: Context) : BinderPrivilegedHost() {
    private val shizuku = ShizukuPrivilegedHost(context)

    override fun state(): PrivilegedState =
        if (OwnPrivilegedService.awaitBinder() != null) PrivilegedState.READY else shizuku.state()

    override suspend fun service(): IBinder = OwnPrivilegedService.awaitBinder() ?: shizuku.service()

    override fun lost() = shizuku.lost()
}
