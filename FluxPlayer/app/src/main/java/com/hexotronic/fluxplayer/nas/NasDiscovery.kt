package com.hexotronic.fluxplayer.nas

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** Gefundenes Gerät im Heimnetz */
data class NasFound(
    val address: String,
    val name: String = "",
    val dnsName: String = "",
    val host: String = "",
    val model: String = "",
    val serverGuid: String = "",
    val smb: Boolean = false,
    val ugreen: Boolean = false,
    val web: String = "",
    val webdavHttp: Int = 0,
    val webdavHttps: Int = 0,
    val services: Set<String> = emptySet()
) {
    fun merge(o: NasFound) = NasFound(
        address,
        o.name.ifEmpty { name }, o.dnsName.ifEmpty { dnsName }, o.host.ifEmpty { host }, o.model.ifEmpty { model },
        o.serverGuid.ifEmpty { serverGuid }, smb || o.smb, ugreen || o.ugreen, o.web.ifEmpty { web },
        if (o.webdavHttp != 0) o.webdavHttp else webdavHttp, if (o.webdavHttps != 0) o.webdavHttps else webdavHttps, services + o.services
    )
}

/**
 * NAS im Heimnetz finden – wie am PC (discover.js): mDNS/Bonjour (_smb._tcp, _device-info._tcp …), kurzer Blick auf
 * Port 445 im eigenen /24-Netz, dann je Gerät: Name aus der NTLM-Begrüßung, UGOS-Weboberfläche (Port 9999/9443) =
 * UGREEN-NAS, WebDAV (5005/5006).
 */
object NasDiscovery {
    data class Options(
        val timeoutMs: Int = 1800,
        val mdnsTargets: List<InetSocketAddress>? = null,
        val scan: Boolean = true,
        val extra: List<String> = emptyList(),
        val smbPort: Int = 445,
        val ugosHttp: Int = 9999,
        val ugosHttps: Int = 9443,
        val webdavHttp: Int = 5005,
        val webdavHttps: Int = 5006,
        val skipUgos: Boolean = false
    )

    val UGREEN_RE = Regex("\\b(ugreen|nasync|ugos|dxp\\d{3,4}[a-z]*|dh\\d{4}[a-z]*)\\b", RegexOption.IGNORE_CASE)
    val MODEL_RE = Regex("\\b(DXP\\d{3,4}T?(?:\\s?(?:Plus|Pro))?|DH\\d{4}(?:\\s?(?:Plus|Pro))?)\\b", RegexOption.IGNORE_CASE)
    private val SERVICES = listOf("_smb._tcp.local", "_device-info._tcp.local", "_webdav._tcp.local", "_webdavs._tcp.local", "_adisk._tcp.local")
    private const val T_A = 1
    private const val T_PTR = 12
    private const val T_TXT = 16
    private const val T_SRV = 33

    // ------------------------------------------------------------------ DNS (RFC 1035 / 6762)
    data class Record(val name: String, val type: Int, val ptr: String? = null, val port: Int = 0, val target: String? = null,
                      val a: String? = null, val txt: Map<String, String>? = null, val from: String = "")

