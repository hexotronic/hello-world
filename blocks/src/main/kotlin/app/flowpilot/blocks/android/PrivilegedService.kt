package app.flowpilot.blocks.android

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Binder
import android.os.Build
import android.os.Looper
import android.os.Parcel
import app.flowpilot.blocks.PrivilegedBtOp
import app.flowpilot.blocks.PrivilegedSysOp
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** Transaction codes and layout between [ShizukuPrivilegedHost] and [PrivilegedService]. */
internal object PrivilegedProtocol {
    const val DESCRIPTOR = "app.flowpilot.privileged"

    /** In: string[] command, string directory (nullable). Out: int exit code, string stdout, string stderr. */
    const val EXEC = 1

    /** In: int op, int profile, string address (nullable), int flag. Out: int 1/0, or -1 + string message. */
    const val BLUETOOTH = 2

    /** In: int op, string arg, int flag. Out: int 1, or -1 + string message. */
    const val SYSTEM = 3

    /** Shizuku's code for destroying a user service (README: 16777115). */
    const val DESTROY = 16777115

    /** Raise when the service's code changes, so Shizuku starts the new one. */
    const val VERSION = 3

    /** Most output kept per stream. */
    const val MAX_OUTPUT = 1 shl 20
}

/**
 * The privileged service: Shizuku starts it in its own process as the shell (ADB) or root user
 * and hands its binder to FlowPilot (Shizuku "UserService"). It runs commands and the Bluetooth
 * calls Android reserves for privileged callers (RESEARCH §19). Shizuku first tries the
 * constructor with a Context, hence the overloads.
 */
class PrivilegedService @JvmOverloads constructor(private val context: Context? = null) : Binder() {
    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("L") }
        }
        ensureMainLooper()
    }

    private companion object {
        /** Profile proxies call back on the main looper; run one if the process has none. */
        fun ensureMainLooper() {
            if (Looper.getMainLooper() != null) return
            val ready = CountDownLatch(1)
            thread(isDaemon = true, name = "privileged-main") {
                Looper.prepareMainLooper()
                ready.countDown()
                Looper.loop()
            }
            ready.await(2, TimeUnit.SECONDS)
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            PrivilegedProtocol.DESTROY -> exitProcess(0)
            PrivilegedProtocol.EXEC -> {
                data.enforceInterface(PrivilegedProtocol.DESCRIPTOR)
                val command = data.createStringArray().orEmpty().toList()
                val directory = data.readString()
                val (exit, out, err) = exec(command, directory)
                reply?.writeInt(exit)
                reply?.writeString(out)
                reply?.writeString(err)
                return true
            }
            PrivilegedProtocol.BLUETOOTH -> {
                data.enforceInterface(PrivilegedProtocol.DESCRIPTOR)
                val op = PrivilegedBtOp.of(data.readInt())
                val profile = data.readInt()
                val address = data.readString()
                val flag = data.readInt() != 0
                try {
                    val ok = op != null && PrivilegedBluetooth(context).run(op, profile, address, flag)
                    reply?.writeInt(if (ok) 1 else 0)
                } catch (e: Throwable) {
                    val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                    reply?.writeInt(-1)
                    reply?.writeString("${cause.javaClass.simpleName}: ${cause.message}")
                }
                return true
            }
            PrivilegedProtocol.SYSTEM -> {
                data.enforceInterface(PrivilegedProtocol.DESCRIPTOR)
                val op = PrivilegedSysOp.of(data.readInt())
                val arg = data.readString().orEmpty()
                val flag = data.readInt()
                try {
                    when (op) {
                        PrivilegedSysOp.SET_LOCALES -> PrivilegedSystem.setLocales(arg)
                        PrivilegedSysOp.SET_LIVE_WALLPAPER -> PrivilegedSystem.setLiveWallpaper(context, arg, flag)
                        PrivilegedSysOp.ATTENTION_LIGHT -> PrivilegedSystem.attentionLight(flag == 1, arg.toLong().toInt())
                        null -> error("Unknown call")
                    }
                    reply?.writeInt(1)
                } catch (e: Throwable) {
                    val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                    reply?.writeInt(-1)
                    reply?.writeString("${cause.javaClass.simpleName}: ${cause.message}")
                }
                return true
            }
        }
        return super.onTransact(code, data, reply, flags)
    }

    private fun exec(command: List<String>, directory: String?): Triple<Int, String, String> = try {
        val builder = ProcessBuilder(command)
        directory?.let { File(it) }?.takeIf { it.isDirectory }?.let { builder.directory(it) }
        val process = builder.start()
        var error = ""
        val errReader = thread { error = process.errorStream.readLimited() }
        val output = process.inputStream.readLimited()
        val exit = process.waitFor()
        errReader.join()
        Triple(exit, output, error)
    } catch (e: Exception) {
        Triple(-1, "", "${e.javaClass.simpleName}: ${e.message}")
    }

    private fun InputStream.readLimited(): String = use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() < PrivilegedProtocol.MAX_OUTPUT) out.write(buffer, 0, minOf(n, PrivilegedProtocol.MAX_OUTPUT - out.size()))
        }
        out.toString(Charsets.UTF_8.name())
    }
}

