package com.hexotronic.fluxplayer.lan

import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import com.hexotronic.fluxplayer.BuildConfig
import com.hexotronic.fluxplayer.PlayerActivity
import com.hexotronic.fluxplayer.R
import com.hexotronic.fluxplayer.data.MediaRepository
import com.hexotronic.fluxplayer.data.Prefs
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Ein Gerät, wie es die Oberfläche zeigt (gefunden und/oder gekoppelt). */
data class LanDevice(
    val id: String,
    val name: String,
    val platform: String,
    val host: String,
    val port: Int,
    val online: Boolean,
    val paired: Boolean
)

/**
 * FluxLink auf Android: Server (Handy-Videos freigeben, Videos vom PC empfangen, Fernsteuerung),
 * Gerätesuche und gekoppelte Geräte. Läuft, solange die App-Prozess lebt.
 */
object LanManager {

    private const val TAG = "FluxLink"
    private const val CHANNEL = "fluxlink"

    private lateinit var app: Application
    private lateinit var prefs: Prefs
    lateinit var store: PairingStore
        private set
    private var server: FluxServer? = null
    internal val activeServer: FluxServer? get() = server
    internal val appContext: Context get() = app
    private var discovery: Discovery? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool { r -> Thread(r, "FluxLink-IO").apply { isDaemon = true } }
    private var resumed: Activity? = null

    /** Geräte für die Oberfläche (Compose-Zustand). */
    var devices by mutableStateOf<List<LanDevice>>(emptyList())
        private set
    var running by mutableStateOf(false)
        private set
    var code by mutableStateOf("")
        private set
    var lastError by mutableStateOf<String?>(null)
        private set

    /** Player-Anbindung (gesetzt von PlayerActivity, solange sie lebt). */
    @Volatile var controlHandler: ((action: String, positionMs: Long, value: Double) -> Unit)? = null
    @Volatile var statusProvider: (() -> JSONObject)? = null

    private val isTest: Boolean get() = Build.FINGERPRINT == "robolectric"

