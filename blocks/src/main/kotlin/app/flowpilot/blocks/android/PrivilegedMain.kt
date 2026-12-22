package app.flowpilot.blocks.android

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.annotation.Keep
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * FlowPilot's own privileged service without Shizuku (RESEARCH §59): `app_process` runs this as the
 * shell (ADB) or root user, see [ServiceLauncher]. It hands the [PrivilegedService] binder to
 * FlowPilot's [PrivilegedProvider], and again whenever FlowPilot connects to its local port, which
 * the app does after its own process was restarted. The port carries no data.
 */
@Keep
object PrivilegedMain {
    private val token = Binder()

    @JvmStatic
    fun main(args: Array<String>) {
        val uid = Process.myUid()
        if (uid != Process.ROOT_UID && uid != Process.SHELL_UID) {
            System.err.println("must run as shell or root, not $uid")
            exitProcess(1)
        }
        val packageName = args[0]
        val appUid = args[1].toInt()
        var apk = File(args[2])
        @Suppress("DEPRECATION")
        Looper.prepareMainLooper()
        val service = PrivilegedService(null, appUid)
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val hand = { handOver(packageName, appUid / USER_RANGE, service, server.localPort) }
        thread(name = "handover") {
            var error: Throwable? = null
            val accepted = (1..5).any { attempt ->
                if (attempt > 1) Thread.sleep(1_000)
                runCatching { hand() }.onFailure { error = it }.getOrDefault(false)
            }
            if (!accepted) {
                System.err.println("FlowPilot didn't take the service: ${error?.let(::reason) ?: "refused"}")
                exitProcess(2)
            }
            println("ready")
            var last = SystemClock.elapsedRealtime()
            while (true) {
                runCatching { server.accept().close() }
                // any app can connect; that only makes FlowPilot get the binder it already has
                val wait = last + 500 - SystemClock.elapsedRealtime()
                if (wait > 0) Thread.sleep(wait)
                last = SystemClock.elapsedRealtime()
                runCatching { hand() }.onFailure { System.err.println(reason(it)) }
            }
        }
        thread(isDaemon = true, name = "installed") {
            while (true) {
                Thread.sleep(60_000)
                if (apk.exists()) continue
                // updated (a new path) or uninstalled (none): without FlowPilot there is nothing to serve
                val path = runCatching {
                    ProcessBuilder("pm", "path", "--user", "${appUid / USER_RANGE}", packageName).start().inputStream.bufferedReader().readText()
                }.getOrNull() ?: continue
                apk = File(path.lineSequence().firstOrNull { it.startsWith("package:") }?.removePrefix("package:")?.trim() ?: exitProcess(0))
            }
        }
        Looper.loop()
    }

    private fun reason(e: Throwable): String {
        val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
        return "${cause.javaClass.simpleName}: ${cause.message}"
    }

    /**
     * Calls the provider the way the `content` shell command does: this process isn't an app, so it
     * has no ContentResolver that works. The methods are hidden; their arguments changed over time ⚠.
     */
    @SuppressLint("PrivateApi")
    private fun handOver(packageName: String, userId: Int, service: IBinder, port: Int): Boolean {
        val authority = packageName + PrivilegedProvider.AUTHORITY_SUFFIX
        val manager = Class.forName("android.app.ActivityManagerNative").getDeclaredMethod("getDefault").invoke(null)!!
        val int = Int::class.javaPrimitiveType!!
        val string = String::class.java
        val newer = runCatching { manager.javaClass.getMethod("getContentProviderExternal", string, int, IBinder::class.java, string) }.getOrNull()
        val holder = if (newer != null) {
            newer.invoke(manager, authority, userId, token, null)
        } else {
            manager.javaClass.getMethod("getContentProviderExternal", string, int, IBinder::class.java).invoke(manager, authority, userId, token)
        } ?: error("FlowPilot's provider isn't available")
        try {
            val provider = holder.javaClass.getField("provider").get(holder) ?: error("FlowPilot's provider didn't start")
            val extras = Bundle().apply {
                putBinder(PrivilegedProvider.EXTRA_BINDER, service)
                putInt(PrivilegedProvider.EXTRA_VERSION, PrivilegedProtocol.VERSION)
                putInt(PrivilegedProvider.EXTRA_PORT, port)
            }
            val method = PrivilegedProvider.METHOD
            val bundle = Bundle::class.java
            val type = provider.javaClass
            val answer = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                    type.getMethod("call", AttributionSource::class.java, string, string, string, bundle)
                        .invoke(provider, AttributionSource.Builder(Process.myUid()).setPackageName(SHELL).build(), authority, method, null, extras)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                    type.getMethod("call", string, string, string, string, string, bundle)
                        .invoke(provider, SHELL, null, authority, method, null, extras)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                    type.getMethod("call", string, string, string, string, bundle).invoke(provider, SHELL, authority, method, null, extras)
                else -> type.getMethod("call", string, string, string, bundle).invoke(provider, SHELL, method, null, extras)
            } as Bundle?
            return answer?.getBoolean(PrivilegedProvider.RESULT_ACCEPTED) == true
        } finally {
            // otherwise FlowPilot's process would count as in use for as long as the service runs
            runCatching {
                manager.javaClass.getMethod("removeContentProviderExternalAsUser", string, IBinder::class.java, int)
                    .invoke(manager, authority, token, userId)
            }.recoverCatching {
                // before Android 10
                manager.javaClass.getMethod("removeContentProviderExternal", string, IBinder::class.java).invoke(manager, authority, token)
            }
        }
    }

    private const val SHELL = "com.android.shell"
    private const val USER_RANGE = 100_000
}
