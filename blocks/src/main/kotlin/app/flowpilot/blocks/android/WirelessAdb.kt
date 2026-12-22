package app.flowpilot.blocks.android

import android.annotation.SuppressLint
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.RequiresApi
import app.flowpilot.blocks.AdbClient
import app.flowpilot.blocks.AdbIdentity
import app.flowpilot.blocks.AdbPairing
import app.flowpilot.blocks.AdbTls
import app.flowpilot.blocks.ServiceLauncher
import app.flowpilot.blocks.start
import app.flowpilot.engine.BlockFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.net.NetworkInterface
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.coroutines.resume

/** Android's built-in TLS; its key exporter is hidden, so it is reached by reflection. */
@RequiresApi(Build.VERSION_CODES.R)
internal object PlatformTls : AdbTls {
    override fun context(): SSLContext = SSLContext.getInstance("TLSv1.3")

    @SuppressLint("PrivateApi")
    override fun export(socket: SSLSocket, label: String, length: Int): ByteArray = try {
        HiddenApiBypass.addHiddenApiExemptions("Lcom/android/org/conscrypt/")
        Class.forName("com.android.org.conscrypt.Conscrypt")
            .getMethod("exportKeyingMaterial", SSLSocket::class.java, String::class.java, ByteArray::class.java, Int::class.javaPrimitiveType)
            .invoke(null, socket, label, null, length) as ByteArray
    } catch (e: ReflectiveOperationException) {
        throw BlockFailure("This Android version doesn't let FlowPilot pair (${e.javaClass.simpleName})", "UnsupportedOperationException", e)
    }
}

/**
 * This device's own wireless debugging (Android 11+, RESEARCH §59): pairs FlowPilot with it and
 * starts the privileged service through it. All connections go to 127.0.0.1.
 */
class WirelessAdb(context: Context) {
    private val context = context.applicationContext
    private val prefs = this.context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Paired at some time; the user may have removed FlowPilot from the paired devices since. */
    val paired: Boolean get() = prefs.getBoolean(KEY_PAIRED, false)

