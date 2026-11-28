package com.hexotronic.fluxplayer.net

import com.hexotronic.fluxplayer.render.MpvHook
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Lädt Upscaler (mpv-User-Shader .glsl/.hook) aus dem Internet, prüft sie mit dem eingebauten
 * Interpreter und speichert sie im App-Verzeichnis „upscalers“.
 */
object UpscalerDownloader {

    /** Größte erlaubte Datei (RAVU-Zoom AR ≈ 5 MB). */
    const val MAX_BYTES = 12 * 1024 * 1024

    class Result(val fileName: String?, val error: String?) {
        val ok: Boolean get() = fileName != null
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Macht aus Seiten-Links direkte Datei-Links: GitHub (…/blob/… → raw), Gist, GitLab, Codeberg.
     * Leerzeichen/Text drumherum (z. B. aus „Teilen“) werden entfernt.
     */
    fun normalizeUrl(input: String): String {
        var url = StreamResolver.extractUrl(input.trim()) ?: input.trim()
        url = url.substringBefore('#')
        Regex("^https?://github\\.com/([^/]+)/([^/]+)/(?:blob|raw)/(.+)$").find(url)?.let {
            val (owner, repo, rest) = it.destructured
            return "https://raw.githubusercontent.com/$owner/$repo/${rest.substringBefore('?')}"
        }
        Regex("^https?://gist\\.github\\.com/([^/]+)/([0-9a-fA-F]+)/?$").find(url)?.let {
            val (user, id) = it.destructured
            return "https://gist.githubusercontent.com/$user/$id/raw"
        }
        Regex("^https?://gitlab\\.com/(.+?)/-/blob/(.+)$").find(url)?.let {
            val (project, rest) = it.destructured
            return "https://gitlab.com/$project/-/raw/$rest"
        }
        Regex("^https?://codeberg\\.org/([^/]+)/([^/]+)/src/(.+)$").find(url)?.let {
            val (owner, repo, rest) = it.destructured
            return "https://codeberg.org/$owner/$repo/raw/$rest"
        }
        return url
    }

    /** Sieht der (geteilte) Link nach einem Shader aus? */
    fun looksLikeShader(input: String): Boolean {
        val url = StreamResolver.extractUrl(input) ?: return false
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".glsl") || path.endsWith(".hook")
    }

    /** Sicherer Dateiname (immer .glsl). */
    fun fileNameFor(url: String): String {
        var name = url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
        name = java.net.URLDecoder.decode(name, "UTF-8")
        if (name.isEmpty() || name == "raw") name = "upscaler"
        name = name.replace(Regex("[^A-Za-z0-9._+-]"), "_")
        if (name.endsWith(".hook")) name = name.removeSuffix(".hook")
        return if (name.endsWith(".glsl")) name else "$name.glsl"
    }

    /**
     * Lädt [url] herunter (blockierend – nicht auf dem Haupt-Thread aufrufen).
     * [onProgress] bekommt 0..1 (oder -1, wenn die Größe unbekannt ist).
     */
    fun download(url: String, dir: File, fileName: String? = null, onProgress: (Float) -> Unit = {}): Result {
        val target = normalizeUrl(url)
        if (!target.startsWith("https://") && !target.startsWith("http://")) {
            return Result(null, "Bitte eine Internet-Adresse (https://…) angeben.")
        }
        val request = try {
            Request.Builder().url(target).header("User-Agent", "FluxPlayer").build()
        } catch (e: IllegalArgumentException) {
            return Result(null, "Ungültige Adresse.")
        }
        val text = try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return Result(null, "Server antwortet mit Fehler ${resp.code}.")
                val body = resp.body
                val total = body.contentLength()
                if (total > MAX_BYTES) return Result(null, "Datei zu groß (${total / 1024 / 1024} MB, max. 12 MB).")
                val type = body.contentType()?.toString()?.lowercase() ?: ""
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(32 * 1024)
                body.byteStream().use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_BYTES) return Result(null, "Datei zu groß (max. 12 MB).")
                        onProgress(if (total > 0) out.size().toFloat() / total else -1f)
                    }
                }
                val s = out.toString(Charsets.UTF_8.name())
                if (type.contains("html") || s.trimStart().startsWith("<")) {
                    return Result(
                        null,
                        "Das ist eine Webseite, kein Shader. Öffne die Datei auf der Seite und nimm den Link „Raw“ bzw. „Download“."
                    )
                }
                s
            }
        } catch (e: java.net.UnknownHostException) {
            return Result(null, "Keine Internetverbindung oder Server nicht gefunden.")
        } catch (e: java.io.IOException) {
            return Result(null, "Download fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}")
        }
        MpvHook.validate(text)?.let { return Result(null, "Läuft in diesem Player nicht: $it") }
        val name = fileName ?: fileNameFor(target)
        return try {
            dir.mkdirs()
            val tmp = File(dir, "$name.part")
            tmp.writeText(text)
            val dst = File(dir, name)
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) {
                tmp.delete()
                return Result(null, "Konnte nicht gespeichert werden.")
            }
            Result(name, null)
        } catch (e: Exception) {
            Result(null, "Konnte nicht gespeichert werden: ${e.message}")
        }
    }
}
