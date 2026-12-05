package com.hexotronic.fluxplayer.nas

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.security.KeyStore
import java.security.SecureRandom
import java.text.Collator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Gespeichertes NAS (ohne Passwort – das liegt verschlüsselt getrennt) */
data class NasEntry(
    val id: String = "",
    val proto: String = "smb",
    val name: String = "",
    val host: String = "",
    val port: Int = 445,
    val url: String = "",
    val user: String = "",
    val domain: String = "",
    val serverGuid: String = "",
    val ugreen: Boolean = false,
    val model: String = "",
    val web: String = "",
    val trust: NasTrust? = null,
    val addedAt: Long = 0
) {
    val guest get() = user.isEmpty()
    val isDav get() = proto == "webdav"

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("proto", proto); put("name", name); put("host", host); put("port", port); put("url", url)
        put("user", user); put("domain", domain); put("serverGuid", serverGuid); put("ugreen", ugreen); put("model", model)
        put("web", web); put("addedAt", addedAt)
        trust?.let { put("trust", JSONObject().put("fingerprint", it.fingerprint).put("pem", it.pem)) }
    }

    companion object {
        fun fromJson(o: JSONObject) = NasEntry(
            o.optString("id"), o.optString("proto", "smb"), o.optString("name"), o.optString("host"), o.optInt("port", 445),
            o.optString("url"), o.optString("user"), o.optString("domain"), o.optString("serverGuid"), o.optBoolean("ugreen"),
            o.optString("model"), o.optString("web"),
            o.optJSONObject("trust")?.let { NasTrust(it.optString("fingerprint"), it.optString("pem")) },
            o.optLong("addedAt")
        )
    }
}

data class NasFolder(val name: String, val src: String, val mtime: Long = 0, val comment: String = "")
data class NasFile(val name: String, val src: String, val size: Long, val mtime: Long, val kind: String)
data class NasListing(val folders: List<NasFolder>, val files: List<NasFile>, val hidden: Int, val share: Boolean = false)
data class NasSubtitle(val src: String, val name: String, val lang: String, val forced: Boolean, val label: String)
data class NasTestResult(val entry: NasEntry, val roots: List<NasShare>, val info: SmbInfo?)

/** Liest beliebige Stücke einer NAS-Datei (SMB oder WebDAV) */
interface NasReader : Closeable {
    val size: Long
    fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int
}

/** Passwörter: AES-GCM mit Schlüssel im Android-Keystore (verlässt das Gerät nie) */
interface NasSecrets {
    fun get(id: String): String?
    fun set(id: String, password: String?)
}

class KeystoreSecrets(private val sp: SharedPreferences) : NasSecrets {
    private val key: SecretKey by lazy { keystoreKey() ?: fallbackKey() }

    private fun keystoreKey(): SecretKey? = try {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            generateKey()
        }
    } catch (_: Exception) { null }

    // Nur wenn es keinen Keystore gibt (Testumgebung, sehr alte/kaputte Geräte): Schlüssel in den App-Daten
    private fun fallbackKey(): SecretKey {
        val raw = sp.getString("k", null)?.let { Base64.decode(it, Base64.NO_WRAP) }
            ?: ByteArray(32).also { SecureRandom().nextBytes(it); sp.edit().putString("k", Base64.encodeToString(it, Base64.NO_WRAP)).apply() }
        return SecretKeySpec(raw, "AES")
    }

    override fun get(id: String): String? {
        val v = sp.getString("pw_$id", null) ?: return null
        return try {
            val b = Base64.decode(v, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, b, 0, 12))
            String(c.doFinal(b, 12, b.size - 12), Charsets.UTF_8)
        } catch (_: Exception) { null }
    }

    override fun set(id: String, password: String?) {
        if (password == null) { sp.edit().remove("pw_$id").apply(); return }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key)
        val out = c.iv + c.doFinal(password.toByteArray(Charsets.UTF_8))
        sp.edit().putString("pw_$id", Base64.encodeToString(out, Base64.NO_WRAP)).apply()
    }

    companion object { const val ALIAS = "flux_nas_pw" }
}

