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
import androidx.annotation.Keep
import app.flowpilot.blocks.PrivilegedBtOp
import app.flowpilot.blocks.PrivilegedSysOp
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** Transaction codes and layout between [BinderPrivilegedHost] and [PrivilegedService]. */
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

    /** Raise when the service's code changes, so the new one is started. */
    const val VERSION = 8

    /** Most output kept per stream. */
    const val MAX_OUTPUT = 1 shl 20
}

/**
 * The privileged service in its own process as the shell (ADB) or root user: [PrivilegedMain] or
 * Shizuku (as a "UserService") starts it and hands its binder to FlowPilot. It runs commands and the Bluetooth
 * calls Android reserves for privileged callers (RESEARCH §19). Shizuku first tries the
 * constructor with a Context, hence the overloads.
 */
@Keep
class PrivilegedService @JvmOverloads constructor(
    private val context: Context? = null,
    /** The only app that may call; -1 = whoever Shizuku gave the binder to. */
    private val appUid: Int = -1,
) : Binder() {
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
        if (appUid != -1 && getCallingUid() != appUid) throw SecurityException("Only for FlowPilot")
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
                    val result: String? = when (op) {
                        PrivilegedSysOp.SET_LOCALES -> PrivilegedSystem.setLocales(arg).let { null }
                        PrivilegedSysOp.SET_LIVE_WALLPAPER -> PrivilegedSystem.setLiveWallpaper(context, arg, flag).let { null }
                        PrivilegedSysOp.ATTENTION_LIGHT -> PrivilegedSystem.attentionLight(flag == 1, arg.toLong().toInt()).let { null }
                        PrivilegedSysOp.TETHERING -> PrivilegedSystem.tethering(context, arg.toInt(), flag == 1).let { null }
                        PrivilegedSysOp.WIFI_CONNECT ->
                            PrivilegedSystem.wifiConnect(context, app.flowpilot.blocks.WifiConnectRequest.decode(arg, flag)).let { null }
                        PrivilegedSysOp.PREFERRED_NETWORK_GET -> PrivilegedTelephony.preferredNetwork(context, arg.toIntOrNull()).toString()
                        PrivilegedSysOp.PREFERRED_NETWORK_SET -> PrivilegedTelephony.setPreferredNetwork(context, arg.toIntOrNull(), flag).let { null }
                        PrivilegedSysOp.SILENCE_RINGER -> PrivilegedTelephony.silenceRinger(context).let { null }
                        PrivilegedSysOp.SUBSCRIPTION_DEFAULT -> PrivilegedTelephony.setDefaultSubscription(context, arg, flag).let { null }
                        PrivilegedSysOp.SUBSCRIPTION_ENABLED ->
                            PrivilegedTelephony.setSubscriptionEnabled(context, arg.toInt(), flag == 1).let { null }
                        PrivilegedSysOp.APP_NOTIFICATIONS_GET,
                        PrivilegedSysOp.APP_NOTIFICATIONS_SET,
                        PrivilegedSysOp.NOTIFICATION_PRIORITY_GET,
                        PrivilegedSysOp.NOTIFICATION_PRIORITY_SET,
                        PrivilegedSysOp.NOTIFICATION_VISIBILITY_GET,
                        PrivilegedSysOp.NOTIFICATION_VISIBILITY_SET,
                        -> PrivilegedApps.notifications(context, op, arg, flag)
                        PrivilegedSysOp.QUIET_MODE -> PrivilegedApps.quietMode(context, arg.toInt(), flag)
                        PrivilegedSysOp.DISPLAY_POWER -> PrivilegedDisplay.setPowerMode(arg.toLongOrNull(), flag).let { null }
                        null -> error("Unknown call")
                    }
                    reply?.writeInt(1)
                    reply?.writeString(result)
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
    /** TetheringManager.startTethering/stopTethering (system API; the shell user holds TETHER_PRIVILEGED) ⚠. */
    fun tethering(context: Context?, type: Int, enable: Boolean) {
        check(android.os.Build.VERSION.SDK_INT >= 30) { "Tethering needs Android 11" }
        val manager = (context ?: systemContext()).getSystemService("tethering") ?: error("No tethering service")
        val managerClass = manager.javaClass
        if (!enable) {
            managerClass.getMethod("stopTethering", Int::class.javaPrimitiveType).invoke(manager, type)
            return
        }
        val builderClass = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
        val builder = builderClass.getConstructor(Int::class.javaPrimitiveType).newInstance(type)
        runCatching { builderClass.getMethod("setExemptFromEntitlementCheck", Boolean::class.javaPrimitiveType).invoke(builder, true) }
        runCatching { builderClass.getMethod("setShouldShowEntitlementUi", Boolean::class.javaPrimitiveType).invoke(builder, false) }
        val request = builderClass.getMethod("build").invoke(builder)!!
        val callbackClass = Class.forName("android.net.TetheringManager\$StartTetheringCallback")
        val result = java.util.concurrent.CompletableFuture<Int>()
        val callback = proxy(callbackClass) { name, args ->
            when (name) {
                "onTetheringStarted" -> result.complete(0)
                "onTetheringFailed" -> result.complete(args?.firstOrNull() as? Int ?: -1)
            }
        }
        val start = managerClass.methods.first { it.name == "startTethering" && it.parameterTypes.size == 3 && it.parameterTypes[0] == request.javaClass }
        start.invoke(manager, request, java.util.concurrent.Executor { it.run() }, callback)
        val code = result.get(15, java.util.concurrent.TimeUnit.SECONDS)
        check(code == 0) { "Android refused tethering (error $code)" }
    }

    /**
     * Connects like `cmd wifi connect-network` does (WifiManager.connect, system API): a saved network
     * by SSID/BSSID, or a new one when a password is given or adding is allowed ⚠.
     */
    @Suppress("DEPRECATION")
    fun wifiConnect(context: Context?, request: app.flowpilot.blocks.WifiConnectRequest) {
        val wifi = (context ?: systemContext()).getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        val managerClass = wifi.javaClass
        if (request.ssid == null && request.bssid == null) {
            // any network: Wi-Fi on, Android picks the strongest saved one
            wifi.javaClass.getMethod("setWifiEnabled", Boolean::class.javaPrimitiveType).invoke(wifi, true)
            runCatching { managerClass.getMethod("reconnect").invoke(wifi) }
            return
        }
        @Suppress("UNCHECKED_CAST")
        val saved = (runCatching { managerClass.getMethod("getPrivilegedConfiguredNetworks").invoke(wifi) }.getOrNull()
            ?: wifi.configuredNetworks) as List<android.net.wifi.WifiConfiguration>
        val match = saved.firstOrNull { config ->
            (request.ssid == null || app.flowpilot.blocks.WifiConnectRequest.unquote(config.SSID) == request.ssid) &&
                (request.bssid == null || config.BSSID == null || config.BSSID.equals(request.bssid, ignoreCase = true))
        }
        val listenerClass = Class.forName("android.net.wifi.WifiManager\$ActionListener")
        val result = java.util.concurrent.CompletableFuture<Int>()
        val listener = proxy(listenerClass) { name, args ->
            when (name) {
                "onSuccess" -> result.complete(0)
                "onFailure" -> result.complete(args?.firstOrNull() as? Int ?: -1)
            }
        }
        if (match != null && request.password == null) {
            managerClass.getMethod("connect", Int::class.javaPrimitiveType, listenerClass).invoke(wifi, match.networkId, listener)
        } else {
            check(match != null || request.add || request.password != null) { "The network isn't saved" }
            val ssid = request.ssid ?: error("The network name is needed to add a network")
            val config = android.net.wifi.WifiConfiguration().apply {
                SSID = "\"$ssid\""
                request.bssid?.let { BSSID = it }
                if (request.password != null) {
                    preSharedKey = "\"${request.password}\""
                    allowedKeyManagement.set(android.net.wifi.WifiConfiguration.KeyMgmt.WPA_PSK)
                } else {
                    allowedKeyManagement.set(android.net.wifi.WifiConfiguration.KeyMgmt.NONE)
                }
            }
            managerClass.getMethod("connect", android.net.wifi.WifiConfiguration::class.java, listenerClass).invoke(wifi, config, listener)
        }
        val code = result.get(15, java.util.concurrent.TimeUnit.SECONDS)
        check(code == 0) { "Android refused to connect (error $code)" }
        if (request.exclusive) {
            val connected = WifiConnectedId.find(wifi, request.ssid)
            for (config in saved) {
                if (config.networkId != connected) runCatching { wifi.disableNetwork(config.networkId) }
            }
        }
    }

    /** An implementation of the callback interface [type]; [handle] gets method name and arguments. */
    private fun proxy(type: Class<*>, handle: (String, Array<Any?>?) -> Unit): Any =
        java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args?.firstOrNull()
                "toString" -> "FlowPilotCallback"
                else -> {
                    handle(method.name, args)
                    null
                }
            }
        }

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

    /** TetheringManager.startTethering/stopTethering (system API; the shell user holds TETHER_PRIVILEGED) ⚠. */
    fun tethering(context: Context?, type: Int, enable: Boolean) {
        check(android.os.Build.VERSION.SDK_INT >= 30) { "Tethering needs Android 11" }
        val manager = (context ?: systemContext()).getSystemService("tethering") ?: error("No tethering service")
        val managerClass = manager.javaClass
        if (!enable) {
            managerClass.getMethod("stopTethering", Int::class.javaPrimitiveType).invoke(manager, type)
            return
        }
        val builderClass = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
        val builder = builderClass.getConstructor(Int::class.javaPrimitiveType).newInstance(type)
        runCatching { builderClass.getMethod("setExemptFromEntitlementCheck", Boolean::class.javaPrimitiveType).invoke(builder, true) }
        runCatching { builderClass.getMethod("setShouldShowEntitlementUi", Boolean::class.javaPrimitiveType).invoke(builder, false) }
        val request = builderClass.getMethod("build").invoke(builder)!!
        val callbackClass = Class.forName("android.net.TetheringManager\$StartTetheringCallback")
        val result = java.util.concurrent.CompletableFuture<Int>()
        val callback = proxy(callbackClass) { name, args ->
            when (name) {
                "onTetheringStarted" -> result.complete(0)
                "onTetheringFailed" -> result.complete(args?.firstOrNull() as? Int ?: -1)
            }
        }
        val start = managerClass.methods.first { it.name == "startTethering" && it.parameterTypes.size == 3 && it.parameterTypes[0] == request.javaClass }
        start.invoke(manager, request, java.util.concurrent.Executor { it.run() }, callback)
        val code = result.get(15, java.util.concurrent.TimeUnit.SECONDS)
        check(code == 0) { "Android refused tethering (error $code)" }
    }

    /**
     * Connects like `cmd wifi connect-network` does (WifiManager.connect, system API): a saved network
     * by SSID/BSSID, or a new one when a password is given or adding is allowed ⚠.
     */
    @Suppress("DEPRECATION")
    fun wifiConnect(context: Context?, request: app.flowpilot.blocks.WifiConnectRequest) {
        val wifi = (context ?: systemContext()).getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        val managerClass = wifi.javaClass
        if (request.ssid == null && request.bssid == null) {
            // any network: Wi-Fi on, Android picks the strongest saved one
            wifi.javaClass.getMethod("setWifiEnabled", Boolean::class.javaPrimitiveType).invoke(wifi, true)
            runCatching { managerClass.getMethod("reconnect").invoke(wifi) }
            return
        }
        @Suppress("UNCHECKED_CAST")
        val saved = (runCatching { managerClass.getMethod("getPrivilegedConfiguredNetworks").invoke(wifi) }.getOrNull()
            ?: wifi.configuredNetworks) as List<android.net.wifi.WifiConfiguration>
        val match = saved.firstOrNull { config ->
            (request.ssid == null || app.flowpilot.blocks.WifiConnectRequest.unquote(config.SSID) == request.ssid) &&
                (request.bssid == null || config.BSSID == null || config.BSSID.equals(request.bssid, ignoreCase = true))
        }
        val listenerClass = Class.forName("android.net.wifi.WifiManager\$ActionListener")
        val result = java.util.concurrent.CompletableFuture<Int>()
        val listener = proxy(listenerClass) { name, args ->
            when (name) {
                "onSuccess" -> result.complete(0)
                "onFailure" -> result.complete(args?.firstOrNull() as? Int ?: -1)
            }
        }
        if (match != null && request.password == null) {
            managerClass.getMethod("connect", Int::class.javaPrimitiveType, listenerClass).invoke(wifi, match.networkId, listener)
        } else {
            check(match != null || request.add || request.password != null) { "The network isn't saved" }
            val ssid = request.ssid ?: error("The network name is needed to add a network")
            val config = android.net.wifi.WifiConfiguration().apply {
                SSID = "\"$ssid\""
                request.bssid?.let { BSSID = it }
                if (request.password != null) {
                    preSharedKey = "\"${request.password}\""
                    allowedKeyManagement.set(android.net.wifi.WifiConfiguration.KeyMgmt.WPA_PSK)
                } else {
                    allowedKeyManagement.set(android.net.wifi.WifiConfiguration.KeyMgmt.NONE)
                }
            }
            managerClass.getMethod("connect", android.net.wifi.WifiConfiguration::class.java, listenerClass).invoke(wifi, config, listener)
        }
        val code = result.get(15, java.util.concurrent.TimeUnit.SECONDS)
        check(code == 0) { "Android refused to connect (error $code)" }
        if (request.exclusive) {
            val connected = WifiConnectedId.find(wifi, request.ssid)
            for (config in saved) {
                if (config.networkId != connected) runCatching { wifi.disableNetwork(config.networkId) }
            }
        }
    }

    /** An implementation of the callback interface [type]; [handle] gets method name and arguments. */
    private fun proxy(type: Class<*>, handle: (String, Array<Any?>?) -> Unit): Any =
        java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args?.firstOrNull()
                "toString" -> "FlowPilotCallback"
                else -> {
                    handle(method.name, args)
                    null
                }
            }
        }

    internal fun systemContext(): Context {
        val activityThread = Class.forName("android.app.ActivityThread")
        val thread = activityThread.getMethod("systemMain").invoke(null)
        return activityThread.getMethod("getSystemContext").invoke(thread) as Context
    }
}

