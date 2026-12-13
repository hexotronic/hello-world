package app.flowpilot.blocks.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import android.os.Parcel
import app.flowpilot.blocks.PrivilegedBtOp
import app.flowpilot.blocks.PrivilegedSysOp
import app.flowpilot.blocks.PrivilegedHost
import app.flowpilot.blocks.PrivilegedPermissions
import app.flowpilot.blocks.PrivilegedState
import app.flowpilot.blocks.ShellHost
import app.flowpilot.blocks.ShellResult
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.File
import kotlin.concurrent.thread

/** State of Shizuku and the next step for the user (Settings → Privileges). */
object ShizukuAccess {
    const val PACKAGE = "moe.shizuku.privileged.api"
    private const val REQUEST_CODE = 4711

    fun state(context: Context): PrivilegedState {
        val running = try {
            Shizuku.pingBinder() && !Shizuku.isPreV11()
        } catch (_: Throwable) {
            false
        }
        if (!running) return if (installed(context)) PrivilegedState.NOT_RUNNING else PrivilegedState.NOT_INSTALLED
        return try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) PrivilegedState.READY else PrivilegedState.NO_PERMISSION
        } catch (_: Throwable) {
            PrivilegedState.NOT_RUNNING
        }
    }

    fun installed(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /**
     * The next step: a screen to open (download page, the Shizuku app to start it), or null
     * after asking Shizuku for the permission, which shows its own dialog.
     */
    fun request(context: Context): Intent? = when (state(context)) {
        PrivilegedState.NOT_INSTALLED -> Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/"))
        PrivilegedState.NOT_RUNNING, PrivilegedState.READY -> context.packageManager.getLaunchIntentForPackage(PACKAGE)
        PrivilegedState.NO_PERMISSION -> if (Shizuku.shouldShowRequestPermissionRationale()) {
            // "deny and don't ask again": only Shizuku's own app list can allow it now
            context.packageManager.getLaunchIntentForPackage(PACKAGE)
        } else {
            Shizuku.requestPermission(REQUEST_CODE)
            null
        }
    }
}

/** The privileged service through Shizuku: binds [PrivilegedService] and talks to it (E26). */
class ShizukuPrivilegedHost(private val context: Context) : PrivilegedHost {
    private val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, PrivilegedService::class.java.name))
        .daemon(false)
        .processNameSuffix("privileged")
        .tag("flowpilot-privileged")
        .version(PrivilegedProtocol.VERSION)
        .debuggable(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    private val lock = Mutex()

    @Volatile
    private var binder: IBinder? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            pending?.let { d -> service?.let { d.complete(it) } }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binder = null
        }
    }

    @Volatile
    private var pending: CompletableDeferred<IBinder>? = null

    override fun state(): PrivilegedState = ShizukuAccess.state(context)

    /** The service's binder, starting the service if needed (up to 15 s). */
    private suspend fun service(): IBinder = lock.withLock {
        binder?.takeIf { it.pingBinder() }?.let { return it }
        val state = state()
        if (state != PrivilegedState.READY) throw PrivilegedPermissions.unavailable(state)
        val deferred = CompletableDeferred<IBinder>()
        pending = deferred
        withContext(Dispatchers.Main) { Shizuku.bindUserService(args, connection) }
        val bound = withTimeoutOrNull(15_000) { deferred.await() }
            ?: throw BlockFailure("Privileged service didn't start", "TimeoutException")
        pending = null
        binder = bound
        bound
    }

    private suspend fun <T> transact(code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T): T {
        val target = service()
        return withContext(Dispatchers.IO) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(PrivilegedProtocol.DESCRIPTOR)
                write(data)
                if (!target.transact(code, data, reply, 0)) throw BlockFailure("Privileged service refused the call")
                read(reply)
            } catch (e: android.os.RemoteException) {
                binder = null
                throw BlockFailure("Privileged service stopped", "RemoteException", e)
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }

    override suspend fun exec(command: List<String>, directory: String?): ShellResult = transact(
        PrivilegedProtocol.EXEC,
        { p ->
            p.writeStringArray(command.toTypedArray())
            p.writeString(directory)
        },
        { r -> ShellResult(r.readInt(), r.readString().orEmpty(), r.readString().orEmpty()) },
    )

    override suspend fun bluetooth(op: PrivilegedBtOp, profile: Int, address: String?, flag: Boolean): Boolean = transact(
        PrivilegedProtocol.BLUETOOTH,
        { p ->
            p.writeInt(op.code)
            p.writeInt(profile)
            p.writeString(address)
            p.writeInt(if (flag) 1 else 0)
        },
        { r ->
            when (r.readInt()) {
                1 -> true
                0 -> false
                else -> throw BlockFailure(r.readString() ?: "Privileged Bluetooth call failed", "SecurityException")
            }
        },
    )

    override suspend fun system(op: PrivilegedSysOp, arg: String, flag: Int) {
        systemResult(op, arg, flag)
    }

    override suspend fun systemResult(op: PrivilegedSysOp, arg: String, flag: Int): String? = transact(
        PrivilegedProtocol.SYSTEM,
        { p ->
            p.writeInt(op.code)
            p.writeString(arg)
            p.writeInt(flag)
        },
        { r ->
            if (r.readInt() != 1) throw BlockFailure(r.readString() ?: "Privileged call failed", "SecurityException")
            // services of protocol 5+ add the call's answer
            if (r.dataAvail() > 0) r.readString() else null
        },
    )
}

/** Shell command as FlowPilot's own user. */
class AndroidShellHost : ShellHost {
    override suspend fun exec(command: List<String>, directory: String?): ShellResult = withContext(Dispatchers.IO) {
        try {
            val builder = ProcessBuilder(command)
            directory?.let { File(it) }?.takeIf { it.isDirectory }?.let { builder.directory(it) }
            val process = builder.start()
            var error = ""
            val reader = thread(name = "shell-stderr") { error = process.errorStream.bufferedReader().use { it.readText() } }
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val exit = process.waitFor()
            reader.join()
            ShellResult(exit, output, error)
        } catch (e: java.io.IOException) {
            throw BlockFailure(e.message ?: "Command failed", "IOException", e)
        }
    }
}