    val isReady: Boolean get() = ::store.isInitialized

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext as Application
        prefs = Prefs(app)
        store = PairingStore(File(app.filesDir, "fluxlink.json"))
        code = store.code
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { resumed = activity }
            override fun onActivityPaused(activity: Activity) { if (resumed === activity) resumed = null }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        rebuildDevices()
    }

    /** Startet Server und Suche (falls in den Einstellungen aktiv). */
    fun ensureStarted(context: Context) {
        init(context)
        if (running || isTest || !prefs.lanEnabled) return
        io.execute { startNow() }
    }

    @Synchronized
    private fun startNow() {
        if (server != null) return
        try {
            val s = FluxServer(store, ::info, AndroidLibrary(), callbacks)
            val port = s.start()
            server = s
            val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("fluxlink")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            // gekoppelte Geräte zusätzlich direkt anfragen – über Meshnet/Tailscale kommt kein Broadcast an
            val d = Discovery(
                store.deviceId, { Discovery.Hello(prefs.deviceName, "android", BuildConfig.VERSION_NAME, port) },
                unicast = { store.peers().flatMap { it.allHosts() } }
            ) {
                main.post { rebuildDevices() }
            }
            d.start()
            discovery = d
            main.post {
                running = true
                lastError = null
            }
            Log.i(TAG, "FluxLink läuft auf Port $port")
        } catch (e: Exception) {
            Log.w(TAG, "FluxLink konnte nicht starten", e)
            server?.stop()
            server = null
            main.post { lastError = "Netzwerk-Dienst konnte nicht starten: ${e.message}" }
        }
    }

    fun stop() {
        io.execute {
            synchronized(this) {
                discovery?.stop()
                discovery = null
                server?.stop()
                server = null
                try {
                    multicastLock?.release()
                } catch (_: Exception) {
                }
                multicastLock = null
            }
            main.post {
                running = false
                rebuildDevices()
            }
        }
    }

    fun refresh() {
        discovery?.refresh()
        rebuildDevices()
    }

    fun regenerateCode() {
        code = store.regenerateCode()
    }

    private fun info() = FluxServer.Info(prefs.deviceName, "android", BuildConfig.VERSION_NAME)

    private fun rebuildDevices() {
        if (!::store.isInitialized) return
        val found = discovery?.list() ?: emptyList()
        val paired = store.peers()
        val out = LinkedHashMap<String, LanDevice>()
        for (p in found) {
            val known = paired.firstOrNull { it.id == p.id }
            if (known != null && (known.host != p.host || known.port != p.port)) store.setPeer(known.movedTo(p.host, p.port))
            out[p.id] = LanDevice(p.id, p.name, p.platform, p.host, p.port, true, known != null)
        }
        for (p in paired) if (p.id !in out) out[p.id] = LanDevice(p.id, p.name, p.platform, p.host, p.port, false, true)
        devices = out.values.sortedWith(compareByDescending<LanDevice> { it.online }.thenBy { it.name.lowercase() })
    }

    // ------------------------------------------------------------------ als Client (blockierend, im Hintergrund aufrufen)

    private fun target(id: String): LanClient.Target {
        val p = store.peer(id) ?: throw LanClient.LanException("Gerät ist nicht gekoppelt.")
        return LanClient.Target(p.host, p.port, p.token)
    }

    private fun <T> withPeer(id: String, block: (LanClient.Target) -> T): T = try {
        block(target(id))
    } catch (e: LanClient.LanException) {
        if (e.status == 0) throw hintFor(store.peer(id)?.platform ?: "", e, store.peer(id)?.host ?: "")
        if (e.status == 401) {
            store.removePeer(id)
            main.post { rebuildDevices() }
            throw LanClient.LanException("Kopplung abgelaufen – bitte neu koppeln.", 401)
        }
        throw e
    }

    /** „192.168.1.20“, „100.64.1.2:47821“, „pc-name.nord“ oder „http://…/“ -> Adresse und Port */
    fun parseHostInput(input: String): Pair<String, Int> {
        val t = input.trim().replace(Regex("^[a-zA-Z]+://"), "").substringBefore('/')
        return t.substringBefore(':').trim() to (t.substringAfter(':', "").toIntOrNull()?.takeIf { it in 1..65535 } ?: LanProtocol.HTTP_PORT)
    }

    /** Fügt ein Gerät per IP oder Meshnet-Adresse hinzu (prüft /api/info). */
    fun addManual(input: String): LanDevice {
        val (host, port) = parseHostInput(input)
        if (host.isEmpty()) throw LanClient.LanException("Bitte eine IP-Adresse oder einen Gerätenamen eingeben.")
        val info = try {
            LanClient.info(host, port)
        } catch (e: LanClient.LanException) {
            throw hintFor("", e, host)
        }
        val peer = LanPeer(info.getString("id"), info.optString("name", host), info.optString("platform"), info.optString("version"), host, port, System.currentTimeMillis(), true)
        discovery?.addManual(peer)
        main.post { rebuildDevices() }
        return LanDevice(peer.id, peer.name, peer.platform, host, port, true, store.peer(peer.id) != null)
    }

    /** Läuft auf diesem Handy ein VPN (z. B. NordVPN)? Das sperrt oft das lokale Netz. */
    fun vpnActive(): Boolean = try {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
    } catch (_: Exception) {
        false
    }

    const val VPN_HINT = "VPN aktiv: NordVPN & Co. sperren oft das lokale Netz. In der VPN-App „LAN-Erkennung“ bzw. " +
        "„Im lokalen Netzwerk sichtbar“ erlauben oder FluxPlayer im Split-Tunneling ausnehmen (am PC ebenso: „Unsichtbar im LAN“ aus). " +
        "Alternative: NordVPN Meshnet auf beiden Geräten einschalten und das Gerät über seine Meshnet-Adresse (100.…) per IP hinzufügen."

    const val MESH_HINT = "Über Meshnet nicht erreichbar. NordVPN mit eingeschaltetem Meshnet auf beiden Geräten nötig (gleiches Konto " +
        "oder verknüpft). In NordVPN → Meshnet beim anderen Gerät „Fernzugriff“ (eingehende Verbindungen) für dieses Handy erlauben; " +
        "am PC zusätzlich in FluxPlayer unter „Netzwerk“ „Windows-Firewall freigeben“."

    /** Eigene Meshnet-Adressen (NordVPN Meshnet/Tailscale, 100.64.0.0/10) – leer, wenn keins aktiv ist. */
    fun meshAddresses(): List<String> = Discovery.meshAddresses()

    /** Eigene WLAN-/LAN-Adressen (für „Per IP hinzufügen“ am anderen Gerät). */
    fun lanAddresses(): List<String> = Discovery.localAddresses().map { it.address }.filter { !Discovery.isMeshAddress(it) }.distinct()

    /** Hinweis, wenn ein Gerät nicht erreichbar ist (Meshnet-Rechte, VPN, Windows-Firewall). */
    private fun hintFor(platform: String, e: LanClient.LanException, host: String = ""): LanClient.LanException =
        if (e.status == 0 && Discovery.isMeshHost(host)) {
            LanClient.LanException("Gerät nicht erreichbar. $MESH_HINT")
        } else if (e.status == 0 && vpnActive() && meshAddresses().isEmpty()) {
            LanClient.LanException("Gerät nicht erreichbar. $VPN_HINT")
        } else if (e.status == 0 && platform == "windows") {
            LanClient.LanException(
                "PC nicht erreichbar – vermutlich blockiert die Windows-Firewall. Am PC in FluxPlayer unter „Netzwerk“ auf " +
                    "„Windows-Firewall freigeben“ klicken. (Koppeln vom PC aus geht auch – dann sind beide Seiten gekoppelt.)"
            )
        } else e

    fun pair(device: LanDevice, pin: String) {
        // gegenseitig koppeln: die Gegenstelle bekommt gleich ein Token für dieses Handy
        val back = server?.let { s -> store.addClient(device.id, device.name, device.platform) to s.port }
        val r = try {
            LanClient.pair(LanClient.Target(device.host, device.port), pin.trim(), LanClient.Me(store.deviceId, prefs.deviceName, "android"), back)
        } catch (e: LanClient.LanException) {
            throw hintFor(device.platform, e, device.host)
        }
        val id = r.optString("id", device.id).ifEmpty { device.id }
        val hosts = store.peer(id)?.let { (listOf(device.host) + it.allHosts()).distinct().take(4) } ?: emptyList()
        store.setPeer(PairingStore.Paired(id, r.optString("name", device.name), r.optString("platform", device.platform), r.getString("token"), device.host, device.port, hosts))
        main.post { rebuildDevices() }
    }

    fun forget(id: String) {
        store.removePeer(id)
        rebuildDevices()
    }

    fun removeClient(id: String) = store.removeClient(id)

    fun library(id: String): List<LanItem> = withPeer(id) { LanClient.library(it) }

    // ------------------------------------------------------------------ Bildschirm live spiegeln (Sender)

    @Volatile var mirror: MirrorSender? = null
        private set
    /** Namen der Geräte, an die gerade gespiegelt wird (Compose-Zustand). */
    var mirrorTargets by mutableStateOf<List<String>>(emptyList())
        private set
    var mirrorClients by mutableStateOf(0)
        private set
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    /** Startet die Spiegelung (blockierend) und lädt [deviceId] dazu ein. */
    fun startMirror(renderer: com.hexotronic.fluxplayer.render.FrameGenRenderer, requestRender: () -> Unit, width: Int, height: Int, title: String, deviceId: String) {
        val s = server ?: throw LanClient.LanException("FluxLink ist ausgeschaltet.")
        mirror ?: MirrorSender(s, renderer, requestRender, width, height, title, com.hexotronic.fluxplayer.data.Prefs(app).streamSettings).also { m ->
            mirror = m
            m.onClients = { n -> main.post { mirrorClients = n } }
            wifiLock?.release()
            wifiLock = lowLatencyWifiLock(app, "FluxPlayer:Spiegeln")
        }
        try {
            inviteMirror(deviceId)
        } catch (e: Exception) {
            if (mirrorTargets.isEmpty()) stopMirror()
            throw e
        }
    }

    /** Erreicht das andere Gerät dieses Handy? (nötig für Spiegeln und Senden lokaler Dateien) */
    private fun requireReach(deviceId: String) {
        val s = server ?: return
        val t = target(deviceId)
        val ok = try {
            LanClient.probe(t, "http://${Discovery.addressFor(t.host)}:${s.port}/api/info")
        } catch (_: LanClient.LanException) {
            null
        }
        if (ok == false) {
            if (Discovery.isMeshHost(t.host)) {
                throw LanClient.LanException("Das Gerät erreicht dieses Handy über Meshnet nicht. In NordVPN → Meshnet bei diesem Handy für das andere Gerät „Fernzugriff“ (eingehende Verbindungen) erlauben.")
            }
            throw LanClient.LanException("Das Gerät erreicht dieses Handy nicht (WLAN mit Geräte-Isolation oder VPN aktiv?).")
        }
    }

    fun inviteMirror(deviceId: String) {
        val m = mirror ?: throw LanClient.LanException("Keine Spiegelung aktiv.")
        requireReach(deviceId)
        val t = target(deviceId)
        withPeer(deviceId) { LanClient.mirror(it, m.url(t.host), "") }
        val name = store.peer(deviceId)?.name ?: "Gerät"
        main.post { if (name !in mirrorTargets) mirrorTargets = mirrorTargets + name }
    }

    /** Live-Werte der eigenen Spiegelung (für die Info-Anzeige), null = keine aktiv. */
    fun mirrorInfo(): List<InfoGroup>? = mirror?.info()

    fun stopMirror() {
        val m = mirror ?: return
        mirror = null
        try {
            wifiLock?.release()
        } catch (_: Exception) {
        }
        wifiLock = null
        m.stop()
        main.post {
            mirrorTargets = emptyList()
            mirrorClients = 0
        }
    }

    fun mediaUrl(id: String, itemId: String): String = LanClient.mediaUrl(target(id), itemId)

    fun status(id: String): JSONObject = withPeer(id) { LanClient.status(it) }

    fun control(id: String, action: String, positionMs: Long = 0, value: Double? = null) {
        withPeer(id) { LanClient.control(it, action, positionMs, value) }
    }

    /**
     * Schickt ein Video an ein Gerät. Internet-Adressen gehen direkt; lokale Dateien (content://, file://)
     * werden kurz unter /cast/<Schlüssel> freigegeben.
     */
    fun castTo(id: String, uri: String, title: String, positionMs: Long) {
        val t = target(id)
        val url = if (com.hexotronic.fluxplayer.nas.NasManager.isNas(uri)) {
            // Video vom NAS: das Handy reicht es durch (das andere Gerät kennt die NAS-Anmeldung nicht)
            val s = server ?: throw LanClient.LanException("FluxLink ist ausgeschaltet.")
            requireReach(id)
            s.shareUrl(s.share(nasFile(uri, title)), Discovery.addressFor(t.host))
        } else if (uri.startsWith("content:") || uri.startsWith("file:") || uri.startsWith("/")) {
            val s = server ?: throw LanClient.LanException("FluxLink ist ausgeschaltet.")
            requireReach(id)
            val file = localFile(Uri.parse(if (uri.startsWith("/")) "file://$uri" else uri), title)
                ?: throw LanClient.LanException("Datei kann nicht freigegeben werden.")
            s.shareUrl(s.share(file), Discovery.addressFor(t.host))
        } else uri
        withPeer(id) { LanClient.cast(it, url, title, positionMs) }
    }

    private fun nasFile(src: String, title: String): LanFile {
        val nas = com.hexotronic.fluxplayer.nas.NasManager.get(app)
        val size = try { nas.stat(src).size } catch (e: Exception) { throw LanClient.LanException(e.message ?: "NAS nicht erreichbar.") }
        val name = com.hexotronic.fluxplayer.nas.NasManager.parseSrc(src).second.lastOrNull() ?: title
        return LanFile(name, LanProtocol.mimeFor(name).takeIf { it != "application/octet-stream" } ?: "video/mp4", size) { off -> nas.inputStream(src, off) }
    }

    private fun localFile(uri: Uri, title: String): LanFile? {
        val cr = app.contentResolver
        val length = try {
            cr.openFileDescriptor(uri, "r")?.use { it.statSize } ?: return null
        } catch (_: Exception) {
            return null
        }
        val name = MediaRepository.displayName(app, uri).ifBlank { title }
        return LanFile(name, LanProtocol.mimeFor(name).takeIf { it != "application/octet-stream" } ?: "video/mp4", length) { off ->
            val pfd = cr.openFileDescriptor(uri, "r") ?: throw java.io.IOException("Datei weg")
            ParcelFileDescriptor.AutoCloseInputStream(pfd).also { it.channel.position(off) }
        }
    }

    // ------------------------------------------------------------------ als Server

    private val callbacks = object : FluxServer.Callbacks {
        override fun onCast(url: String, title: String, positionMs: Long, from: PairingStore.Client): Boolean {
            main.post { playIncoming(url, title, positionMs, from.name) }
            return true
        }

        override fun onMirror(invite: FluxServer.MirrorInvite, from: PairingStore.Client): Boolean {
            main.post { showMirror(invite, from.name) }
            return true
        }

        override fun onRemote(from: PairingStore.Client): FluxServer.RemoteGrant = ScreenShare.request(app, from.name)

        override fun onControl(action: String, positionMs: Long, value: Double, from: PairingStore.Client) {
            val h = controlHandler ?: return
            main.post { h(action, positionMs, value) }
        }

        override fun status(): JSONObject {
            val p = statusProvider ?: return JSONObject().put("state", "idle")
            // auf dem Haupt-Thread lesen (ExoPlayer)
            val lock = Object()
            var result: JSONObject? = null
            main.post {
                result = try {
                    p()
                } catch (_: Exception) {
                    JSONObject().put("state", "idle")
                }
                synchronized(lock) { lock.notifyAll() }
            }
            synchronized(lock) { if (result == null) lock.wait(1500) }
            return result ?: JSONObject().put("state", "idle")
        }

        override fun onPaired(client: PairingStore.Client) {
            main.post { rebuildDevices() }
        }
    }

    /** Video vom anderen Gerät: im Vordergrund direkt abspielen, sonst Benachrichtigung. */
    private fun playIncoming(url: String, title: String, positionMs: Long, from: String) =
        openOrNotify(PlayerActivity.urlIntent(app, url, title, positionMs), "Video von $from", title.ifBlank { "Tippen zum Abspielen" })

    /** Live-Spiegelung eines anderen Geräts anzeigen. */
    private fun showMirror(m: FluxServer.MirrorInvite, from: String) =
        openOrNotify(
            com.hexotronic.fluxplayer.MirrorActivity.intent(app, m.url, m.title, from, m.input, m.kind, m.platform),
            if (m.kind == "screen") "Bildschirm von $from" else "Live-Bild von $from", "Tippen zum Anzeigen"
        )

    /** Fehlermeldung kurz anzeigen (aus Hintergrund-Abläufen). */
    internal fun reportError(message: String) {
        main.post { android.widget.Toast.makeText(app, message, android.widget.Toast.LENGTH_LONG).show() }
    }

    /** Eigenen geteilten Bildschirm an ein Gerät schicken (mit Eingabe-Adresse, wenn Steuerung erlaubt ist). */
    internal fun inviteScreen(deviceId: String, s: ScreenSender) {
        requireReach(deviceId)
        val t = target(deviceId)
        withPeer(deviceId) { LanClient.mirror(it, s.url(t.host), s.title, if (s.control) s.inputUrl(t.host) else null, "screen", "android") }
    }

    /**
     * Anderes Gerät fernsteuern (blockiert, bis dort zugestimmt wurde, bis 75 s).
     * Liefert {url, input, platform, title, control, note}.
     */
    fun requestRemote(deviceId: String): JSONObject = withPeer(deviceId) { LanClient.remote(it) }

    fun deviceName(id: String): String = store.peer(id)?.name ?: "Gerät"

    private const val REMOTE_CHANNEL = "fluxlink_remote"

    /** Kann eine Frage den Nutzer erreichen? (App im Vordergrund oder Benachrichtigungen erlaubt) */
    fun canAskUser(): Boolean = resumed != null || notificationsAllowed(REMOTE_CHANNEL)

    private fun notificationsAllowed(channel: String): Boolean {
        if (!androidx.core.app.NotificationManagerCompat.from(app).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT < 26) return true
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return nm.getNotificationChannel(channel)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Öffnet [intent] sofort (App sichtbar) oder zeigt eine Benachrichtigung; false = erreicht den Nutzer nicht. */
    internal fun openOrNotify(intent: Intent, notifTitle: String, notifText: String, remote: Boolean = false): Boolean {
        val act = resumed
        if (act != null) {
            act.startActivity(intent)
            return true
        }
        val channel = if (remote) REMOTE_CHANNEL else CHANNEL
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(channel, if (remote) "Fernsteuer-Anfragen" else "Videos von anderen Geräten", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        if (!notificationsAllowed(channel)) return false
        val pi = PendingIntent.getActivity(app, if (remote) 8 else 7, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(app, channel)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(notifTitle)
            .setContentText(notifText)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        if (remote) b.setCategory(NotificationCompat.CATEGORY_CALL).setTimeoutAfter(60_000) // Anfrage gilt 60 s
        return try {
            nm.notify(if (remote) 8 else 7, b.build())
            true
        } catch (_: SecurityException) {
            false // Benachrichtigungen nicht erlaubt
        }
    }

    /** Handy-Videos für gekoppelte Geräte (aus der Mediathek, nur wenn „freigeben“ an ist). */
    private class AndroidLibrary : LanLibrary {
        private var cache: List<com.hexotronic.fluxplayer.data.VideoItem> = emptyList()
        private var cacheAt = 0L

        private fun videos(): List<com.hexotronic.fluxplayer.data.VideoItem> {
            if (!prefs.lanShare) return emptyList()
            if (System.currentTimeMillis() - cacheAt > 30_000) {
                cache = try {
                    MediaRepository.loadVideos(app)
                } catch (_: Exception) {
                    emptyList()
                }
                cacheAt = System.currentTimeMillis()
            }
            return cache
        }

        override fun list(): List<LanItem> = videos().map {
            LanItem("v${it.id}", it.name.substringBeforeLast('.'), it.size, LanProtocol.mimeFor(it.name).takeIf { m -> m.startsWith("video") } ?: "video/mp4", it.folderName, it.dateAdded * 1000)
        }

        override fun open(id: String): LanFile? {
            val v = videos().firstOrNull { "v${it.id}" == id } ?: return null
            val cr = app.contentResolver
            val length = try {
                cr.openFileDescriptor(v.uri, "r")?.use { it.statSize } ?: v.size
            } catch (_: Exception) {
                return null
            }
            return LanFile(v.name, LanProtocol.mimeFor(v.name).takeIf { it.startsWith("video") } ?: "video/mp4", length) { off ->
                val pfd = cr.openFileDescriptor(v.uri, "r") ?: throw java.io.IOException("Datei weg")
                ParcelFileDescriptor.AutoCloseInputStream(pfd).also { it.channel.position(off) }
            }
        }
    }
}
