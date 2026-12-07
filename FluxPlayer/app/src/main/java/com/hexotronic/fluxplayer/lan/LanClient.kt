package com.hexotronic.fluxplayer.lan

import org.json.JSONObject
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

/** FluxLink-Anfragen an ein anderes Gerät (blockierend – nicht auf dem Haupt-Thread aufrufen). */
object LanClient {

    class LanException(message: String, val status: Int = 0) : Exception(message)

    data class Target(val host: String, val port: Int, val token: String = "")

    data class Me(val id: String, val name: String, val platform: String)

    fun info(host: String, port: Int): JSONObject = request("GET", Target(host, port), "/api/info", null, 3000)

    /** Koppelt mit dem Code der Gegenstelle; liefert {token, id, name, platform}. */
    /** [back] = (Token, Port), mit dem die Gegenstelle uns erreicht (gegenseitiges Koppeln). */
    fun pair(target: Target, code: String, me: Me, back: Pair<String, Int>? = null): JSONObject =
        request(
            "POST", target, "/api/pair",
            JSONObject().put("code", code).put("id", me.id).put("name", me.name).put("platform", me.platform).apply {
                if (back != null) put("back", JSONObject().put("token", back.first).put("port", back.second))
            }
        )

    /** Bittet die Gegenstelle, [url] (unser /api/info) abzurufen; null = ältere Version ohne Prüfung. */
    fun probe(target: Target, url: String): Boolean? = try {
        request("POST", target, "/api/probe", JSONObject().put("url", url), 6000).optBoolean("ok", false)
    } catch (e: LanException) {
        if (e.status == 404) null else throw e
    }

    fun library(target: Target): List<LanItem> {
        val arr = request("GET", target, "/api/library", null, 15000).optJSONArray("items") ?: return emptyList()
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            LanItem(o.optString("id"), o.optString("title"), o.optLong("size"), o.optString("mime"), o.optString("folder"), o.optLong("modified"))
        }
    }

    fun status(target: Target): JSONObject = request("GET", target, "/api/status", null, 3000)

    /** laufende Runde „Gemeinsam schauen“ auf einem gekoppelten Gerät: {active, key, title, members} */
    fun party(target: Target, timeout: Int = 2500): JSONObject = request("GET", target, "/api/party", null, timeout)

    /** Angefangene Videos der Gegenstelle („Weiterschauen“); leer bei älteren Versionen ohne /api/continue */
    fun continueList(target: Target, timeout: Int = 2500): List<ContinueSync.Item> = try {
        ContinueSync.parseItems(request("GET", target, "/api/continue", null, timeout).optJSONArray("items"))
    } catch (e: LanException) {
        if (e.status == 404) emptyList() else throw e
    }

    fun cast(target: Target, url: String, title: String, positionMs: Long): JSONObject =
        request("POST", target, "/api/cast", JSONObject().put("url", url).put("title", title).put("position", positionMs))

    fun mirror(target: Target, url: String, title: String, input: String? = null, kind: String = "mirror", platform: String = ""): JSONObject =
        request("POST", target, "/api/mirror", JSONObject().put("url", url).put("title", title).apply {
            if (input != null) put("input", input)
            if (kind != "mirror") put("kind", kind)
            if (platform.isNotEmpty()) put("platform", platform)
        })

    /** Bittet die Gegenstelle um Fernsteuerung; wartet, bis dort jemand zustimmt (bis 75 s). */
    fun remote(target: Target): JSONObject = request("POST", target, "/api/remote", JSONObject(), 75_000)

    fun control(target: Target, action: String, positionMs: Long = 0, value: Double? = null): JSONObject =
        request("POST", target, "/api/control", JSONObject().put("action", action).put("position", positionMs).apply { if (value != null) put("value", value) })

    fun mediaUrl(target: Target, id: String): String =
        "http://${target.host}:${target.port}/media/${URLEncoder.encode(id, "UTF-8")}?t=${URLEncoder.encode(target.token, "UTF-8")}"

    private fun request(method: String, t: Target, path: String, body: JSONObject?, timeout: Int = 6000): JSONObject {
        val conn = URL("http://${t.host}:${t.port}$path").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = timeout
            conn.readTimeout = timeout
            conn.setRequestProperty("Accept", "application/json")
            if (t.token.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer ${t.token}")
            if (body != null) {
                val data = body.toString().toByteArray()
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(data.size)
                conn.outputStream.use { it.write(data) }
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            val json = try {
                if (text.isEmpty()) JSONObject() else JSONObject(text)
            } catch (_: Exception) {
                throw LanException("Ungültige Antwort von ${t.host}", code)
            }
            if (code !in 200..299) throw LanException(json.optString("error", "Fehler $code"), code)
            return json
        } catch (e: LanException) {
            throw e
        } catch (e: ConnectException) {
            throw LanException("Gerät nicht erreichbar (FluxPlayer dort geöffnet?)")
        } catch (e: NoRouteToHostException) {
            throw LanException("Gerät nicht im selben Netzwerk")
        } catch (e: SocketTimeoutException) {
            throw LanException("Zeitüberschreitung – Gerät antwortet nicht")
        } catch (e: java.io.IOException) {
            throw LanException(e.message ?: "Netzwerkfehler")
        } finally {
            conn.disconnect()
        }
    }
}
