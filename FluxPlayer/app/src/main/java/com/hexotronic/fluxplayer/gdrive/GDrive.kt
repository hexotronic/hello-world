package com.hexotronic.fluxplayer.gdrive

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import com.hexotronic.fluxplayer.nas.KeystoreSecrets
import com.hexotronic.fluxplayer.nas.NasException
import com.hexotronic.fluxplayer.nas.NasManager
import com.hexotronic.fluxplayer.nas.NasReader
import com.hexotronic.fluxplayer.nas.NasSecrets
import com.hexotronic.fluxplayer.nas.NasSubtitle
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** Fehler mit Code wie am PC: EAUTH, ECLIENT, ENOCLIENT, ECANCEL, ENOENT, EPRIVATE, EBADLINK, ENOTVIDEO, EHTTP */
class GdException(message: String, code: String = "", val http: Int = 0, cause: Throwable? = null) : NasException(message, code, 0, cause)

data class GdAccount(val id: String, val email: String, val name: String, val expired: Boolean = false)
data class GdLink(val src: String, val name: String, val kind: String, val acct: String, val at: Long)
data class GdFolder(val name: String, val src: String, val drive: Boolean = false)
data class GdFile(val name: String, val src: String, val size: Long, val mtime: Long, val kind: String, val thumb: Boolean = false, val duration: Double = 0.0)
data class GdListing(val folders: List<GdFolder>, val files: List<GdFile>, val hidden: Int, val public: Boolean = false)
data class GdOpened(val kind: String, val src: String, val name: String, val acct: String, val listing: GdListing? = null)
data class GdSrc(val acct: String, val id: String, val rk: String, val name: String)
data class GdLinkRef(val id: String, val rk: String, val kind: String)

/** Adressen der Google-Dienste (in Tests: nachgebauter Server) */
data class GdEndpoints(val auth: String, val token: String, val revoke: String, val api: String, val download: String, val web: String) {
    companion object {
        val GOOGLE = GdEndpoints(
            "https://accounts.google.com/o/oauth2/v2/auth", "https://oauth2.googleapis.com/token", "https://oauth2.googleapis.com/revoke",
            "https://www.googleapis.com/drive/v3", "https://drive.usercontent.google.com/download", "https://drive.google.com"
        )
        fun at(base: String) = GdEndpoints("$base/o/oauth2/v2/auth", "$base/token", "$base/revoke", "$base/drive/v3", "$base/download", base)
    }
}

/**
 * Google Drive auf dem Handy – gleiche Regeln und Adressen wie am PC (desktop/src/main/gdrive): Anmeldung mit eigener
 * App-Kennung (OAuth „Desktop-App“, PKCE, Rückkehr über 127.0.0.1 im Browser), Ordner durchsuchen, Freigabe-Links auch
 * ohne Anmeldung, Dateien lesen mit Spulen (Range). Adressen: gdrive://<Konto>/<ID>[~<Schlüssel>]/<Name>.
 * Kein fremder Server: alles geht direkt zwischen Handy und Google; Schlüssel liegen verschlüsselt (Keystore).
 */