/** The network id of a saved network by SSID, for Exclusive. */
private object WifiConnectedId {
    @Suppress("DEPRECATION")
    fun find(wifi: android.net.wifi.WifiManager, ssid: String?): Int? = runCatching {
        wifi.configuredNetworks.firstOrNull { app.flowpilot.blocks.WifiConnectRequest.unquote(it.SSID) == ssid }?.networkId
    }.getOrNull()
}

/**
 * App notification settings and work profile quiet mode in the privileged process (RESEARCH §49):
 * hidden INotificationManager methods, called by reflection as the shell user ⚠.
 */
internal object PrivilegedApps {
    private fun notificationManager(): Any {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, "notification") ?: error("No notification service")
        return Class.forName("android.app.INotificationManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java)
            .invoke(null, binder) ?: error("No notification manager")
    }

    private fun method(target: Any, name: String, count: Int): java.lang.reflect.Method =
        target.javaClass.methods.firstOrNull { it.name == name && it.parameterTypes.size == count }
            ?: error("This Android version has no $name")

    fun notifications(context: Context?, op: PrivilegedSysOp, pkg: String, flag: Int): String? {
        val uid = (context ?: PrivilegedSystem.systemContext()).packageManager.getPackageUid(pkg, 0)
        val nm = notificationManager()
        return when (op) {
            PrivilegedSysOp.APP_NOTIFICATIONS_GET -> {
                val m = nm.javaClass.methods.firstOrNull { it.name == "areNotificationsEnabledForPackage" && it.parameterTypes.size == 2 }
                    ?: method(nm, "areNotificationsEnabledForPackage", 2)
                if (m.invoke(nm, pkg, uid) == true) "1" else "0"
            }
            PrivilegedSysOp.APP_NOTIFICATIONS_SET -> {
                method(nm, "setNotificationsEnabledForPackage", 3).invoke(nm, pkg, uid, flag == 1)
                null
            }
            PrivilegedSysOp.NOTIFICATION_PRIORITY_GET -> method(nm, "getPackagePriority", 2).invoke(nm, pkg, uid).toString()
            PrivilegedSysOp.NOTIFICATION_PRIORITY_SET -> method(nm, "setPackagePriority", 3).invoke(nm, pkg, uid, flag).let { null }
            PrivilegedSysOp.NOTIFICATION_VISIBILITY_GET -> method(nm, "getPackageVisibilityOverride", 2).invoke(nm, pkg, uid).toString()
            PrivilegedSysOp.NOTIFICATION_VISIBILITY_SET ->
                method(nm, "setPackageVisibilityOverride", 3).invoke(nm, pkg, uid, flag).let { null }
            else -> error("Unknown call")
        }
    }

