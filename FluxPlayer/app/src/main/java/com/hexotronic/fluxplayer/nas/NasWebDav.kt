package com.hexotronic.fluxplayer.nas

import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Hinterlegtes NAS-Zertifikat: SHA-256-Fingerabdruck (wie am PC „AB:CD:…“) + PEM */
data class NasTrust(val fingerprint: String, val pem: String = "")

/** Zertifikat, das beim Verbinden gesehen wurde (für die Rückfrage „Diesem Zertifikat vertrauen?“) */
data class NasCert(val fingerprint: String, val pem: String, val subject: String, val validTo: Long)

class NasCertException(message: String, code: String, val cert: NasCert?) : NasException(message, code)

/**
 * WebDAV (RFC 4918) – UGOS: Systemsteuerung → Dateidienste → WebDAV, Port 5005 (HTTP) / 5006 (HTTPS). Für unterwegs
 * (Portfreigabe, DDNS, VPN). Basic oder Digest; selbst signierte Zertifikate werden nach Rückfrage per Fingerabdruck
 * fest hinterlegt und dann nur genau dieses Zertifikat akzeptiert – gleiche Regeln wie am PC (webdav.js).
 */
class NasWebDavClient(
    url: String,
    private val user: String = "",
    private val password: String = "",
    val trust: NasTrust? = null,
    private val timeoutMs: Long = 15000
) : Closeable {
    val base: URI
    private val basePath: String
    private val https: Boolean
    @Volatile private var auth: Challenge? = null
    @Volatile private var nc = 0
    /** zuletzt gesehene Zertifikatskette (auch wenn sie abgelehnt wurde) */
    @Volatile private var seenChain: Array<X509Certificate>? = null
    private val client: OkHttpClient

    init {
        var u = url.trim()
        if (!u.matches(Regex("^https?://.*", RegexOption.IGNORE_CASE))) {
            if (u.contains("://")) throw NasException("WebDAV-Adresse muss mit http:// oder https:// beginnen", "EINVAL")
            u = "https://$u"
        }
        base = URI(u)
        https = base.scheme.equals("https", true)
        basePath = (base.rawPath ?: "").trimEnd('/') + "/"
        val b = OkHttpClient.Builder()
            .connectTimeout(minOf(timeoutMs, 8000), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .retryOnConnectionFailure(true)
        if (https) {
            val tm = PinningTrustManager(trust) { seenChain = it }
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, arrayOf(tm), SecureRandom())
            b.sslSocketFactory(ctx.socketFactory, tm)
            // NAS-Zertifikate passen selten zur IP-Adresse: bei hinterlegtem Zertifikat zählt nur der Fingerabdruck
            if (trust != null) b.hostnameVerifier { _, _ -> true }
        }
        client = b.build()
    }

    private data class Challenge(val scheme: String, val params: Map<String, String>)

    fun url(segs: List<String>, dir: Boolean = false): String {
        if (segs.any { it == ".." }) throw NasException("Ungültiger Pfad", "EINVAL")
        var p = basePath + segs.filter { it.isNotEmpty() && it != "." }.joinToString("/") { enc(it) }
        if (dir && !p.endsWith("/")) p += "/"
        return p
    }

    private fun absolute(path: String): String {
        val port = if (base.port > 0) ":${base.port}" else ""
        val host = if (base.host.contains(':')) "[${base.host}]" else base.host
        return "${base.scheme}://$host$port$path"
    }

    private fun authHeader(method: String, path: String): String? {
        val a = auth ?: return null
        if (user.isEmpty()) return null
        if (a.scheme == "basic") return "Basic " + Base64.encodeToString("$user:$password".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val p = a.params
        val alg = (p["algorithm"] ?: "MD5").uppercase()
        val md = if (alg.startsWith("SHA-256")) "SHA-256" else "MD5"
        fun h(s: String) = MessageDigest.getInstance(md).digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val count = synchronized(this) { ++nc }
        val ncs = "%08x".format(count)
        val cnonce = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        var ha1 = h("$user:${p["realm"]}:$password")
        if (alg.endsWith("-SESS")) ha1 = h("$ha1:${p["nonce"]}:$cnonce")
        val ha2 = h("$method:$path")
        val qop = p["qop"]?.split(',')?.map { it.trim() }?.let { if ("auth" in it) "auth" else null }
        val response = if (qop != null) h("$ha1:${p["nonce"]}:$ncs:$cnonce:$qop:$ha2") else h("$ha1:${p["nonce"]}:$ha2")
        val f = mutableListOf(
            "username=\"${user.replace("\"", "\\\"")}\"", "realm=\"${p["realm"]}\"", "nonce=\"${p["nonce"]}\"",
            "uri=\"$path\"", "response=\"$response\"", "algorithm=${p["algorithm"] ?: "MD5"}"
        )
        p["opaque"]?.let { f.add("opaque=\"$it\"") }
        if (qop != null) { f.add("qop=$qop"); f.add("nc=$ncs"); f.add("cnonce=\"$cnonce\"") }
        return "Digest " + f.joinToString(", ")
    }

    /** Rohe Anfrage mit Anmeldung (Basic/Digest) und deutschen Fehlermeldungen; Antwort muss geschlossen werden */
    fun request(method: String, path: String, headers: Map<String, String> = emptyMap(), body: String? = null): Response {
        for (attempt in 0 until 3) {
            val rb = Request.Builder().url(absolute(path)).header("User-Agent", "FluxPlayer")
            headers.forEach { (k, v) -> rb.header(k, v) }
            authHeader(method, path)?.let { rb.header("Authorization", it) }
            rb.method(method, body?.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            val res = try { client.newCall(rb.build()).execute() } catch (e: IOException) { throw netError(e) }
            val code = res.code
            if (code == 401 && user.isNotEmpty() && attempt < 2) {
                val ch = parseChallenges(res.headers("WWW-Authenticate"))
                res.close()
                val pick = ch.firstOrNull { it.scheme == "digest" } ?: ch.firstOrNull { it.scheme == "basic" }
                    ?: throw NasException("Das NAS verlangt ein nicht unterstütztes Anmeldeverfahren", "EAUTH")
                val stale = auth?.scheme == "digest" && pick.params["stale"].equals("true", true)
                if (auth != null && !stale && attempt > 0) throw NasException("Benutzername oder Passwort falsch", "EAUTH")
                auth = pick
                synchronized(this) { nc = 0 }
                continue
            }
            if (code >= 400) {
                res.close()
                throw when (code) {
                    401 -> NasException(if (user.isNotEmpty()) "Benutzername oder Passwort falsch" else "Anmeldung nötig – bitte Benutzername und Passwort eingeben", "EAUTH")
                    403 -> NasException("Kein Zugriff – dieser Benutzer darf hier nicht lesen", "EACCES")
                    404 -> NasException("Datei oder Ordner nicht gefunden", "ENOENT")
                    405 -> if (method == "PROPFIND") NasException("Hier ist kein WebDAV eingeschaltet (UGOS: Systemsteuerung → Dateidienste → WebDAV)", "ENOTDAV") else NasException("NAS meldet HTTP 405", "EHTTP")
                    416 -> NasException("Bereich außerhalb der Datei", "ERANGE")
                    else -> NasException("NAS meldet HTTP $code", "EHTTP")
                }
            }
            return res
        }
        throw NasException("Anmeldung fehlgeschlagen", "EAUTH")
    }

    private fun parseChallenges(raw: List<String>): List<Challenge> {
        val out = ArrayList<Challenge>()
        for (h in raw) {
            val parts = h.split(Regex(",?\\s*(?=\\b(?:Basic|Digest|Bearer|Negotiate|NTLM)\\b)", RegexOption.IGNORE_CASE)).filter { it.isNotBlank() }
            for (p in parts) {
                val m = Regex("^(\\w+)\\s*(.*)$", RegexOption.DOT_MATCHES_ALL).find(p.trim()) ?: continue
                val params = HashMap<String, String>()
                for (kv in Regex("(\\w+)=(\"([^\"]*)\"|[^,\\s]*)").findAll(m.groupValues[2])) {
                    params[kv.groupValues[1].lowercase()] = if (kv.groupValues[2].startsWith("\"")) kv.groupValues[3] else kv.groupValues[2]
                }
                out.add(Challenge(m.groupValues[1].lowercase(), params))
            }
        }
        return out
    }

    private fun netError(e: IOException): NasException {
        if (e is NasException) return e
        val host = base.host
        val chain = seenChain
        val certProblem = e is SSLHandshakeException || generateSequence<Throwable>(e) { it.cause }.any { it is CertificateException }
        if (https && certProblem && chain != null && chain.isNotEmpty()) {
            val c = certOf(chain)
            return if (trust != null) NasCertException("Das Zertifikat des NAS hat sich geändert", "CERT_CHANGED", c)
            else NasCertException("Das NAS nutzt ein eigenes (selbst signiertes) Zertifikat", "CERT_UNTRUSTED", c)
        }
        val port = if (base.port > 0) base.port else if (https) 443 else 80
        return when (generateSequence<Throwable>(e) { it.cause }.firstOrNull { it is ConnectException || it is NoRouteToHostException || it is UnknownHostException || it is SocketTimeoutException } ?: e) {
            is ConnectException -> NasException("NAS $host lehnt die Verbindung ab – ist WebDAV auf dem NAS eingeschaltet (Port $port)?", "ECONNREFUSED", cause = e)
            is NoRouteToHostException -> NasException("NAS $host ist nicht erreichbar", "EHOSTUNREACH", cause = e)
            is UnknownHostException -> NasException("NAS „$host“ nicht gefunden", "ENOTFOUND", cause = e)
            is SocketTimeoutException -> NasException("NAS $host antwortet nicht", "ETIMEDOUT", cause = e)
            is SSLException -> NasException("Verschlüsselte Verbindung zu $host nicht möglich – Port und http/https prüfen", "EPROTO", cause = e)
            else -> NasException("Verbindung zu $host abgebrochen", "ECONNRESET", cause = e)
        }
    }

    /** Zertifikat ansehen (ohne Anmeldedaten zu schicken) */
    fun certificate(): NasCert? {
        if (!https) return null
        seenChain = null
        try { request("HEAD", basePath).close() } catch (_: NasException) { /* egal – die Kette ist gesehen */ }
        return seenChain?.let { certOf(it) }
    }

    private val propfindList = "<?xml version=\"1.0\" encoding=\"utf-8\"?><D:propfind xmlns:D=\"DAV:\"><D:prop><D:resourcetype/><D:getcontentlength/><D:getlastmodified/><D:displayname/></D:prop></D:propfind>"

    /** Ordnerinhalt (ohne den Ordner selbst) */
    fun list(segs: List<String> = emptyList()): List<NasItem> {
        val path = url(segs, dir = true)
        val xml = request("PROPFIND", path, mapOf("Depth" to "1"), propfindList).use { it.body.string() }
        val self = decodePath(path).trimEnd('/')
        return parseMultistatus(xml)
            .filter { decodePath(hrefPath(it.href)).trimEnd('/') != self && it.name.isNotEmpty() }
            .map { NasItem(it.name, it.dir, it.size, it.mtime, it.name.startsWith(".")) }
    }

    fun stat(segs: List<String>): NasItem {
        val xml = request("PROPFIND", url(segs), mapOf("Depth" to "0"), propfindList).use { it.body.string() }
        val e = parseMultistatus(xml).firstOrNull() ?: throw NasException("Datei oder Ordner nicht gefunden", "ENOENT")
        return NasItem(segs.lastOrNull() ?: "", e.dir, e.size, e.mtime)
    }

    /** GET ab `from` (optional bis `to` einschließlich); Strom + Gesamtgröße (falls bekannt) */
    fun get(segs: List<String>, from: Long = 0, to: Long = -1): Pair<InputStream, Long> {
        val h = if (from > 0 || to >= 0) mapOf("Range" to "bytes=$from-${if (to >= 0) to.toString() else ""}") else emptyMap()
        val res = request("GET", url(segs), h)
        val body = res.body
        var total = -1L
        if (res.code == 206) {
            res.header("Content-Range")?.substringAfter('/')?.toLongOrNull()?.let { total = it }
        } else {
            total = body.contentLength()
            if (from > 0) {
                // Server ohne Range: bis zur Stelle überspringen
                val s = body.byteStream()
                var left = from
                while (left > 0) { val n = s.skip(left); if (n <= 0) { if (s.read() < 0) break; left-- } else left -= n }
            }
        }
        return body.byteStream() to total
    }

    fun readAll(segs: List<String>, max: Long = 8L * 1024 * 1024): ByteArray {
        val (s, _) = get(segs)
        s.use {
            val out = java.io.ByteArrayOutputStream()
            val b = ByteArray(65536)
            while (true) {
                val n = it.read(b); if (n < 0) break
                out.write(b, 0, n)
                if (out.size() > max) throw NasException("Datei zu groß", "EFBIG")
            }
            return out.toByteArray()
        }
    }

    override fun close() {
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }

    companion object {
        /** Pfadteil kodieren wie encodeURIComponent */
        fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("%21", "!")
            .replace("%27", "'").replace("%28", "(").replace("%29", ")").replace("%7E", "~")

        private fun hrefPath(h: String): String = try { URI(h.replace(" ", "%20")).rawPath ?: h } catch (_: Exception) { h }
        private fun decodePath(p: String): String = try { URLDecoder.decode(p.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { p }

        data class DavEntry(val href: String, val dir: Boolean, val size: Long, val mtime: Long, val name: String)

        private val entities = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'")
        fun unxml(s: String): String = Regex("&(#x[0-9a-fA-F]+|#\\d+|\\w+);").replace(s) { m ->
            val e = m.groupValues[1]
            when {
                e.startsWith("#x") || e.startsWith("#X") -> String(Character.toChars(e.substring(2).toInt(16)))
                e.startsWith("#") -> String(Character.toChars(e.substring(1).toInt()))
                else -> entities[e] ?: m.value
            }
        }

        private fun tag(name: String) = Regex("<(?:[\\w.-]+:)?$name(?:\\s[^>]*)?>([\\s\\S]*?)</(?:[\\w.-]+:)?$name>", RegexOption.IGNORE_CASE)
        private val responseRe = Regex("<(?:[\\w.-]+:)?response(?:\\s[^>]*)?>([\\s\\S]*?)</(?:[\\w.-]+:)?response>", RegexOption.IGNORE_CASE)
        private val propstatRe = Regex("<(?:[\\w.-]+:)?propstat(?:\\s[^>]*)?>([\\s\\S]*?)</(?:[\\w.-]+:)?propstat>", RegexOption.IGNORE_CASE)
        private val collectionRe = Regex("<(?:[\\w.-]+:)?collection\\b", RegexOption.IGNORE_CASE)

        /** Multistatus-Antwort (gleiche Regeln wie parseMultistatus in webdav.js) */
        fun parseMultistatus(xml: String): List<DavEntry> {
            val out = ArrayList<DavEntry>()
            for (m in responseRe.findAll(xml)) {
                val block = m.groupValues[1]
                val href = tag("href").find(block)?.groupValues?.get(1) ?: continue
                val props = propstatRe.findAll(block).map { it.groupValues[1] }.filter { p ->
                    val st = tag("status").find(p)?.groupValues?.get(1) ?: "200"
                    Regex("\\s2\\d\\d\\s").containsMatchIn(" $st ") || !Regex("\\d{3}").containsMatchIn(st)
                }.toList()
                val all = props.joinToString("\n").ifEmpty { block }
                val dir = collectionRe.containsMatchIn(tag("resourcetype").find(all)?.groupValues?.get(1) ?: "")
                val len = tag("getcontentlength").find(all)?.groupValues?.get(1)?.trim()?.toLongOrNull() ?: 0L
                val mod = tag("getlastmodified").find(all)?.groupValues?.get(1)
                val disp = tag("displayname").find(all)?.groupValues?.get(1)
                val h = unxml(href.trim())
                val name = try {
                    decodePath(hrefPath(h).trimEnd('/').substringAfterLast('/'))
                } catch (_: Exception) { h.split('/').lastOrNull { it.isNotEmpty() } ?: "" }
                out.add(DavEntry(h, dir, len, mod?.let { parseHttpDate(unxml(it).trim()) } ?: 0L, name.ifEmpty { disp?.let { unxml(it) } ?: "" }))
            }
            return out
        }

        fun parseHttpDate(s: String): Long {
            for (f in listOf("EEE, dd MMM yyyy HH:mm:ss zzz", "EEEE, dd-MMM-yy HH:mm:ss zzz", "EEE MMM d HH:mm:ss yyyy", "yyyy-MM-dd'T'HH:mm:ss'Z'")) {
                try {
                    val df = SimpleDateFormat(f, Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }
                    return df.parse(s)?.time ?: continue
                } catch (_: Exception) { }
            }
            return 0L
        }

        fun fingerprint(c: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString(":") { "%02X".format(it) }

        fun pem(c: X509Certificate): String =
            "-----BEGIN CERTIFICATE-----\n" + Base64.encodeToString(c.encoded, Base64.NO_WRAP).chunked(64).joinToString("\n") + "\n-----END CERTIFICATE-----\n"

        fun certOf(chain: Array<X509Certificate>): NasCert {
            val leaf = chain[0]
            val top = chain.last()
            val dn = leaf.subjectX500Principal.name
            val subject = Regex("(?:^|,)CN=([^,]+)").find(dn)?.groupValues?.get(1) ?: Regex("(?:^|,)O=([^,]+)").find(dn)?.groupValues?.get(1) ?: dn
            return NasCert(fingerprint(leaf), pem(top), subject, leaf.notAfter.time)
        }
    }
}

/**
 * Ohne hinterlegtes Zertifikat: normale Prüfung (z. B. Let's-Encrypt über DDNS). Mit hinterlegtem Zertifikat: nur genau
 * dieser Fingerabdruck (Blatt oder ein Zertifikat der Kette) zählt. Die gesehene Kette wird für die Rückfrage gemerkt.
 */
private class PinningTrustManager(private val trust: NasTrust?, private val seen: (Array<X509Certificate>) -> Unit) : X509TrustManager {
    private val system: X509TrustManager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
        init(null as KeyStore?)
        trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("nicht unterstützt")

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        seen(chain)
        if (trust != null) {
            val want = trust.fingerprint.uppercase()
            if (chain.any { NasWebDavClient.fingerprint(it) == want }) return
            throw CertificateException("Zertifikat geändert")
        }
        system.checkServerTrusted(chain, authType)
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
}