    /** Pairs with the [code] on screen; finds the dialog's port itself if [port] is null. */
    suspend fun pair(code: String, port: Int?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) throw BlockFailure("Wireless debugging needs Android 11", "UnsupportedOperationException")
        val ports = port?.let(::listOf) ?: ports(PAIRING_TYPE, 5_000)
        if (ports.isEmpty()) {
            throw BlockFailure("Pairing: no open pairing dialog found. Keep it open, or enter the port behind the \":\" as well.", "TimeoutException")
        }
        withContext(Dispatchers.IO) {
            val pairing = AdbPairing(PlatformTls, identity(), "FlowPilot@${Build.MODEL.filter { it.isLetterOrDigit() }}")
            firstWorking(ports) { runInterruptible { pairing.pair(it, code) } }
        }
        prefs.edit().putBoolean(KEY_PAIRED, true).apply()
    }

    /** Starts the privileged service through wireless debugging and waits until it has connected. */
    suspend fun startService(port: Int? = null, searchMillis: Long = 8_000) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) throw BlockFailure("Wireless debugging needs Android 11", "UnsupportedOperationException")
        val ports = port?.let(::listOf) ?: ports(CONNECT_TYPE, searchMillis)
        if (ports.isEmpty()) {
            throw BlockFailure("Wireless debugging not found. Is it on, and is the device connected to Wi-Fi?", "TimeoutException")
        }
        withContext(Dispatchers.IO) {
            val identity = identity()
            firstWorking(ports) { p ->
                val client = AdbClient("127.0.0.1", p, identity, connectTimeoutMillis = 5_000, authTimeoutMillis = 10_000,
                    readTimeoutMillis = 15_000, secure = { PlatformTls.start(it, identity) })
                client.use {
                    runInterruptible { client.connect() }
                    val result = runInterruptible { client.shell(command(context)) }
                    if (!connected()) {
                        val log = runCatching { runInterruptible { client.shell("tail -n 5 ${ServiceLauncher.LOG}") }.output.trim() }.getOrDefault("")
                        throw notStarted(result.error.ifBlank { log })
                    }
                }
            }
        }
    }

    /** Starts the service with `su`, on rooted devices. */
    suspend fun startWithRoot() = withContext(Dispatchers.IO) {
        val process = try {
            ProcessBuilder("su", "-c", command(context)).redirectErrorStream(true).start()
        } catch (e: java.io.IOException) {
            throw BlockFailure("This device isn't rooted (no su)", "IOException", e)
        }
        try {
            val output = runInterruptible { process.inputStream.bufferedReader().readText() }
            if (!connected()) throw notStarted(output.trim())
        } finally {
            process.destroy()
        }
    }

    private fun notStarted(detail: String) =
        BlockFailure("The privileged service didn't start" + if (detail.isBlank()) "" else ": ${detail.take(400)}", "TimeoutException")

    private suspend fun connected() = withTimeoutOrNull(12_000) { OwnPrivilegedService.user.first { it != null } } != null

    /** Tries [ports] in turn: after switching wireless debugging off and on, old ports can still be announced. */
    private suspend fun firstWorking(ports: List<Int>, action: suspend (Int) -> Unit) {
        var error: BlockFailure? = null
        for (port in ports) {
            try {
                return action(port)
            } catch (e: BlockFailure) {
                // the most telling reason: a port that answered beats one that is closed
                if (error == null || e.type != "ConnectException") error = e
            } catch (e: java.io.IOException) {
                error = BlockFailure("ADB: ${e.message ?: e.javaClass.simpleName}", "IOException", e)
            }
        }
        throw error!!
    }

    /** Ports this device announces for [type]; other devices in the network are ignored. */
    private suspend fun ports(type: String, maxMillis: Long): List<Int> {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return emptyList()
        val found = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                found.trySend(serviceInfo)
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                found.close()
            }

            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        try {
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: SecurityException) {
            // Android 17+: local network access refused
            throw BlockFailure("Allow FlowPilot to find devices in the local network, or enter the port", "SecurityException", e)
        }
        val ports = LinkedHashSet<Int>()
        try {
            withTimeoutOrNull(maxMillis) {
                for (info in found) {
                    resolve(nsd, info)?.let { ports += it }
                    if (ports.isNotEmpty()) break
                }
                // a moment for a second announcement: an old port may come first
                withTimeoutOrNull(600) { for (info in found) resolve(nsd, info)?.let { ports += it } }
            }
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        return ports.toList()
    }

    @Suppress("DEPRECATION") // resolveService / host: the replacements are API 34
    private suspend fun resolve(nsd: NsdManager, info: NsdServiceInfo): Int? = withTimeoutOrNull(2_000) {
        suspendCancellableCoroutine { cont ->
            nsd.resolveService(
                info,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val own = runCatching { NetworkInterface.getByInetAddress(serviceInfo.host) != null }.getOrDefault(false)
                        if (cont.isActive) cont.resume(serviceInfo.port.takeIf { own })
                    }
                },
            )
        }
    }

    /** The key wireless debugging knows FlowPilot by, stored encrypted (made on first use). */
    @Synchronized
    private fun identity(): AdbIdentity {
        prefs.getString(KEY_IDENTITY, null)?.let { stored ->
            runCatching { AdbIdentity.decode(decrypt(Base64.decode(stored, Base64.NO_WRAP))) }.getOrNull()?.let { return it }
        }
        return AdbIdentity.generate().also {
            prefs.edit().putString(KEY_IDENTITY, Base64.encodeToString(encrypt(it.encode()), Base64.NO_WRAP)).putBoolean(KEY_PAIRED, false).apply()
        }
    }

    private fun storageKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
        }.generateKey()
    }

    private fun encrypt(data: ByteArray): ByteArray =
        Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.ENCRYPT_MODE, storageKey())
            iv + doFinal(data)
        }

    private fun decrypt(data: ByteArray): ByteArray = Cipher.getInstance(TRANSFORMATION).run {
        init(Cipher.DECRYPT_MODE, storageKey(), GCMParameterSpec(128, data, 0, IV_SIZE))
        doFinal(data, IV_SIZE, data.size - IV_SIZE)
    }

    companion object {
        private const val FILE = "wireless_adb"
        private const val KEY_IDENTITY = "identity"
        private const val KEY_PAIRED = "paired"
        private const val KEY_ALIAS = "flowpilot_wireless_adb"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_SIZE = 12
        private const val PAIRING_TYPE = "_adb-tls-pairing._tcp"
        private const val CONNECT_TYPE = "_adb-tls-connect._tcp"

        /** The shell command that starts the service, also shown for starting it from a computer. */
        fun command(context: Context): String =
            ServiceLauncher.command(context.applicationInfo.sourceDir, PrivilegedMain::class.java.name, context.packageName, context.applicationInfo.uid)
    }
}