/**
 * Bluetooth calls inside the privileged process. The adapter takes its identity from the process
 * user (shell), which holds BLUETOOTH_PRIVILEGED; hidden methods are reached by reflection.
 */
@SuppressLint("MissingPermission")
internal class PrivilegedBluetooth(private val context: Context?) {
    @Suppress("DEPRECATION")
    private val adapter: BluetoothAdapter = BluetoothAdapter.getDefaultAdapter() ?: error("Bluetooth not available")

    fun run(op: PrivilegedBtOp, profile: Int, address: String?, flag: Boolean): Boolean {
        val device = address?.let { adapter.getRemoteDevice(it.uppercase()) }
        return when (op) {
            PrivilegedBtOp.SET_ENABLED -> @Suppress("DEPRECATION") if (flag) adapter.enable() else adapter.disable()
            PrivilegedBtOp.REMOVE_BOND -> call(requireNotNull(device), "removeBond") == true
            PrivilegedBtOp.CONNECT -> withProxy(profile) { proxy ->
                val d = requireNotNull(device)
                // older stacks: connect(device); newer: allowing the connection makes the stack connect
                runCatching { call(proxy, "connect", d) == true }.getOrDefault(false) ||
                    call(proxy, "setConnectionPolicy", d, POLICY_ALLOWED) == true
            }
            PrivilegedBtOp.DISCONNECT -> withProxy(profile) { proxy -> call(proxy, "disconnect", requireNotNull(device)) == true }
            PrivilegedBtOp.SET_ACTIVE, PrivilegedBtOp.CLEAR_ACTIVE -> setActive(if (op == PrivilegedBtOp.SET_ACTIVE) device else null, profile)
            PrivilegedBtOp.TETHERING_ON -> withProxy(PAN) { proxy -> call(proxy, "isTetheringOn") == true }
            PrivilegedBtOp.SET_TETHERING -> withProxy(PAN) { proxy ->
                call(proxy, "setBluetoothTethering", flag)
                true
            }
        }
    }