/**
 * NAS-Verwaltung auf dem Handy – gleiche Regeln wie am PC (desktop/src/main/nas/index.js): gespeicherte Geräte,
 * Verbindungen (SMB/WebDAV) mit Leerlauf-Trennung, Ordner durchsuchen, Untertitel finden, NAS nach IP-Wechsel über
 * die Server-GUID wiederfinden. Adressen im Player: nas://<id>/<Freigabe>/<Ordner>/<Datei> (SMB) bzw. nas://<id>/<Pfad>.
 */
class NasManager(private val sp: SharedPreferences, private val secrets: NasSecrets) {
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private val conns = ConcurrentHashMap<String, Conn>()
    private val timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "nas-idle").apply { isDaemon = true } }
    /** für Tests: Suche nach umgezogenen NAS */
    var discoverOptions = NasDiscovery.Options()

    private inner class Conn(val entry: NasEntry) {
        val smb: NasSmbClient? = if (entry.isDav) null else NasSmbClient(entry.host, entry.port, entry.user, secrets.get(entry.id).orEmpty(), entry.domain.ifEmpty { null })
        val dav: NasWebDavClient? = if (entry.isDav) NasWebDavClient(entry.url, entry.user, secrets.get(entry.id).orEmpty(), entry.trust) else null
        val refs = java.util.concurrent.atomic.AtomicInteger()
        @Volatile var idle: ScheduledFuture<*>? = null
        fun close() { runCatching { smb?.close() }; runCatching { dav?.close() } }
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    // ---------------------------------------------------------------- gespeicherte Geräte
    fun entries(): List<NasEntry> = try {
        val a = JSONArray(sp.getString("devices", "[]"))
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(NasEntry::fromJson) }.filter { it.id.isNotEmpty() }
    } catch (_: Exception) { emptyList() }

    fun entry(id: String): NasEntry = entries().firstOrNull { it.id == id } ?: throw NasException("NAS nicht mehr eingerichtet", "ENODEV")

    fun hasPassword(id: String) = !secrets.get(id).isNullOrEmpty()

    private fun save(list: List<NasEntry>) {
        sp.edit().putString("devices", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).apply()
        listeners.forEach { runCatching { it() } }
    }

    private fun client(id: String): Conn {
        val c = conns.computeIfAbsent(id) { Conn(entry(id)) }
        touch(id, c)
        return c
    }

    private fun touch(id: String, c: Conn) {
        c.idle?.cancel(false)
        c.idle = timer.schedule({ if (c.refs.get() <= 0) drop(id) }, IDLE_MS, TimeUnit.MILLISECONDS)
    }

    fun drop(id: String) { conns.remove(id)?.let { it.idle?.cancel(false); it.close() } }

    /** Verbindung prüfen (ohne zu speichern); liefert Infos + erste Ebene */
    fun test(input: NasEntry, password: String): NasTestResult {
        val e = normalize(input)
        if (e.isDav) {
            NasWebDavClient(e.url, e.user, password, e.trust).use { c ->
                val roots = c.list().filter { it.dir && visible(it) }.map { NasShare(it.name) }
                return NasTestResult(e, roots, null)
            }
        }
        NasSmbClient(e.host, e.port, e.user, password, e.domain.ifEmpty { null }).use { c ->
            val info = c.connect()
            val roots = try { c.shares() } catch (_: NasException) { emptyList() }
            return NasTestResult(e.copy(serverGuid = info.serverGuid), roots, info)
        }
    }

    /** Gerät speichern (vorher prüfen); password == null beim Bearbeiten = gespeichertes Passwort behalten */
    fun add(input: NasEntry, password: String?, skipTest: Boolean = false): Pair<NasEntry, List<NasShare>> {
        val pw = password ?: (if (input.id.isNotEmpty()) secrets.get(input.id) else null) ?: ""
        val r = if (skipTest) NasTestResult(normalize(input), emptyList(), null) else test(input, pw)
        val list = entries().toMutableList()
        val id = input.id.ifEmpty { "n" + ByteArray(5).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) } }
        val e = r.entry.copy(id = id, addedAt = System.currentTimeMillis())
        val i = list.indexOfFirst { it.id == id }
        if (i >= 0) list[i] = e else list.add(e)
        secrets.set(id, if (e.guest) null else pw)
        drop(id)
        save(list)
        return e to r.roots
    }

    fun update(id: String, patch: (NasEntry) -> NasEntry): NasEntry {
        val list = entries().toMutableList()
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) throw NasException("NAS nicht gefunden", "ENODEV")
        list[i] = patch(list[i]).copy(id = id)
        drop(id)
        save(list)
        return list[i]
    }

    fun remove(id: String) {
        drop(id)
        secrets.set(id, null)
        save(entries().filter { it.id != id })
    }

    /** Mit Neuversuch: hat das NAS eine neue IP bekommen (DHCP), über die Server-GUID wiederfinden */
    private fun <T> withConn(id: String, fn: (Conn) -> T): T {
        val c = client(id)
        try {
            return fn(c)
        } catch (e: NasException) {
            val lost = e.code in setOf("ETIMEDOUT", "EHOSTUNREACH", "ECONNREFUSED", "ENETUNREACH", "ENOTFOUND")
            if (!lost || c.entry.isDav || c.entry.serverGuid.isEmpty()) throw e
            relocate(id) ?: throw e
            return fn(client(id))
        }
    }

    fun relocate(id: String): String? {
        val e = entry(id)
        val opts = discoverOptions.copy(smbPort = if (e.port != 445) e.port else discoverOptions.smbPort)
        val hit = NasDiscovery.discover(opts).firstOrNull { it.serverGuid.isNotEmpty() && it.serverGuid == e.serverGuid && it.address != e.host } ?: return null
        update(id) { it.copy(host = hit.address) }
        return hit.address
    }

    // ---------------------------------------------------------------- durchsuchen
    fun roots(id: String): List<NasShare> = withConn(id) { c ->
        c.dav?.list()?.filter { it.dir && visible(it) }?.map { NasShare(it.name) } ?: c.smb!!.shares()
    }

    private fun readdir(id: String, segs: List<String>): List<NasItem> = withConn(id) { c ->
        c.dav?.list(segs) ?: c.smb!!.readdir(segs[0], segs.drop(1).joinToString("/"))
    }

    /** Ordnerinhalt sortiert: Ordner, dann Videos/Musik/Untertitel */
    fun list(id: String, segs: List<String> = emptyList()): NasListing {
        val e = entry(id)
        if (!e.isDav && segs.isEmpty()) {
            return NasListing(roots(id).sortedWith(compareBy(collator) { it.name }).map { NasFolder(it.name, makeSrc(id, listOf(it.name)), comment = it.comment) }, emptyList(), 0, share = true)
        }
        val folders = ArrayList<NasFolder>(); val files = ArrayList<NasFile>(); var hidden = 0
        for (x in readdir(id, segs)) {
            if (!visible(x)) { hidden++; continue }
            val src = makeSrc(id, segs + x.name)
            if (x.dir) folders.add(NasFolder(x.name, src, x.mtime))
            else kindOf(x.name)?.let { files.add(NasFile(x.name, src, x.size, x.mtime, it)) }
        }
        return NasListing(folders.sortedWith(compareBy(natural) { it.name }), files.sortedWith(compareBy(natural) { it.name }), hidden)
    }

    fun stat(src: String): NasItem {
        val (id, segs) = parseSrc(src)
        return withConn(id) { c -> c.dav?.stat(segs) ?: c.smb!!.stat(segs[0], segs.drop(1).joinToString("/")) }
    }

    /** Videos im selben Ordner (für „Weiter mit der nächsten Folge“ / Ordner als Wiedergabeliste) */
    fun siblings(src: String): List<NasFile> {
        val (id, segs) = parseSrc(src)
        if (segs.size < (if (entry(id).isDav) 1 else 2)) return emptyList()
        return list(id, segs.dropLast(1)).files.filter { it.kind != "sub" }
    }

    /** Untertitel neben dem Video (gleiche Regeln wie am PC, auch Subs/-Unterordner) */
    fun subtitlesFor(src: String): List<NasSubtitle> = subtitlesForAll(listOf(src))[src].orEmpty()

    /** Untertitel für mehrere Videos auf einmal – jeder Ordner wird nur einmal gelesen (Ordner als Wiedergabeliste) */
    fun subtitlesForAll(srcs: List<String>): Map<String, List<NasSubtitle>> {
        val memo = HashMap<Pair<String, List<String>>, List<NasItem>?>()
        fun dir(id: String, segs: List<String>): List<NasItem>? {
            val k = id to segs
            if (!memo.containsKey(k)) memo[k] = try { readdir(id, segs) } catch (_: NasException) { null }
            return memo[k]
        }
        return srcs.associateWith { src -> runCatching { subtitles(src, ::dir) }.getOrDefault(emptyList()) }
    }

    private fun subtitles(src: String, dir: (String, List<String>) -> List<NasItem>?): List<NasSubtitle> {
        val (id, segs) = parseSrc(src)
        val parent = segs.dropLast(1)
        val vname = segs.lastOrNull() ?: return emptyList()
        val vbase = vname.substringBeforeLast('.', vname)
        val want = normName(vbase)
        val out = ArrayList<NasSubtitle>()
        fun scan(names: List<String>, base: List<String>, loose: Boolean) {
            for (n in names) {
                if (extOf(n) !in SUB_EXT) continue
                if (!loose && !normName(n.substringBeforeLast('.')).startsWith(want)) continue
                val (lang, forced, label) = subtitleLabel(vbase, n)
                out.add(NasSubtitle(makeSrc(id, base + n), n, lang, forced, label))
            }
        }
        val entries = dir(id, parent) ?: return emptyList()
        scan(entries.filter { !it.dir }.map { it.name }, parent, false)
        for (d in entries.filter { it.dir && it.name.lowercase() in SUB_DIRS }) {
            val inner = dir(id, parent + d.name) ?: continue
            if (inner.any { it.dir && it.name == vbase }) dir(id, parent + d.name + vbase)?.let { scan(it.filter { x -> !x.dir }.map { x -> x.name }, parent + d.name + vbase, true) }
            else scan(inner.filter { !it.dir }.map { it.name }, parent + d.name, false)
        }
        fun rank(s: NasSubtitle) = (if (s.forced) 10 else 0) + when (s.lang) { "Deutsch" -> 0; "Englisch" -> 1; "" -> 3; else -> 2 }
        return out.sortedWith(compareBy<NasSubtitle>({ rank(it) }).thenBy(natural) { it.name })
    }

    /** Datei lesen (Player, „An Gerät senden“, Ausschnitt) */
    fun open(src: String): NasReader {
        val (id, segs) = parseSrc(src)
        val c = client(id)
        c.refs.incrementAndGet()
        val inner: NasReader = try {
            withConn(id) { cc ->
                if (cc.dav != null) DavReader(cc.dav, segs)
                else {
                    val f = cc.smb!!.open(segs[0], segs.drop(1).joinToString("/"))
                    object : NasReader {
                        override val size = f.size
                        override fun read(pos: Long, buf: ByteArray, off: Int, len: Int) = f.read(pos, buf, off, len)
                        override fun close() = f.close()
                    }
                }
            }
        } catch (e: Exception) { c.refs.decrementAndGet(); throw e }
        return object : NasReader by inner {
            private var closed = false
            override fun close() {
                if (closed) return
                closed = true
                runCatching { inner.close() }
                c.refs.decrementAndGet()
                touch(id, c)
            }
        }
    }

    /** Ganze (kleine) Datei – Untertitel, Wiedergabelisten */
    fun readFile(src: String, max: Long = 8L * 1024 * 1024): ByteArray = open(src).use { r ->
        if (r.size > max) throw NasException("Datei zu groß", "EFBIG")
        val out = java.io.ByteArrayOutputStream()
        val b = ByteArray(65536); var pos = 0L
        while (true) {
            val n = r.read(pos, b, 0, b.size)
            if (n <= 0) break
            out.write(b, 0, n); pos += n
            if (pos > max) throw NasException("Datei zu groß", "EFBIG")
        }
        out.toByteArray()
    }

    /** Als Strom ab einer Stelle („An Gerät senden“) */
    fun inputStream(src: String, from: Long = 0): InputStream {
        val r = open(src)
        return object : InputStream() {
            private var pos = from
            private val one = ByteArray(1)
            override fun read(): Int = if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 255
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val n = r.read(pos, b, off, minOf(len, 1024 * 1024))
                if (n > 0) pos += n
                return n
            }
            override fun skip(n: Long): Long { val k = if (r.size >= 0) minOf(n, r.size - pos).coerceAtLeast(0) else n; pos += k; return k }
            override fun close() = r.close()
        }
    }

    fun close() {
        conns.keys.toList().forEach { drop(it) }
        timer.shutdownNow()
    }

    /** WebDAV-Datei: hält einen offenen Strom und öffnet beim Spulen per Range neu */
    private class DavReader(private val c: NasWebDavClient, private val segs: List<String>) : NasReader {
        private var stream: InputStream? = null
        private var streamPos = -1L
        override val size: Long = c.stat(segs).size

        @Synchronized
        override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
            if (size in 0..pos) return -1
            for (attempt in 0..1) {
                try {
                    if (stream == null || pos != streamPos) {
                        // kleine Sprünge nach vorne lesen wir weg, statt neu anzufragen
                        val s = stream
                        if (s != null && pos > streamPos && pos - streamPos < 256 * 1024) {
                            var left = pos - streamPos
                            val skip = ByteArray(16384)
                            while (left > 0) { val n = s.read(skip, 0, minOf(skip.size.toLong(), left).toInt()); if (n < 0) break; left -= n; streamPos += n }
                        }
                        if (stream == null || pos != streamPos) {
                            runCatching { stream?.close() }
                            stream = c.get(segs, pos).first
                            streamPos = pos
                        }
                    }
                    var done = 0
                    while (done < len) {
                        val n = stream!!.read(buf, off + done, len - done)
                        if (n < 0) break
                        done += n
                        if (done > 0 && n < 8192) break // nicht blockieren, wenn schon Daten da sind
                    }
                    streamPos += done
                    return if (done == 0) -1 else done
                } catch (e: IOException) {
                    runCatching { stream?.close() }; stream = null
                    if (attempt == 1 || e is NasException) throw (e as? NasException ?: NasException("Verbindung zum NAS abgebrochen", "ECONNRESET", cause = e))
                }
            }
            return -1
        }

        @Synchronized
        override fun close() { runCatching { stream?.close() }; stream = null }
    }

    companion object {
        const val IDLE_MS = 5 * 60 * 1000L

        @Volatile private var instance: NasManager? = null

        fun get(context: Context): NasManager = instance ?: synchronized(this) {
            instance ?: run {
                val sp = context.applicationContext.getSharedPreferences("flux_nas", Context.MODE_PRIVATE)
                NasManager(sp, KeystoreSecrets(context.applicationContext.getSharedPreferences("flux_nas_keys", Context.MODE_PRIVATE)))
            }.also { instance = it }
        }

        /** nur für Tests */
        fun setInstanceForTest(m: NasManager?) { instance = m }

        val VIDEO_EXT = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "ts", "m2ts", "wmv", "mpg", "mpeg", "flv", "3gp", "ogv", "mts", "vob", "divx", "rmvb")
        val AUDIO_EXT = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma")
        val SUB_EXT = setOf("srt", "vtt", "ass", "ssa")
        val SUB_DIRS = setOf("subs", "sub", "subtitles", "untertitel")
        // Papierkorb, Vorschaubilder & Co. der NAS-Systeme (UGOS, Synology, QNAP, Windows, macOS) nicht anzeigen
        private val SYSTEM_RE = Regex("^(#recycle|@eaDir|\\.@__thumb|@Recycle|@Recently-Snapshot|lost\\+found|\\\$RECYCLE\\.BIN|System Volume Information|\\.Trash.*|\\.ugreen.*|@appstore|@docker)$", RegexOption.IGNORE_CASE)
        fun visible(x: NasItem) = !x.hidden && !SYSTEM_RE.matches(x.name)
        fun extOf(n: String) = n.substringAfterLast('.', "").lowercase().takeIf { !it.contains('/') } ?: ""
        fun kindOf(n: String): String? = when (extOf(n)) { in VIDEO_EXT -> "video"; in AUDIO_EXT -> "audio"; in SUB_EXT -> "sub"; else -> null }
        fun isNas(s: String?) = s != null && s.startsWith("nas://", ignoreCase = true)

        private val collator: Collator = Collator.getInstance(Locale.GERMAN).apply { strength = Collator.PRIMARY }
        /** „Folge 2“ vor „Folge 10“ (wie localeCompare mit numeric am PC) */
        val natural: Comparator<String> = Comparator { a, b ->
            val ra = Regex("\\d+|\\D+").findAll(a).map { it.value }.toList()
            val rb = Regex("\\d+|\\D+").findAll(b).map { it.value }.toList()
            for (i in 0 until minOf(ra.size, rb.size)) {
                val x = ra[i]; val y = rb[i]
                val c = if (x[0].isDigit() && y[0].isDigit()) x.trimStart('0').length.compareTo(y.trimStart('0').length).takeIf { it != 0 } ?: x.trimStart('0').compareTo(y.trimStart('0'))
                else collator.compare(x, y)
                if (c != 0) return@Comparator c
            }
            ra.size.compareTo(rb.size)
        }

        // ------------------------------------------------------------ nas://-Adressen (gleich kodiert wie am PC)
        /** Pfadteile bleiben lesbar; nur Steuerzeichen, %, /, ?, # und \ werden kodiert */
        fun enc(s: String): String {
            val sb = StringBuilder()
            for (ch in s) {
                if (ch == '%' || ch == '/' || ch == '?' || ch == '#' || ch == '\\' || ch.code < 0x20) sb.append("%%%02X".format(ch.code)) else sb.append(ch)
            }
            return sb.toString()
        }

        /** wie decodeURIComponent; ungültige Folgen bleiben unverändert */
        fun dec(s: String): String {
            if (!s.contains('%')) return s
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < s.length) {
                if (s[i] == '%') {
                    if (i + 2 >= s.length) return s
                    out.write(s.substring(i + 1, i + 3).toIntOrNull(16) ?: return s)
                    i += 3
                } else {
                    val cp = s.codePointAt(i)
                    out.write(String(Character.toChars(cp)).toByteArray(Charsets.UTF_8))
                    i += Character.charCount(cp)
                }
            }
            return try {
                Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(out.toByteArray())).toString()
            } catch (_: Exception) { s }
        }

        fun makeSrc(id: String, segs: List<String>) = "nas://${enc(id)}/" + segs.joinToString("/") { enc(it) }

        /** nas://id/a/b → (id, [a, b]) */
        fun parseSrc(src: String): Pair<String, List<String>> {
            val m = Regex("^nas://([^/]+)/?(.*)$", RegexOption.IGNORE_CASE).find(src) ?: throw NasException("Keine NAS-Adresse", "EINVAL")
            val segs = m.groupValues[2].split('/').filter { it.isNotEmpty() }.map { dec(it) }
            if (segs.any { it == ".." || it == "." }) throw NasException("Ungültiger Pfad", "EINVAL")
            return dec(m.groupValues[1]) to segs
        }

        fun titleOf(src: String): String = runCatching { parseSrc(src).second.lastOrNull() }.getOrNull()?.substringBeforeLast('.') ?: src

        /** Eingaben säubern (wie NasManager.normalize am PC) */
        fun normalize(input: NasEntry): NasEntry {
            var e = input.copy(user = input.user.trim())
            if (e.isDav) {
                var url = e.url.trim()
                if (url.isEmpty() && e.host.isNotEmpty()) url = "https://${e.host}:${if (e.port in 1..65535 && e.port != 445) e.port else 5006}/"
                if (!Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(url)) url = "https://$url"
                val u = try { java.net.URI(url) } catch (_: Exception) { throw NasException("Ungültige WebDAV-Adresse", "EINVAL") }
                if (u.host.isNullOrEmpty()) throw NasException("Bitte die Adresse des NAS eingeben (z. B. https://192.168.1.20:5006)", "EINVAL")
                if (u.rawPath.isNullOrEmpty()) url += "/"
                e = e.copy(url = url, host = u.host, port = if (u.port > 0) u.port else if (url.startsWith("https", true)) 443 else 80)
            } else {
                var host = e.host.trim().replace(Regex("^smb://", RegexOption.IGNORE_CASE), "").replace(Regex("^\\\\\\\\"), "")
                var port = if (e.port in 1..65535) e.port else 445
                val m = Regex("^\\[?([^\\]]+?)\\]?(?::(\\d+))?(?:[\\\\/].*)?$").find(host)
                if (m != null) { host = m.groupValues[1]; if (m.groupValues[2].isNotEmpty()) port = m.groupValues[2].toInt() }
                if (host.isEmpty()) throw NasException("Bitte die Adresse des NAS eingeben (z. B. 192.168.1.20)", "EINVAL")
                e = e.copy(host = host, port = port)
            }
            return e.copy(name = e.name.trim().ifEmpty { e.host })
        }

        private val LANG_NAMES = mapOf(
            "de" to "Deutsch", "ger" to "Deutsch", "deu" to "Deutsch", "german" to "Deutsch", "en" to "Englisch", "eng" to "Englisch", "english" to "Englisch",
            "fr" to "Französisch", "fre" to "Französisch", "fra" to "Französisch", "es" to "Spanisch", "spa" to "Spanisch", "it" to "Italienisch", "ita" to "Italienisch",
            "ja" to "Japanisch", "jpn" to "Japanisch", "nl" to "Niederländisch", "dut" to "Niederländisch", "pl" to "Polnisch", "pol" to "Polnisch",
            "pt" to "Portugiesisch", "por" to "Portugiesisch", "ru" to "Russisch", "rus" to "Russisch", "tr" to "Türkisch", "tur" to "Türkisch",
            "zh" to "Chinesisch", "chi" to "Chinesisch", "zho" to "Chinesisch", "ko" to "Koreanisch", "kor" to "Koreanisch", "ar" to "Arabisch", "ara" to "Arabisch",
            "sv" to "Schwedisch", "swe" to "Schwedisch"
        )

        private fun normName(s: String) = s.lowercase().replace(Regex("[\\s._\\-\\[\\]()]+"), " ").trim()

        /** Sprache aus „Film.de.srt“ / „Film.German.forced.srt“ → (Sprache, erzwungen, Anzeige) */
        fun subtitleLabel(videoBase: String, file: String): Triple<String, Boolean, String> {
            val base = file.substringBeforeLast('.')
            var rest = if (base.length > videoBase.length && base.lowercase().startsWith(videoBase.lowercase())) base.substring(videoBase.length) else base
            rest = rest.replace(Regex("^[\\s._-]+"), "")
            val parts = rest.split(Regex("[\\s._-]+")).filter { it.isNotEmpty() }
            val names = LANG_NAMES.values.toSet()
            var lang = ""
            for (p in parts) {
                val k = p.lowercase()
                LANG_NAMES[k]?.let { lang = it }
                if (lang.isEmpty()) names.firstOrNull { it.lowercase() == k }?.let { lang = it }
                if (lang.isNotEmpty()) break
            }
            val forced = parts.any { it.equals("forced", true) }
            val label = listOf(lang.ifEmpty { rest.ifEmpty { "Untertitel" } }, if (forced) "(erzwungen)" else "").filter { it.isNotEmpty() }.joinToString(" ")
            return Triple(lang, forced, "$label · ${extOf(file).uppercase()}")
        }
    }
}