    /** UserManager.requestQuietModeEnabled as the shell user (holds MANAGE_USERS) ⚠. */
    fun quietMode(context: Context?, userId: Int, flag: Int): String {
        val manager = (context ?: PrivilegedSystem.systemContext()).getSystemService(android.os.UserManager::class.java)
        val handle = android.os.UserHandle::class.java.getMethod("of", Int::class.javaPrimitiveType).invoke(null, userId) as android.os.UserHandle
        val enable = flag and 1 != 0
        val ok = if (android.os.Build.VERSION.SDK_INT >= 30) {
            manager.requestQuietModeEnabled(enable, handle, if (flag and 2 != 0) android.os.UserManager.QUIET_MODE_DISABLE_ONLY_IF_CREDENTIAL_NOT_REQUIRED else 0)
        } else {
            manager.requestQuietModeEnabled(enable, handle)
        }
        return if (ok) "1" else "0"
    }
}

/**
 * Display power mode set in the privileged process (RESEARCH §52): the hidden
 * SurfaceControl.setDisplayPowerMode the shell user may call, as screen mirroring tools do.
 * From Android 14 the display tokens come from DisplayControl in services.jar ⚠.
 */
internal object PrivilegedDisplay {
    private val surfaceControl by lazy { Class.forName("android.view.SurfaceControl") }