    private fun setActive(device: BluetoothDevice?, profile: Int): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // BluetoothAdapter.ACTIVE_DEVICE_AUDIO / _PHONE_CALL / _ALL
            val which = when (profile) {
                BluetoothProfile.A2DP -> 0
                BluetoothProfile.HEADSET -> 1
                else -> 2
            }
            return if (device == null) call(adapter, "removeActiveDevice", which) == true else call(adapter, "setActiveDevice", device, which) == true
        }
        return withProxy(profile) { proxy -> callNullable(proxy, "setActiveDevice", BluetoothDevice::class.java, device) == true }
    }

    /** The proxy of [profile]; waits up to 5 s. Callbacks come on the main looper, which Shizuku runs. */
    private fun <T> withProxy(profile: Int, action: (BluetoothProfile) -> T): T {
        val latch = CountDownLatch(1)
        var proxy: BluetoothProfile? = null
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(p: Int, service: BluetoothProfile) {
                proxy = service
                latch.countDown()
            }

            override fun onServiceDisconnected(p: Int) = Unit
        }
        val ctx = context ?: systemContext()
        check(adapter.getProfileProxy(ctx, listener, profile)) { "No proxy for profile $profile" }
        check(latch.await(5, TimeUnit.SECONDS)) { "Profile $profile didn't connect" }
        val p = proxy!!
        try {
            return action(p)
        } finally {
            adapter.closeProfileProxy(profile, p)
        }
    }

    /** The system context of this process (no app context exists in a Shizuku process). */
    private fun systemContext(): Context {
        val activityThread = Class.forName("android.app.ActivityThread")
        val thread = activityThread.getMethod("systemMain").invoke(null)
        return activityThread.getMethod("getSystemContext").invoke(thread) as Context
    }

    private fun call(target: Any, name: String, vararg args: Any): Any? {
        val method = target.javaClass.methods.firstOrNull { m ->
            m.name == name && m.parameterTypes.size == args.size &&
                m.parameterTypes.zip(args).all { (type, arg) -> type.isInstance(arg) || type.kotlin.javaObjectType.isInstance(arg) }
        } ?: throw NoSuchMethodException("${target.javaClass.simpleName}.$name")
        return method.invoke(target, *args)
    }

    private fun callNullable(target: Any, name: String, type: Class<*>, arg: Any?): Any? =
        target.javaClass.getMethod(name, type).invoke(target, arg)

    private companion object {
        const val PAN = 5
        const val POLICY_ALLOWED = 100
    }
}

/**
 * Framework calls inside the privileged process (RESEARCH §33). The shell user holds
 * CHANGE_CONFIGURATION (system locales, as Settings' language picker does) and, on most devices,
 * SET_WALLPAPER_COMPONENT; hidden methods are reached by reflection.
 */
internal object PrivilegedSystem {
    fun setLocales(tags: String) {
        val locales = android.os.LocaleList.forLanguageTags(tags)
        require(!locales.isEmpty) { "No language" }
        val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
        val config = am.javaClass.getMethod("getConfiguration").invoke(am) as android.content.res.Configuration
        config.setLocales(locales)
        runCatching { android.content.res.Configuration::class.java.getField("userSetLocale").setBoolean(config, true) }
        val withAttribution = am.javaClass.methods.firstOrNull { it.name == "updatePersistentConfigurationWithAttribution" }
        if (withAttribution != null) {
            withAttribution.invoke(am, config, "com.android.shell", null)
        } else {
            am.javaClass.getMethod("updatePersistentConfiguration", android.content.res.Configuration::class.java).invoke(am, config)
        }
    }

    fun setLiveWallpaper(context: Context?, component: String, which: Int) {
        val name = android.content.ComponentName.unflattenFromString(component) ?: error("Invalid component $component")
        val manager = android.app.WallpaperManager.getInstance(context ?: systemContext())
        val withFlags = manager.javaClass.methods.firstOrNull { m ->
            m.name == "setWallpaperComponentWithFlags" && m.parameterTypes.size == 2
        }
        val ok = if (withFlags != null) {
            withFlags.invoke(manager, name, which)
        } else {
            check(which and 2 == 0) { "A live lock screen wallpaper needs Android 14" }
            manager.javaClass.getMethod("setWallpaperComponent", android.content.ComponentName::class.java).invoke(manager, name)
        }
        check(ok != false) { "Android refused the wallpaper" }
    }

    /** IPowerManager.setAttentionLight (hidden; the shell user holds DEVICE_POWER) ⚠. */
    fun attentionLight(on: Boolean, color: Int) {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "power")
            ?: error("No power service")
        val power = Class.forName("android.os.IPowerManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java)
            .invoke(null, binder) ?: error("No power manager")
        val method = power.javaClass.methods.firstOrNull { it.name == "setAttentionLight" && it.parameterTypes.size == 2 }
            ?: error("This Android version has no attention light")
        method.invoke(power, on, color)
    }

    private fun systemContext(): Context {
        val activityThread = Class.forName("android.app.ActivityThread")
        val thread = activityThread.getMethod("systemMain").invoke(null)
        return activityThread.getMethod("getSystemContext").invoke(thread) as Context
    }
}