    fun encodeName(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in name.trimEnd('.').split('.')) { val b = p.toByteArray(Charsets.UTF_8); out.write(b.size); out.write(b) }
        out.write(0)
        return out.toByteArray()
    }

    fun query(names: List<String>, id: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf((id shr 8).toByte(), id.toByte(), 0, 0, 0, names.size.toByte(), 0, 0, 0, 0, 0, 0))
        for (n in names) { out.write(encodeName(n)); out.write(byteArrayOf(0, T_PTR.toByte(), 0, 1)) }
        return out.toByteArray()
    }

    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 255) shl 8) or (b[o + 1].toInt() and 255)

    private fun readName(b: ByteArray, start: Int): Pair<String, Int> {
        val labels = ArrayList<String>()
        var off = start; var jumped = false; var end = start; var guard = 0
        while (true) {
            if (off >= b.size || guard++ > 128) throw IllegalArgumentException("DNS: ungültiger Name")
            val len = b[off].toInt() and 255
            if (len == 0) { off++; break }
            if (len and 0xc0 == 0xc0) {
                if (!jumped) end = off + 2
                off = ((len and 0x3f) shl 8) or (b[off + 1].toInt() and 255)
                jumped = true
                continue
            }
            labels.add(String(b, off + 1, len, Charsets.UTF_8))
            off += 1 + len
        }
        return labels.joinToString(".") to (if (jumped) end else off)
    }

    fun parse(b: ByteArray, from: String = ""): List<Record> {
        val qd = u16(b, 4); val an = u16(b, 6); val ns = u16(b, 8); val ar = u16(b, 10)
        var off = 12
        repeat(qd) { off = readName(b, off).second + 4 }
        val out = ArrayList<Record>()
        repeat(an + ns + ar) {
            val (name, e) = readName(b, off); off = e
            val type = u16(b, off); val len = u16(b, off + 8)
            val data = off + 10
            val r = when (type) {
                T_PTR -> Record(name, type, ptr = readName(b, data).first, from = from)
                T_SRV -> Record(name, type, port = u16(b, data + 4), target = readName(b, data + 6).first, from = from)
                T_A -> if (len == 4) Record(name, type, a = (0 until 4).joinToString(".") { (b[data + it].toInt() and 255).toString() }, from = from) else null
                T_TXT -> {
                    val kv = HashMap<String, String>()
                    var o = data
                    while (o < data + len) {
                        val l = b[o].toInt() and 255
                        val s = String(b, o + 1, l, Charsets.UTF_8); o += 1 + l
                        if (s.isEmpty()) continue
                        val eq = s.indexOf('=')
                        if (eq > 0) kv[s.substring(0, eq).lowercase()] = s.substring(eq + 1) else kv[s.lowercase()] = ""
                    }
                    Record(name, type, txt = kv, from = from)
                }
                else -> null
            }
            if (r != null) out.add(r)
            off = data + len
        }
        return out
    }

    /** mDNS-Abfrage (Legacy-Unicast: Antwort kommt direkt an unseren Port, Port 5353 bleibt frei) */
    fun mdns(timeoutMs: Int = 1800, targets: List<InetSocketAddress>? = null): List<Record> {
        val records = ArrayList<Record>()
        val pkt = query(SERVICES)
        try {
            MulticastSocket(0).use { sock ->
                sock.soTimeout = 200
                runCatching { sock.timeToLive = 255 }
                fun send(addr: InetSocketAddress) = runCatching { sock.send(DatagramPacket(pkt, pkt.size, addr)) }
                if (!targets.isNullOrEmpty()) targets.forEach { send(it) } else {
                    val group = InetSocketAddress(InetAddress.getByName("224.0.0.251"), 5353)
                    for (ni in lanInterfaces()) { runCatching { sock.networkInterface = ni; send(group) } }
                    send(group)
                }
                val until = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(9000)
                while (System.currentTimeMillis() < until) {
                    val dp = DatagramPacket(buf, buf.size)
                    try { sock.receive(dp) } catch (_: SocketTimeoutException) { continue }
                    runCatching { records.addAll(parse(buf.copyOf(dp.length), dp.address.hostAddress ?: "")) }
                }
            }
        } catch (_: Exception) { /* kein Netz */ }
        return records
    }

    /** mDNS-Einträge zu Geräten zusammenfassen */
    fun devicesFromRecords(records: List<Record>): List<NasFound> {
        val srv = HashMap<String, Record>(); val txt = HashMap<String, Map<String, String>>(); val a = HashMap<String, String>()
        val ptr = ArrayList<Record>()
        for (r in records) when (r.type) {
            T_PTR -> ptr.add(r)
            T_SRV -> srv[r.name.lowercase()] = r
            T_TXT -> txt[r.name.lowercase()] = (txt[r.name.lowercase()] ?: emptyMap()) + (r.txt ?: emptyMap())
            T_A -> a[r.name.lowercase()] = r.a!!
        }
        val out = LinkedHashMap<String, NasFound>()
        for (p in ptr) {
            val inst = p.ptr ?: continue
            val service = p.name.substringBefore('.').removePrefix("_")
            val s = srv[inst.lowercase()]
            val address = s?.target?.let { a[it.lowercase()] } ?: p.from
            if (address.isEmpty()) continue
            val name = inst.substringBefore("._")
            val t = txt[inst.lowercase()]
            val d = NasFound(
                address, name = name, host = s?.target?.trimEnd('.') ?: "", model = t?.get("model") ?: "",
                services = setOf(service),
                webdavHttp = if (service == "webdav") s?.port ?: 0 else 0,
                webdavHttps = if (service == "webdavs") s?.port ?: 0 else 0
            )
            val prev = out[address]
            out[address] = if (prev == null) d else {
                val m = prev.merge(d)
                if (service == "smb") m.copy(name = name) else m.copy(name = prev.name.ifEmpty { name })
            }
        }
        return out.values.toList()
    }

    // ------------------------------------------------------------------ Netz-Helfer
    private fun lanInterfaces(): List<NetworkInterface> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && it.inetAddresses.toList().any { a -> a is Inet4Address } }
    }.getOrDefault(emptyList())

    fun localIPv4(): List<String> = lanInterfaces().flatMap { ni -> ni.inetAddresses.toList().filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress } }

    fun privateIp(ip: String) = Regex("^(10\\.|192\\.168\\.|172\\.(1[6-9]|2\\d|3[01])\\.|100\\.(6[4-9]|[7-9]\\d|1[01]\\d|12[0-7])\\.)").containsMatchIn(ip)

    fun tcpOpen(host: String, port: Int, timeoutMs: Int = 450): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs); true }
    } catch (_: Exception) { false }

    /** Port 445 im eigenen /24-Netz abklopfen (nur private Netze) */
    fun scanSubnets(port: Int = 445, timeoutMs: Int = 450, extra: List<String> = emptyList()): List<String> {
        val ips = LinkedHashSet(extra)
        for (own in localIPv4()) {
            if (!privateIp(own)) continue
            val p = own.split('.')
            for (i in 1 until 255) { val ip = "${p[0]}.${p[1]}.${p[2]}.$i"; if (ip != own) ips.add(ip) }
        }
        val list = ips.toList()
        val ex = Executors.newFixedThreadPool(64)
        try {
            val fut = list.map { ip -> ex.submit<Boolean> { tcpOpen(ip, port, timeoutMs) } }
            return list.filterIndexed { i, _ -> runCatching { fut[i].get() }.getOrDefault(false) }
        } finally { ex.shutdownNow() }
    }

    /** Nur zum Lesen der (öffentlichen) Startseite der NAS-Weboberfläche – es werden keine Anmeldedaten geschickt */
    private val readOnlyTls: SSLContext by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }), SecureRandom())
        }
    }

    private fun httpGet(url: String, timeoutMs: Int = 1500): Pair<String, String>? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        if (c is HttpsURLConnection) { c.sslSocketFactory = readOnlyTls.socketFactory; c.setHostnameVerifier { _, _ -> true } }
        c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
        c.setRequestProperty("User-Agent", "FluxPlayer")
        c.instanceFollowRedirects = true
        try {
            val stream = if (c.responseCode >= 400) c.errorStream else c.inputStream
            val body = stream?.use { s -> val b = ByteArray(65536); var n = 0; while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }; String(b, 0, n, Charsets.UTF_8) } ?: ""
            (c.getHeaderField("Server") ?: "") to body
        } finally { c.disconnect() }
    } catch (_: Exception) { null }

    fun modelName(text: String): String {
        val m = MODEL_RE.find(text) ?: return ""
        return m.groupValues[1].uppercase().replace(Regex("\\s*(PLUS|PRO)$"), " $1").replace(" PLUS", " Plus").replace(" PRO", " Pro")
    }

    /** Ist das eine UGOS-Weboberfläche? (UGREEN-NAS: Port 9999 bzw. 9443) → (Adresse, Modell) */
    fun ugosCheck(host: String, httpPort: Int = 9999, httpsPort: Int = 9443): Pair<String, String>? {
        for ((proto, port) in listOf("http" to httpPort, "https" to httpsPort)) {
            if (port <= 0 || !tcpOpen(host, port, 700)) continue
            val h = if (host.contains(':')) "[$host]" else host
            val r = httpGet("$proto://$h:$port/") ?: continue
            val text = "${r.first} ${r.second}"
            if (UGREEN_RE.containsMatchIn(text)) return "$proto://$host:$port/" to modelName(text)
        }
        return null
    }

    /** Ein Gerät genauer ansehen */
    fun probe(host: String, o: Options = Options()): NasFound {
        val ex = Executors.newFixedThreadPool(4)
        try {
            val smbF = ex.submit<Boolean> { tcpOpen(host, o.smbPort, 1500) }
            val ugosF = ex.submit<Pair<String, String>?> { if (o.skipUgos) null else ugosCheck(host, o.ugosHttp, o.ugosHttps) }
            val davF = ex.submit<Boolean> { o.webdavHttp > 0 && tcpOpen(host, o.webdavHttp, 700) }
            val davsF = ex.submit<Boolean> { o.webdavHttps > 0 && tcpOpen(host, o.webdavHttps, 700) }
            var d = NasFound(host)
            if (smbF.get()) {
                d = d.copy(smb = true)
                runCatching { SmbPeekProbe.peek(host, o.smbPort, 4000) }.getOrNull()?.let {
                    d = d.copy(name = it.name, dnsName = it.dnsName, serverGuid = it.serverGuid)
                }
            }
            if (davF.get()) d = d.copy(webdavHttp = o.webdavHttp)
            if (davsF.get()) d = d.copy(webdavHttps = o.webdavHttps)
            ugosF.get()?.let { (web, model) -> d = d.copy(ugreen = true, web = web, model = model) }
            if (!d.ugreen && UGREEN_RE.containsMatchIn("${d.name} ${d.dnsName}")) d = d.copy(ugreen = true)
            if (d.model.isEmpty()) d = d.copy(model = modelName("${d.name} ${d.dnsName}"))
            return d
        } finally { ex.shutdownNow() }
    }

    /** NAS suchen; [onDevice] meldet jedes Gerät, sobald es bekannt ist (aus einem Hintergrund-Thread) */
    fun discover(o: Options = Options(), onDevice: (NasFound) -> Unit = {}): List<NasFound> {
        val found = ConcurrentHashMap<String, NasFound>()
        fun report(d: NasFound) {
            val m = found.compute(d.address) { _, prev -> prev?.merge(d) ?: d }!!
            onDevice(m)
        }
        val ex = Executors.newFixedThreadPool(2)
        val recordsF = ex.submit<List<Record>> { mdns(o.timeoutMs, o.mdnsTargets) }
        val scannedF = ex.submit<List<String>> { if (o.scan) scanSubnets(o.smbPort, 450, o.extra) else emptyList() }
        val records = runCatching { recordsF.get() }.getOrDefault(emptyList())
        val scanned = runCatching { scannedF.get() }.getOrDefault(emptyList())
        ex.shutdownNow()
        val viaMdns = devicesFromRecords(records).filter {
            "smb" in it.services || "webdav" in it.services || "webdavs" in it.services || UGREEN_RE.containsMatchIn("${it.name} ${it.model}")
        }
        for (d in viaMdns) report(d.copy(ugreen = UGREEN_RE.containsMatchIn("${d.name} ${d.host} ${d.model}")))
        val hosts = LinkedHashSet<String>().apply { addAll(viaMdns.map { it.address }); addAll(scanned); addAll(o.extra) }.toList()
        val pool = Executors.newFixedThreadPool(8)
        try {
            hosts.map { h ->
                pool.submit {
                    val p = probe(h, o)
                    if (p.smb || p.ugreen || p.webdavHttp != 0 || p.webdavHttps != 0) {
                        val prevName = found[h]?.name.orEmpty()
                        report(p.copy(name = prevName.ifEmpty { p.name.ifEmpty { p.dnsName.ifEmpty { h } } }))
                    }
                }
            }.forEach { runCatching { it.get(30, TimeUnit.SECONDS) } }
        } finally { pool.shutdownNow() }
        return found.values.sortedWith(compareBy<NasFound>({ !it.ugreen }, { it.name.lowercase() }))
    }
}