class GDrive(
    private val sp: SharedPreferences,
    private val secrets: NasSecrets,
    var endpoints: GdEndpoints = GdEndpoints.GOOGLE,
    private val http: OkHttpClient = defaultClient()
) {
    private class Tok(val token: String, val exp: Long)
    private val tokens = ConcurrentHashMap<String, Tok>()
    private val locks = ConcurrentHashMap<String, Any>()
    private val parents = ConcurrentHashMap<String, Triple<String, String, String>>() // Datei-ID -> (Konto, Ordner-ID, Schlüssel)
    private val thumbs = ConcurrentHashMap<String, Pair<String, String>>() // Datei-ID -> (Adresse, Konto)
    private val sizes = ConcurrentHashMap<String, Long>()
    private val confirm = ConcurrentHashMap<String, Map<String, String>>() // öffentliche Datei -> Felder der Bestätigungsseite
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var loginSocket: ServerSocket? = null
    val loggingIn: Boolean get() = loginSocket != null

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = listeners.forEach { runCatching { it() } }

    // ---------------------------------------------------------------- Einstellungen & Konten
    private fun cfg(): JSONObject = runCatching { JSONObject(sp.getString("cfg", "{}") ?: "{}") }.getOrDefault(JSONObject())
    private fun saveCfg(o: JSONObject) { sp.edit().putString("cfg", o.toString()).apply(); changed() }

    val clientId: String get() = cfg().optString("clientId")
    val hasSecret: Boolean get() = !secrets.get("client").isNullOrEmpty()
    val configured: Boolean get() = clientId.isNotEmpty()

    fun accounts(): List<GdAccount> {
        val a = cfg().optJSONArray("accounts") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { GdAccount(it.optString("id"), it.optString("email"), it.optString("name"), it.optBoolean("expired")) }
    }

    fun links(): List<GdLink> {
        val a = cfg().optJSONArray("links") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { GdLink(it.optString("src"), it.optString("name"), it.optString("kind"), it.optString("acct"), it.optLong("at")) }
    }

    private fun saveAccounts(list: List<GdAccount>) {
        val c = cfg()
        c.put("accounts", JSONArray(list.map { JSONObject().put("id", it.id).put("email", it.email).put("name", it.name).put("expired", it.expired) }))
        saveCfg(c)
    }

    fun setClient(id: String, secret: String?) {
        val v = id.trim()
        if (v.isNotEmpty() && !Regex("^[\\w.-]+\\.apps\\.googleusercontent\\.com$").matches(v)) {
            throw GdException("Das sieht nicht nach einer Client-ID aus (endet auf .apps.googleusercontent.com)", "EINVAL")
        }
        if (secret != null) secrets.set("client", secret.trim().ifEmpty { null })
        if (v != clientId) tokens.clear()
        saveCfg(cfg().put("clientId", v))
    }

    private fun account(acct: String): GdAccount = accounts().firstOrNull { it.id == acct } ?: throw GdException("Google-Konto nicht mehr angemeldet", "EAUTH")

    private fun markExpired(acct: String, on: Boolean) {
        val list = accounts()
        if (list.any { it.id == acct && it.expired != on }) saveAccounts(list.map { if (it.id == acct) it.copy(expired = on) else it })
    }

    private fun tokenRequest(params: Map<String, String>): JSONObject {
        if (clientId.isEmpty()) throw GdException("Bitte zuerst die Client-ID eintragen (Einrichtung siehe Anleitung)", "ENOCLIENT")
        val b = FormBody.Builder().add("client_id", clientId)
        secrets.get("client")?.takeIf { it.isNotEmpty() }?.let { b.add("client_secret", it) }
        for ((k, v) in params) b.add(k, v)
        val j = http.newCall(Request.Builder().url(endpoints.token).post(b.build()).build()).execute().use { r ->
            val body = runCatching { JSONObject(r.body.string()) }.getOrDefault(JSONObject())
            if (r.isSuccessful && body.optString("access_token").isNotEmpty()) return body
            body.put("_status", r.code)
        }
        val code = j.optString("error").ifEmpty { "HTTP ${j.optInt("_status")}" }
        throw when (code) {
            "invalid_grant" -> GdException("Anmeldung abgelaufen – bitte erneut bei Google anmelden", "EAUTH")
            "invalid_client", "unauthorized_client" -> GdException("Google lehnt die App-Kennung ab (Client-ID/Clientschlüssel prüfen)", "ECLIENT")
            else -> GdException("Google-Anmeldung fehlgeschlagen: ${j.optString("error_description").ifEmpty { code }}", "EAUTH")
        }
    }

    /** Gültiger Zugriffsschlüssel (erneuert sich selbst über den gespeicherten Dauer-Schlüssel) */
    fun accessToken(acct: String, force: Boolean = false): String {
        account(acct)
        synchronized(locks.getOrPut(acct) { Any() }) {
            val c = tokens[acct]
            if (!force && c != null && c.exp > System.currentTimeMillis() + 60_000) return c.token
            val rt = secrets.get("rt:$acct")
            if (rt.isNullOrEmpty()) { markExpired(acct, true); throw GdException("Bitte erneut bei Google anmelden", "EAUTH") }
            try {
                val j = tokenRequest(mapOf("grant_type" to "refresh_token", "refresh_token" to rt))
                tokens[acct] = Tok(j.getString("access_token"), System.currentTimeMillis() + j.optLong("expires_in", 3600) * 1000)
                markExpired(acct, false)
                return j.getString("access_token")
            } catch (e: GdException) {
                tokens.remove(acct)
                if (e.code == "EAUTH") markExpired(acct, true)
                throw e
            }
        }
    }

    /**
     * Im Browser bei Google anmelden (blockiert bis zur Rückkehr; im Hintergrund aufrufen). [openBrowser] öffnet die
     * Google-Seite; Google leitet danach auf http://127.0.0.1:<Port> auf diesem Handy zurück.
     */
    fun login(openBrowser: (String) -> Unit, timeoutMs: Long = 5 * 60_000L): GdAccount {
        val cid = clientId.ifEmpty { throw GdException("Bitte zuerst die Client-ID eintragen (Einrichtung siehe Anleitung)", "ENOCLIENT") }
        cancelLogin()
        val rnd = SecureRandom()
        val verifier = b64url(ByteArray(48).also { rnd.nextBytes(it) })
        val challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = b64url(ByteArray(18).also { rnd.nextBytes(it) })
        val ss = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        loginSocket = ss
        changed()
        val redirect = "http://127.0.0.1:${ss.localPort}"
        try {
            ss.soTimeout = 500
            val url = endpoints.auth.toHttpUrl().newBuilder()
                .addQueryParameter("client_id", cid).addQueryParameter("redirect_uri", redirect).addQueryParameter("response_type", "code")
                .addQueryParameter("scope", SCOPE).addQueryParameter("code_challenge", challenge).addQueryParameter("code_challenge_method", "S256")
                .addQueryParameter("state", state).addQueryParameter("access_type", "offline").addQueryParameter("prompt", "consent select_account")
                .build().toString()
            openBrowser(url)
            val deadline = System.currentTimeMillis() + timeoutMs
            var code: String? = null
            while (code == null) {
                if (System.currentTimeMillis() > deadline) throw GdException("Anmeldung abgebrochen (keine Antwort vom Browser)", "ECANCEL")
                val sock = try { ss.accept() } catch (_: SocketTimeoutException) { continue } catch (_: SocketException) { throw GdException("Anmeldung abgebrochen", "ECANCEL") }
                sock.use { s ->
                    s.soTimeout = 5000
                    val rd = BufferedReader(InputStreamReader(s.getInputStream()))
                    val line = rd.readLine() ?: return@use
                    // Kopfzeilen ganz lesen (sonst kann das Schließen die Antwort beim Browser abschneiden)
                    while (true) { val h = rd.readLine() ?: break; if (h.isEmpty()) break }
                    val u = "http://127.0.0.1${line.split(' ').getOrNull(1) ?: "/"}".toHttpUrlOrNull()
                    val out = s.getOutputStream()
                    if (u == null || u.encodedPath != "/" || (u.queryParameter("code") == null && u.queryParameter("error") == null)) {
                        out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use
                    }
                    if (u.queryParameter("state") != state) { page(out, false, "Ungültige Anmeldung"); return@use }
                    if (u.queryParameter("error") != null) { page(out, false, "Anmeldung abgebrochen"); throw GdException("Anmeldung bei Google abgebrochen", "ECANCEL") }
                    page(out, true, "In FluxPlayer angemeldet")
                    code = u.queryParameter("code")
                }
            }
            val tok = tokenRequest(mapOf("grant_type" to "authorization_code", "code" to code!!, "redirect_uri" to redirect, "code_verifier" to verifier))
            val rt = tok.optString("refresh_token").ifEmpty { throw GdException("Google hat keinen dauerhaften Zugang geliefert – bitte erneut anmelden", "EAUTH") }
            val about = json("${endpoints.api}/about?fields=user(displayName,emailAddress)", mapOf("Authorization" to "Bearer ${tok.getString("access_token")}"))
            val user = about.optJSONObject("user") ?: JSONObject()
            val email = user.optString("emailAddress")
            val list = accounts().toMutableList()
            val old = list.firstOrNull { email.isNotEmpty() && it.email == email }
            val id = old?.id ?: acctIdFor(email)
            val a = GdAccount(id, email, user.optString("displayName"), false)
            if (old != null) list[list.indexOf(old)] = a else list.add(a)
            secrets.set("rt:$id", rt)
            tokens[id] = Tok(tok.getString("access_token"), System.currentTimeMillis() + tok.optLong("expires_in", 3600) * 1000)
            saveAccounts(list)
            return a
        } finally {
            runCatching { ss.close() }
            if (loginSocket === ss) loginSocket = null
            changed()
        }
    }

    private fun page(out: OutputStream, ok: Boolean, text: String) {
        // Knopf zurück in die App (Browser erlaubt den Sprung nur auf Fingertipp)
        val html = "<!doctype html><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>FluxPlayer</title>" +
            "<body style=\"font:17px system-ui;background:#111;color:#eee;display:grid;place-items:center;height:90vh;text-align:center\"><div>" +
            "<h2>${if (ok) "✓ " else ""}$text</h2><p><a style=\"display:inline-block;padding:12px 22px;border-radius:10px;background:#ff7a3d;color:#111;text-decoration:none;font-weight:600\" " +
            "href=\"intent://gdrive#Intent;scheme=fluxplayer;package=com.hexotronic.fluxplayer;end\">Zurück zu FluxPlayer</a></p></div>"
        val b = html.toByteArray(Charsets.UTF_8)
        out.write("HTTP/1.1 ${if (ok) "200 OK" else "400 Bad Request"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${b.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(b)
        out.flush()
    }

    fun cancelLogin() { loginSocket?.let { runCatching { it.close() } } }

    /** Abmelden: Zugang bei Google zurückziehen (wenn erreichbar) und vergessen */
    fun logout(acct: String) {
        secrets.get("rt:$acct")?.takeIf { it.isNotEmpty() }?.let { rt ->
            runCatching {
                http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
                    .newCall(Request.Builder().url(endpoints.revoke).post(FormBody.Builder().add("token", rt).build()).build()).execute().close()
            }
        }
        secrets.set("rt:$acct", null)
        tokens.remove(acct)
        saveAccounts(accounts().filter { it.id != acct })
    }

    // ---------------------------------------------------------------- Drive-API
    private fun json(url: String, headers: Map<String, String>): JSONObject {
        val rb = Request.Builder().url(url).header("Accept", "application/json")
        for ((k, v) in headers) rb.header(k, v)
        http.newCall(rb.build()).execute().use { r ->
            val text = r.body.string()
            val j = runCatching { JSONObject(text) }.getOrNull()
            if (r.isSuccessful) return j ?: JSONObject()
            val reason = j?.optJSONObject("error")?.let { e -> e.optJSONArray("errors")?.optJSONObject(0)?.optString("reason") ?: e.optString("status") }.orEmpty()
            throw when {
                r.code == 401 -> GdException("Anmeldung abgelaufen", "E401", 401)
                r.code == 404 -> GdException("Nicht gefunden (gelöscht oder kein Zugriff)", "ENOENT", 404)
                r.code == 403 && Regex("rate|quota", RegexOption.IGNORE_CASE).containsMatchIn(reason) -> GdException("Google drosselt gerade (zu viele Anfragen) – bitte gleich noch einmal", "EHTTP", 403)
                r.code == 403 -> GdException("Kein Zugriff auf diese Datei", "EHTTP", 403)
                else -> GdException("Google Drive: HTTP ${r.code}", "EHTTP", r.code)
            }
        }
    }

    private fun rkHeader(id: String, rk: String) = if (rk.isNotEmpty()) mapOf("X-Goog-Drive-Resource-Keys" to "$id/$rk") else emptyMap()

    /** API-Aufruf mit Konto; bei 401 einmal neuen Schlüssel holen */
    fun api(acct: String, path: String, query: Map<String, String> = emptyMap(), headers: Map<String, String> = emptyMap()): JSONObject {
        val b = "${endpoints.api}$path".toHttpUrl().newBuilder()
        for ((k, v) in query) if (v.isNotEmpty()) b.addQueryParameter(k, v)
        val url = b.build().toString()
        return try { json(url, headers + ("Authorization" to "Bearer ${accessToken(acct)}")) } catch (e: GdException) {
            if (e.code != "E401") throw e
            json(url, headers + ("Authorization" to "Bearer ${accessToken(acct, true)}"))
        }
    }

    private fun kind(name: String, mime: String): String? = NasManager.kindOf(name) ?: when {
        mime.startsWith("video/") -> "video"
        mime.startsWith("audio/") -> "audio"
        else -> null
    }

    /** Name mit passender Endung (der Player entscheidet nach der Endung) */
    private fun nameWithExt(name: String, mime: String): String {
        if (NasManager.kindOf(name) != null) return name
        return MIME_EXT[mime.substringBefore(';')]?.let { "$name.$it" } ?: name
    }

    private fun sorted(folders: List<GdFolder>, files: List<GdFile>, hidden: Int, public: Boolean = false) =
        GdListing(folders.sortedWith(compareBy(NasManager.natural) { it.name }), files.sortedWith(compareBy(NasManager.natural) { it.name }), hidden, public)

    /** Ordnerinhalt; id: Ordner-ID oder „root“ (Meine Ablage), „_shared“ (Für mich freigegeben), „_drives“ (Geteilte Ablagen) */
    fun list(acct: String, id: String = "root", rk: String = ""): GdListing {
        if (acct == LINK) return publicList(id, rk)
        val folders = ArrayList<GdFolder>(); val files = ArrayList<GdFile>(); var hidden = 0
        if (id == "_drives") {
            var page = ""
            do {
                val r = api(acct, "/drives", mapOf("pageSize" to "100", "pageToken" to page, "fields" to "nextPageToken,drives(id,name)"))
                val a = r.optJSONArray("drives") ?: JSONArray()
                for (i in 0 until a.length()) { val d = a.getJSONObject(i); folders.add(GdFolder(d.optString("name"), makeSrc(acct, d.optString("id"), "", d.optString("name")), true)) }
                page = r.optString("nextPageToken")
            } while (page.isNotEmpty() && folders.size < 1000)
            return sorted(folders, files, 0)
        }
        val q = if (id == "_shared") "sharedWithMe = true and trashed = false" else "'$id' in parents and trashed = false"
        var page = ""
        var n = 0
        do {
            val r = api(acct, "/files", mapOf(
                "q" to q, "fields" to FIELDS, "pageSize" to "1000", "pageToken" to page, "supportsAllDrives" to "true", "includeItemsFromAllDrives" to "true", "spaces" to "drive"
            ), rkHeader(id, rk))
            val a = r.optJSONArray("files") ?: JSONArray()
            for (i in 0 until a.length()) {
                n++
                var f = a.getJSONObject(i)
                var fid = f.optString("id"); var mime = f.optString("mimeType"); var frk = f.optString("resourceKey"); var size = f.optString("size").toLongOrNull() ?: 0L
                if (mime == SHORTCUT) {
                    val sd = f.optJSONObject("shortcutDetails") ?: continue
                    fid = sd.optString("targetId"); mime = sd.optString("targetMimeType"); frk = sd.optString("targetResourceKey"); size = 0
                }
                if (!ID_RE.matches(fid)) continue
                if (frk.isNotEmpty() && !ID_RE.matches(frk)) frk = ""
                val name = f.optString("name")
                val mtime = parseTime(f.optString("modifiedTime"))
                if (mime == FOLDER) { folders.add(GdFolder(name, makeSrc(acct, fid, frk, name))); continue }
                val k = kind(name, mime)
                if (k == null) { hidden++; continue }
                val full = nameWithExt(name, mime)
                parents[fid] = Triple(acct, id, rk)
                f.optString("thumbnailLink").takeIf { it.isNotEmpty() }?.let { thumbs[fid] = it to acct }
                if (size > 0) sizes[fid] = size
                val dur = f.optJSONObject("videoMediaMetadata")?.optString("durationMillis")?.toDoubleOrNull()?.div(1000) ?: 0.0
                files.add(GdFile(full, makeSrc(acct, fid, frk, full), size, mtime, k, f.has("thumbnailLink"), dur))
            }
            page = r.optString("nextPageToken")
        } while (page.isNotEmpty() && n < 20000)
        return sorted(folders, files, hidden)
    }

    private fun get(url: String, headers: Map<String, String> = emptyMap()): Response {
        val rb = Request.Builder().url(url)
        for ((k, v) in headers) rb.header(k, v)
        return http.newCall(rb.build()).execute()
    }

    private fun folderViewUrl(id: String, rk: String): String =
        "${endpoints.web}/embeddedfolderview".toHttpUrl().newBuilder().addQueryParameter("id", id).apply { if (rk.isNotEmpty()) addQueryParameter("resourcekey", rk) }.build().toString()

    /** Öffentlicher Ordner ohne Anmeldung (Ansicht, die Google zum Einbetten anbietet) */
    private fun publicList(id: String, rk: String): GdListing {
        val html = get(folderViewUrl(id, rk), mapOf("Accept-Language" to "de-DE,de;q=0.9,en;q=0.5")).use { r ->
            if (r.code == 404) throw GdException("Ordner nicht gefunden – Link prüfen", "ENOENT", 404)
            if (!r.isSuccessful) throw GdException("Google Drive: HTTP ${r.code}", "EHTTP", r.code)
            r.body.string()
        }
        if (!html.contains("flip-entr")) throw GdException("Dieser Ordner ist nicht öffentlich freigegeben („Jeder mit dem Link“) – oder bei Google anmelden", "EPRIVATE", 403)
        val folders = ArrayList<GdFolder>(); val files = ArrayList<GdFile>(); var hidden = 0
        for (x in parseFolderView(html)) {
            if (x.dir) { folders.add(GdFolder(x.name, makeSrc(LINK, x.id, x.rk, x.name))); continue }
            val k = kind(x.name, "")
            if (k == null) { hidden++; continue }
            parents[x.id] = Triple(LINK, id, rk)
            val ok = Regex("^https://[\\w.-]+\\.(googleusercontent|google)\\.com/").containsMatchIn(x.thumb) || (x.thumb.isNotEmpty() && x.thumb.startsWith(endpoints.web + "/"))
            if (ok) thumbs[x.id] = x.thumb to LINK
            files.add(GdFile(x.name, makeSrc(LINK, x.id, x.rk, x.name), 0, 0, k, ok))
        }
        return sorted(folders, files, hidden, true)
    }

    // ---------------------------------------------------------------- Freigabe-Links
    /** Link öffnen: mit Anmeldung über die API (auch nur an dieses Konto freigegebene), sonst öffentlich */
    fun openLink(input: String, prefer: String? = null): GdOpened {
        val l = parseLink(input) ?: throw GdException("Das ist kein Google-Drive-Link", "EBADLINK")
        val accs = accounts().filter { !it.expired && !secrets.get("rt:${it.id}").isNullOrEmpty() }
        val order = if (prefer != null) accs.filter { it.id == prefer } + accs.filter { it.id != prefer } else accs
        var last: Exception? = null
        for (a in order) {
            try {
                val f = api(a.id, "/files/${l.id}", mapOf("fields" to "id,name,mimeType,resourceKey,shortcutDetails", "supportsAllDrives" to "true"), rkHeader(l.id, l.rk))
                var id = f.optString("id"); var mime = f.optString("mimeType"); var rk = f.optString("resourceKey").ifEmpty { l.rk }
                if (mime == SHORTCUT) f.optJSONObject("shortcutDetails")?.let { sd -> id = sd.optString("targetId"); mime = sd.optString("targetMimeType"); rk = sd.optString("targetResourceKey") }
                if (rk.isNotEmpty() && !ID_RE.matches(rk)) rk = ""
                val kind = if (mime == FOLDER) "folder" else "file"
                val name = if (kind == "file") nameWithExt(f.optString("name"), mime) else f.optString("name")
                if (kind == "file" && kind(name, mime) == null) throw GdException("Das ist kein Video", "ENOTVIDEO")
                return remember(GdOpened(kind, makeSrc(a.id, id, rk, name), name, a.id))
            } catch (e: GdException) {
                if (e.code == "ENOTVIDEO") throw e
                last = e
            }
        }
        // ohne Anmeldung (oder das Konto darf nicht): öffentlich – erst als Datei, dann als Ordner
        if (l.kind != "folder") {
            try {
                val m = publicMeta(l.id, l.rk)
                val name = nameWithExt(m.first, m.third)
                if (kind(name, m.third) == null) throw GdException("Das ist kein Video", "ENOTVIDEO")
                return remember(GdOpened("file", makeSrc(LINK, l.id, l.rk, name), name, LINK))
            } catch (e: GdException) {
                if (l.kind == "file" || e.code == "ENOTVIDEO") throw e
                last = e
            }
        }
        try {
            val listing = publicList(l.id, l.rk)
            val name = runCatching { publicFolderName(l.id, l.rk) }.getOrDefault("").ifEmpty { "Freigegebener Ordner" }
            return remember(GdOpened("folder", makeSrc(LINK, l.id, l.rk, name), name, LINK, listing))
        } catch (e: GdException) {
            throw if (l.kind == "folder" || last == null) e else last
        }
    }

    private fun publicFolderName(id: String, rk: String): String {
        val html = get(folderViewUrl(id, rk)).use { it.body.string() }
        val t = Regex("<title>([^<]*)</title>").find(html)?.groupValues?.get(1).orEmpty()
        return htmlDecode(t).replace(Regex("\\s*[-–]\\s*Google Drive\\s*$", RegexOption.IGNORE_CASE), "").trim()
    }

    private fun remember(r: GdOpened): GdOpened {
        val c = cfg()
        val old = c.optJSONArray("links") ?: JSONArray()
        val out = JSONArray().put(JSONObject().put("src", r.src).put("name", r.name).put("kind", r.kind).put("acct", r.acct).put("at", System.currentTimeMillis()))
        for (i in 0 until old.length()) { val o = old.optJSONObject(i) ?: continue; if (o.optString("src") != r.src && out.length() < 30) out.put(o) }
        saveCfg(c.put("links", out))
        return r
    }

    fun forgetLink(src: String) {
        val c = cfg()
        val old = c.optJSONArray("links") ?: return
        val out = JSONArray()
        for (i in 0 until old.length()) { val o = old.optJSONObject(i) ?: continue; if (o.optString("src") != src) out.put(o) }
        saveCfg(c.put("links", out))
    }

    // ---------------------------------------------------------------- Dateizugriff
    private fun publicUrl(id: String, rk: String, extra: Map<String, String>?): String {
        val b = endpoints.download.toHttpUrl().newBuilder().addQueryParameter("id", id).addQueryParameter("export", "download").addQueryParameter("confirm", "t")
        if (rk.isNotEmpty()) b.addQueryParameter("resourcekey", rk)
        extra?.forEach { (k, v) -> b.setQueryParameter(k, v) }
        return b.build().toString()
    }

    /** Antwort für die Datei ab [from] (bis [to], -1 = Ende). Öffentlich: Bestätigungsseite einmal überspringen. */
    fun media(acct: String, id: String, rk: String, from: Long, to: Long = -1): Response {
        val range = if (from > 0 || to >= 0) mapOf("Range" to "bytes=$from-${if (to >= 0) to.toString() else ""}") else emptyMap()
        if (acct != LINK) {
            val url = "${endpoints.api}/files/$id?alt=media&supportsAllDrives=true"
            var r = get(url, range + rkHeader(id, rk) + ("Authorization" to "Bearer ${accessToken(acct)}"))
            if (r.code == 401) { r.close(); r = get(url, range + rkHeader(id, rk) + ("Authorization" to "Bearer ${accessToken(acct, true)}")) }
            if (!r.isSuccessful) {
                val t = r.use { runCatching { it.body.string() }.getOrDefault("") }
                throw when {
                    r.code == 404 -> GdException("Datei nicht gefunden", "ENOENT", 404)
                    r.code == 403 && Regex("downloadQuotaExceeded|quota", RegexOption.IGNORE_CASE).containsMatchIn(t) -> GdException("Download-Kontingent dieser Datei bei Google erschöpft – später erneut versuchen", "EHTTP", 403)
                    r.code == 403 -> GdException("Kein Zugriff auf diese Datei", "EPRIVATE", 403)
                    r.code == 416 -> GdException("Bereich nicht verfügbar", "ERANGE", 416)
                    else -> GdException("Google Drive: HTTP ${r.code}", "EHTTP", r.code)
                }
            }
            return r
        }
        var r = get(publicUrl(id, rk, confirm[id]), range)
        if (r.isSuccessful && isHtml(r)) {
            var html = r.use { it.body.string() }
            confirmFields(html)?.let { f ->
                // „Virenprüfung nicht möglich“: einmal bestätigen (Felder merken für weitere Teilstücke)
                confirm[id] = f - "id" - "resourcekey"
                r = get(publicUrl(id, rk, confirm[id]), range)
                html = if (r.isSuccessful && isHtml(r)) r.use { it.body.string() } else ""
            }
            if (html.isNotEmpty()) {
                throw if (Regex("quota|Kontingent|too many users", RegexOption.IGNORE_CASE).containsMatchIn(html)) GdException("Download-Kontingent dieser Datei bei Google erschöpft – später erneut versuchen", "EHTTP", 403)
                else GdException("Datei ist nicht öffentlich freigegeben („Jeder mit dem Link“) – oder bei Google anmelden", "EPRIVATE", 403)
            }
        }
        if (!r.isSuccessful) {
            r.close()
            throw when (r.code) {
                404 -> GdException("Datei nicht gefunden – Link prüfen", "ENOENT", 404)
                401, 403 -> GdException("Datei ist nicht öffentlich freigegeben", "EPRIVATE", r.code)
                416 -> GdException("Bereich nicht verfügbar", "ERANGE", 416)
                else -> GdException("Google Drive: HTTP ${r.code}", "EHTTP", r.code)
            }
        }
        return r
    }

    private fun isHtml(r: Response) = r.header("Content-Type").orEmpty().contains("text/html", true)

    private fun totalOf(r: Response): Long =
        r.header("Content-Range")?.substringAfter('/', "")?.toLongOrNull() ?: (if (r.code == 200) r.header("Content-Length")?.toLongOrNull() else null) ?: -1L

    /** Name, Größe, Typ einer öffentlichen Datei (erstes Byte anfragen) */
    private fun publicMeta(id: String, rk: String): Triple<String, Long, String> = media(LINK, id, rk, 0, 0).use { r ->
        val total = totalOf(r)
        if (total >= 0) sizes[id] = total
        Triple(dispositionName(r.header("Content-Disposition")).ifEmpty { id }, total, r.header("Content-Type").orEmpty().substringBefore(';'))
    }

    /** Größe (Bytes) und Änderungszeit */
    fun stat(src: String): Pair<Long, Long> {
        val s = parseSrc(src)
        if (s.acct == LINK) return publicMeta(s.id, s.rk).second to 0L
        val f = api(s.acct, "/files/${s.id}", mapOf("fields" to "size,modifiedTime", "supportsAllDrives" to "true"), rkHeader(s.id, s.rk))
        return (f.optString("size").toLongOrNull() ?: 0L) to parseTime(f.optString("modifiedTime"))
    }

    /** Datei lesen (Player, „An Gerät senden“, Ausschnitt): hält einen offenen Strom, beim Spulen per Range neu */
    fun open(src: String): NasReader = Reader(parseSrc(src))

    private inner class Reader(private val s: GdSrc) : NasReader {
        private var resp: Response? = null
        private var stream: InputStream? = null
        private var streamPos = -1L
        override val size: Long

        init {
            val known = sizes[s.id]
            if (known != null && known >= 0) size = known
            else {
                // Größe aus der ersten Antwort; den Strom gleich für das Lesen ab 0 behalten
                val r = media(s.acct, s.id, s.rk, 0)
                val total = totalOf(r)
                size = total
                if (total >= 0) sizes[s.id] = total
                resp = r; stream = r.body.byteStream(); streamPos = 0
            }
        }

        private fun reopen(pos: Long) {
            runCatching { resp?.close() }
            val r = media(s.acct, s.id, s.rk, pos)
            if (pos > 0 && r.code == 200) { r.close(); throw GdException("Google liefert keine Teilstücke (Spulen nicht möglich)", "ERANGE") }
            resp = r; stream = r.body.byteStream(); streamPos = pos
        }

        @Synchronized
        override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
            if (size in 0..pos) return -1
            for (attempt in 0..1) {
                try {
                    if (stream == null || pos != streamPos) {
                        val st = stream
                        if (st != null && pos > streamPos && pos - streamPos < 256 * 1024) {
                            var left = pos - streamPos
                            val skip = ByteArray(16384)
                            while (left > 0) { val n = st.read(skip, 0, minOf(skip.size.toLong(), left).toInt()); if (n < 0) break; left -= n; streamPos += n }
                        }
                        if (stream == null || pos != streamPos) reopen(pos)
                    }
                    var done = 0
                    while (done < len) {
                        val n = stream!!.read(buf, off + done, len - done)
                        if (n < 0) break
                        done += n
                        if (done > 0 && n < 8192) break
                    }
                    streamPos += done
                    return if (done == 0) -1 else done
                } catch (e: IOException) {
                    runCatching { resp?.close() }; resp = null; stream = null
                    if (attempt == 1 || e is GdException) throw (e as? GdException ?: GdException("Verbindung zu Google Drive abgebrochen", "ECONNRESET", cause = e))
                }
            }
            return -1
        }

        @Synchronized
        override fun close() { runCatching { resp?.close() }; resp = null; stream = null }
    }

    /** Datei als Strom ab [from] (für „An Gerät senden“) */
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

    /** Kleine Datei komplett lesen (Untertitel) */
    fun readFile(src: String, max: Long = 8L * 1024 * 1024): ByteArray {
        val s = parseSrc(src)
        media(s.acct, s.id, s.rk, 0).use { r ->
            val out = java.io.ByteArrayOutputStream()
            val b = ByteArray(65536)
            val inp = r.body.byteStream()
            while (true) { val n = inp.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > max) throw GdException("Datei zu groß", "E2BIG") }
            return out.toByteArray()
        }
    }

    private fun parentOf(src: String): Triple<String, String, String>? {
        val s = parseSrc(src)
        parents[s.id]?.let { return it }
        if (s.acct == LINK) return null
        val f = runCatching { api(s.acct, "/files/${s.id}", mapOf("fields" to "parents", "supportsAllDrives" to "true")) }.getOrNull() ?: return null
        val p = f.optJSONArray("parents")?.optString(0).orEmpty()
        return if (p.isNotEmpty()) Triple(s.acct, p, "") else null
    }

    /** Videos im selben Ordner (für „Weiter mit der nächsten Folge“) */
    fun siblings(src: String): List<GdFile> {
        val p = parentOf(src) ?: return emptyList()
        return runCatching { list(p.first, p.second, p.third).files.filter { it.kind != "sub" } }.getOrDefault(emptyList())
    }

    /** Untertitel neben dem Video (gleiche Regeln wie am PC, auch Subs-Unterordner) */
    fun subtitlesFor(src: String): List<NasSubtitle> = subtitlesForAll(listOf(src))[src].orEmpty()

    fun subtitlesForAll(srcs: List<String>): Map<String, List<NasSubtitle>> {
        val memo = HashMap<String, GdListing?>()
        fun dir(acct: String, id: String, rk: String): GdListing? = memo.getOrPut("$acct|$id") { runCatching { list(acct, id, rk) }.getOrNull() }
        return srcs.associateWith { src -> runCatching { subtitles(src, ::dir) }.getOrDefault(emptyList()) }
    }

    private fun subtitles(src: String, dir: (String, String, String) -> GdListing?): List<NasSubtitle> {
        val p = parentOf(src) ?: return emptyList()
        val name = parseSrc(src).name
        val vbase = name.substringBeforeLast('.', name)
        val want = NasManager.normName(vbase)
        val out = ArrayList<NasSubtitle>()
        fun scan(files: List<GdFile>, loose: Boolean) {
            for (f in files) {
                if (f.kind != "sub") continue
                if (!loose && !NasManager.normName(f.name.substringBeforeLast('.')).startsWith(want)) continue
                val (lang, forced, label) = NasManager.subtitleLabel(vbase, f.name)
                out.add(NasSubtitle(f.src, f.name, lang, forced, label))
            }
        }
        val l = dir(p.first, p.second, p.third) ?: return emptyList()
        scan(l.files, false)
        for (d in l.folders.filter { it.name.lowercase() in NasManager.SUB_DIRS }.take(2)) {
            val ds = parseSrc(d.src)
            val inner = dir(p.first, ds.id, ds.rk) ?: continue
            val nested = inner.folders.firstOrNull { it.name == vbase }
            if (nested != null) { val ns = parseSrc(nested.src); dir(p.first, ns.id, ns.rk)?.let { scan(it.files, true) } } else scan(inner.files, false)
        }
        fun rank(s: NasSubtitle) = (if (s.forced) 10 else 0) + when (s.lang) { "Deutsch" -> 0; "Englisch" -> 1; "" -> 3; else -> 2 }
        return out.sortedWith(compareBy<NasSubtitle>({ rank(it) }).thenBy(NasManager.natural) { it.name })
    }

    /** Vorschaubild (von Google berechnet) */
    fun thumb(src: String): ByteArray? {
        val (url0, acct) = thumbs[parseSrc(src).id] ?: return null
        val url = url0.replace(Regex("=s\\d+$"), "=s400")
        val auth = if (acct != LINK && Regex("googleapis|googleusercontent").containsMatchIn(url)) mapOf("Authorization" to "Bearer ${accessToken(acct)}") else emptyMap()
        var r = get(url, auth)
        if (r.code == 401 || r.code == 403) { r.close(); r = get(url) }
        return r.use { if (it.isSuccessful && it.header("Content-Type").orEmpty().startsWith("image/")) it.body.bytes().takeIf { b -> b.size < 2 * 1024 * 1024 } else null }
    }

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.readonly"
        const val LINK = "link"
        const val FOLDER = "application/vnd.google-apps.folder"
        const val SHORTCUT = "application/vnd.google-apps.shortcut"
        private const val FIELDS = "nextPageToken,files(id,name,mimeType,size,modifiedTime,resourceKey,thumbnailLink,shortcutDetails,videoMediaMetadata(durationMillis))"
        val ROOTS = linkedMapOf("root" to "Meine Ablage", "_shared" to "Für mich freigegeben", "_drives" to "Geteilte Ablagen")
        private val ID_RE = Regex("^[\\w-]{1,200}$")
        private val MIME_EXT = mapOf(
            "video/mp4" to "mp4", "video/x-matroska" to "mkv", "video/webm" to "webm", "video/quicktime" to "mov", "video/x-msvideo" to "avi",
            "video/mp2t" to "ts", "video/x-ms-wmv" to "wmv", "video/x-flv" to "flv", "video/mpeg" to "mpg", "video/3gpp" to "3gp",
            "audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/flac" to "flac", "audio/ogg" to "ogg", "audio/wav" to "wav"
        )

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true).followSslRedirects(true)
            .build()

        @Volatile private var instance: GDrive? = null

        fun get(context: Context): GDrive = instance ?: synchronized(this) {
            instance ?: run {
                val app = context.applicationContext
                GDrive(app.getSharedPreferences("flux_gdrive", Context.MODE_PRIVATE), KeystoreSecrets(app.getSharedPreferences("flux_gdrive_keys", Context.MODE_PRIVATE)))
            }.also { instance = it }
        }

        /** nur für Tests */
        fun setInstanceForTest(g: GDrive?) { instance = g }

        fun isGdrive(s: String?) = s != null && s.startsWith("gdrive://", ignoreCase = true)

        /** Konto-Kennung wie am PC: g + 10 Hex-Zeichen von sha256(E-Mail klein) → gleiche Adressen auf beiden Geräten */
        fun acctIdFor(email: String): String {
            val e = email.trim().lowercase()
            val bytes = if (e.isEmpty()) ByteArray(5).also { SecureRandom().nextBytes(it) } else MessageDigest.getInstance("SHA-256").digest(e.toByteArray()).copyOf(5)
            return "g" + bytes.joinToString("") { "%02x".format(it) }
        }

        private fun b64url(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

        private fun parseTime(s: String): Long = if (s.isEmpty()) 0L else runCatching { java.time.Instant.parse(s).toEpochMilli() }.getOrDefault(0L)

        // ------------------------------------------------------------ gdrive://-Adressen (gleich kodiert wie am PC)
        fun makeSrc(acct: String, id: String, rk: String, name: String) = "gdrive://${NasManager.enc(acct)}/$id${if (rk.isNotEmpty()) "~$rk" else ""}/${NasManager.enc(name)}"

        fun parseSrc(src: String): GdSrc {
            val m = Regex("^gdrive://([^/]+)/([^/]+)/?(.*)$", RegexOption.IGNORE_CASE).find(src) ?: throw GdException("Keine Google-Drive-Adresse", "EINVAL")
            val parts = NasManager.dec(m.groupValues[2]).split('~')
            val id = parts[0]; val rk = parts.getOrElse(1) { "" }
            if (!ID_RE.matches(id) || (rk.isNotEmpty() && !ID_RE.matches(rk))) throw GdException("Ungültige Drive-Adresse", "EINVAL")
            return GdSrc(NasManager.dec(m.groupValues[1]), id, rk, NasManager.dec(m.groupValues[3].trimEnd('/')))
        }

        /** Wiedergabe-Eintrag für den Player (mit Untertiteln neben dem Video) */
        fun entry(src: String, subs: List<NasSubtitle> = emptyList()) = com.hexotronic.fluxplayer.data.MediaEntry(
            uri = src, title = titleOf(src),
            forceFfmpeg = NasManager.extOf(runCatching { parseSrc(src).name }.getOrDefault("")) in com.hexotronic.fluxplayer.net.StreamResolver.FFMPEG_EXT,
            subtitles = subs.map { com.hexotronic.fluxplayer.data.MediaSubtitle(it.src, it.label, it.lang) }
        )

        fun titleOf(src: String): String = runCatching { parseSrc(src).name }.getOrNull()?.let { it.substringBeforeLast('.', it) } ?: src

        /** Freigabe-Link (oder reine ID) → (ID, Schlüssel, Art „file“/„folder“/„“); null, wenn es kein Drive-Link ist */
        fun parseLink(input: String): GdLinkRef? {
            val s = input.trim()
            val withScheme = when {
                Regex("^[a-z]+://", RegexOption.IGNORE_CASE).containsMatchIn(s) -> s
                Regex("^(drive|docs)\\.google\\.com/", RegexOption.IGNORE_CASE).containsMatchIn(s) -> "https://$s"
                else -> null
            }
            val u: HttpUrl = withScheme?.toHttpUrlOrNull() ?: return if (Regex("^[\\w-]{25,}$").matches(s)) GdLinkRef(s, "", "") else null
            if (!Regex("(^|\\.)(google\\.com|googleusercontent\\.com)$", RegexOption.IGNORE_CASE).containsMatchIn(u.host)) return null
            val rk = u.queryParameter("resourcekey")?.trim().orEmpty()
            fun ok(id: String?, kind: String) = if (id != null && ID_RE.matches(id) && (rk.isEmpty() || ID_RE.matches(rk))) GdLinkRef(id, rk, kind) else null
            val path = u.encodedPath
            Regex("/folders/([\\w-]+)").find(path)?.let { return ok(it.groupValues[1], "folder") }
            if (Regex("/(embedded)?folderview$").containsMatchIn(path)) return ok(u.queryParameter("id"), "folder")
            Regex("/(?:file|document|presentation|spreadsheets)/(?:u/\\d+/)?d/([\\w-]+)").find(path)?.let { return ok(it.groupValues[1], "file") }
            u.queryParameter("id")?.let { return ok(it, if (Regex("/uc$|/download$").containsMatchIn(path)) "file" else "") }
            return null
        }

        fun htmlDecode(s: String): String = s
            .replace(Regex("&#(\\d+);")) { String(Character.toChars(it.groupValues[1].toInt())) }
            .replace(Regex("&#x([0-9a-fA-F]+);")) { String(Character.toChars(it.groupValues[1].toInt(16))) }
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&amp;", "&")

        data class ViewEntry(val id: String, val rk: String, val name: String, val dir: Boolean, val thumb: String)

        /** Öffentliche Ordneransicht (embeddedfolderview) lesen */
        fun parseFolderView(html: String): List<ViewEntry> {
            val out = ArrayList<ViewEntry>()
            for (p in html.split("<div class=\"flip-entry\"").drop(1)) {
                val id = Regex("id=\"entry-([\\w-]+)\"").find(p)?.groupValues?.get(1) ?: continue
                val name = Regex("class=\"flip-entry-title\">([^<]*)<").find(p)?.groupValues?.get(1) ?: continue
                val href = htmlDecode(Regex("<a href=\"([^\"]+)\"").find(p)?.groupValues?.get(1).orEmpty())
                val dir = Regex("/folders/|folderview").containsMatchIn(href)
                val rk = Regex("[?&]resourcekey=([\\w-]+)").find(href)?.groupValues?.get(1).orEmpty()
                val thumb = htmlDecode(Regex("<img src=\"([^\"]+)\"").find(p)?.groupValues?.get(1).orEmpty())
                out.add(ViewEntry(id, rk, htmlDecode(name).trim(), dir, thumb))
            }
            return out
        }

        /** Dateiname aus Content-Disposition (RFC 5987 oder einfach) */
        fun dispositionName(h: String?): String {
            val s = h.orEmpty()
            Regex("filename\\*\\s*=\\s*(?:UTF-8|utf-8)''([^;]+)").find(s)?.let { m -> runCatching { return NasManager.dec(m.groupValues[1].trim()) } }
            val q = Regex("filename\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(s) ?: Regex("filename\\s*=\\s*([^;]+)").find(s)
            return q?.groupValues?.get(1)?.replace(Regex("\\\\(.)"), "$1")?.trim().orEmpty()
        }

        /** Bestätigungsseite („Virenprüfung nicht möglich“) → deren Formularfelder */
        fun confirmFields(html: String): Map<String, String>? {
            val form = Regex("<form[^>]*id=\"download-form\"[\\s\\S]*?</form>").find(html)?.value ?: return null
            val out = LinkedHashMap<String, String>()
            for (m in Regex("<input[^>]*type=\"hidden\"[^>]*name=\"([^\"]+)\"[^>]*value=\"([^\"]*)\"").findAll(form)) out[m.groupValues[1]] = m.groupValues[2]
            return out.takeIf { it.isNotEmpty() }
        }
    }
}
