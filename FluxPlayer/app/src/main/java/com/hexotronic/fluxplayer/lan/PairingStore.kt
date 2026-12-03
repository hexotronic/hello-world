package com.hexotronic.fluxplayer.lan

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * Geräte-ID, eigener Kopplungscode, gekoppelte Clients (von uns ausgegebene Tokens)
 * und gekoppelte Gegenstellen (Tokens, die wir bekommen haben). Gespeichert als JSON-Datei.
 */
class PairingStore(private val file: File?) {

    data class Client(val id: String, val name: String, val platform: String, val since: Long)
    data class Paired(
        val id: String, val name: String, val platform: String, val token: String, val host: String, val port: Int,
        /** Weitere bekannte Adressen (neueste zuerst), z. B. WLAN und Meshnet – damit das Gerät überall gefunden wird. */
        val hosts: List<String> = emptyList()
    ) {
        fun allHosts(): List<String> = (listOf(host) + hosts).map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        /** Neue aktuelle Adresse; die alten bleiben (max. 4) als Ausweich-Adressen gespeichert. */
        fun movedTo(newHost: String, newPort: Int): Paired =
            copy(host = newHost, port = newPort, hosts = (listOf(newHost) + allHosts()).distinct().take(4))
    }

    private val random = SecureRandom()
    private val lock = Any()
    var deviceId: String = ""
        private set
    var code: String = ""
        private set
    private val clients = LinkedHashMap<String, Client>()
    private val peers = LinkedHashMap<String, Paired>()

    init {
        load()
        var dirty = false
        if (deviceId.isEmpty()) {
            deviceId = UUID.randomUUID().toString()
            dirty = true
        }
        if (!Regex("\\d{6}").matches(code)) {
            code = newCode()
            dirty = true
        }
        if (dirty) save()
    }

    private fun newCode(): String = random.nextInt(1_000_000).toString().padStart(6, '0')

    fun regenerateCode(): String = synchronized(lock) {
        code = newCode()
        save()
        code
    }

    fun checkCode(candidate: String?): Boolean {
        val a = (candidate ?: "").trim().toByteArray()
        return MessageDigest.isEqual(a, code.toByteArray())
    }

    /** Neuer Client; ein altes Token desselben Geräts wird ersetzt. */
    fun addClient(id: String, name: String, platform: String): String = synchronized(lock) {
        clients.entries.removeAll { it.value.id == id }
        val bytes = ByteArray(24).also { random.nextBytes(it) }
        val token = bytes.joinToString("") { "%02x".format(it) }
        clients[token] = Client(id, name.take(80).ifBlank { "Gerät" }, platform, System.currentTimeMillis())
        save()
        token
    }

    fun clientForToken(token: String?): Client? = synchronized(lock) { if (token.isNullOrEmpty()) null else clients[token] }

    fun clients(): List<Client> = synchronized(lock) { clients.values.toList() }

    fun removeClient(id: String) = synchronized(lock) {
        clients.entries.removeAll { it.value.id == id }
        save()
    }

    fun setPeer(p: Paired) = synchronized(lock) {
        peers[p.id] = p
        save()
    }

    fun peer(id: String): Paired? = synchronized(lock) { peers[id] }

    fun peers(): List<Paired> = synchronized(lock) { peers.values.toList() }

    fun removePeer(id: String) = synchronized(lock) {
        peers.remove(id)
        save()
    }

    private fun load() {
        val f = file ?: return
        if (!f.exists()) return
        try {
            val o = JSONObject(f.readText())
            deviceId = o.optString("deviceId", "")
            code = o.optString("code", "")
            o.optJSONObject("clients")?.let { c ->
                for (k in c.keys()) {
                    val v = c.getJSONObject(k)
                    clients[k] = Client(v.optString("id"), v.optString("name"), v.optString("platform"), v.optLong("since"))
                }
            }
            o.optJSONObject("peers")?.let { p ->
                for (k in p.keys()) {
                    val v = p.getJSONObject(k)
                    val hosts = v.optJSONArray("hosts")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList()
                    peers[k] = Paired(k, v.optString("name"), v.optString("platform"), v.optString("token"), v.optString("host"), v.optInt("port"), hosts)
                }
            }
        } catch (_: Exception) {
            // beschädigt -> neu anlegen
        }
    }

    private fun save() {
        val f = file ?: return
        try {
            val o = JSONObject()
            o.put("deviceId", deviceId)
            o.put("code", code)
            o.put("clients", JSONObject().apply {
                for ((t, c) in clients) put(t, JSONObject().put("id", c.id).put("name", c.name).put("platform", c.platform).put("since", c.since))
            })
            o.put("peers", JSONObject().apply {
                for ((id, p) in peers) put(
                    id,
                    JSONObject().put("name", p.name).put("platform", p.platform).put("token", p.token).put("host", p.host).put("port", p.port)
                        .put("hosts", org.json.JSONArray(p.hosts))
                )
            })
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(f)) {
                f.writeText(o.toString())
                tmp.delete()
            }
        } catch (_: Exception) {
            // nicht kritisch
        }
    }
}