    private val displayControl: Class<*>? by lazy {
        runCatching {
            val loader = Class.forName("com.android.internal.os.ClassLoaderFactory").getDeclaredMethod(
                "createClassLoader", String::class.java, String::class.java, String::class.java, ClassLoader::class.java,
                Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, String::class.java,
            ).invoke(null, "/system/framework/services.jar", null, null, ClassLoader.getSystemClassLoader(), 0, true, null) as ClassLoader
            loader.loadClass("com.android.server.display.DisplayControl").also { cls ->
                runCatching {
                    Runtime::class.java.getDeclaredMethod("loadLibrary0", Class::class.java, String::class.java)
                        .apply { isAccessible = true }.invoke(Runtime.getRuntime(), cls, "android_servers")
                }
            }
        }.getOrNull()
    }

    private fun physicalIds(): LongArray? {
        val owner = if (android.os.Build.VERSION.SDK_INT >= 34) displayControl else surfaceControl
        return runCatching { owner?.getMethod("getPhysicalDisplayIds")?.invoke(null) as? LongArray }.getOrNull()
    }

    private fun token(physicalId: Long?): android.os.IBinder {
        if (physicalId == null && android.os.Build.VERSION.SDK_INT < 34) {
            runCatching { return surfaceControl.getMethod("getInternalDisplayToken").invoke(null) as android.os.IBinder }
            runCatching {
                return surfaceControl.getMethod("getBuiltInDisplay", Int::class.javaPrimitiveType).invoke(null, 0) as android.os.IBinder
            }
        }
        val id = physicalId ?: physicalIds()?.firstOrNull() ?: error("No physical display found")
        val owner = if (android.os.Build.VERSION.SDK_INT >= 34) displayControl ?: error("Display control unavailable") else surfaceControl
        return owner.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType).invoke(null, id) as? android.os.IBinder
            ?: error("No display $id")
    }

    fun setPowerMode(physicalId: Long?, mode: Int) {
        val token = token(physicalId)
        surfaceControl.getMethod("setDisplayPowerMode", android.os.IBinder::class.java, Int::class.javaPrimitiveType)
            .invoke(null, token, mode)
    }
}
