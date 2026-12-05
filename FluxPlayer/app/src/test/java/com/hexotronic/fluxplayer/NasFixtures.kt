package com.hexotronic.fluxplayer

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import java.io.BufferedReader
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Echte Testserver aus desktop/test/fixtures (Samba wie UGOS, WsgiDAV wie WebDAV auf UGOS) – gleiche wie am PC */
object NasFixtures {
    class Server(val proc: Process, val json: JSONObject) {
        val port get() = json.getInt("port")
        val root get() = File(json.getString("root"))
        val user get() = json.getString("user")
        val pass get() = json.getString("pass")
        val url get() = json.optString("url")
        fun stop() {
            runCatching { ProcessBuilder("kill", "-INT", proc.pid().toString()).start().waitFor(5, TimeUnit.SECONDS) }
            if (!proc.waitFor(8, TimeUnit.SECONDS)) proc.destroyForcibly()
        }
    }

    private val running = ArrayList<Server>()

    fun stopAll() { synchronized(running) { running.forEach { it.stop() }; running.clear() } }

    fun desktopDir(): File? = listOf(File("../desktop"), File("desktop"), File("FluxPlayer/desktop")).firstOrNull { File(it, "test/fixtures/samba.js").exists() }

    private fun ok(cmd: List<String>) = runCatching { ProcessBuilder(cmd).redirectErrorStream(true).start().let { it.waitFor(20, TimeUnit.SECONDS) && it.exitValue() == 0 } }.getOrDefault(false)

    private fun start(script: String, args: List<String>): Server {
        val proc = ProcessBuilder(listOf("node", script) + args).directory(desktopDir()).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val line = BufferedReader(InputStreamReader(proc.inputStream)).readLine() ?: error("$script startet nicht")
        return Server(proc, JSONObject(line)).also { synchronized(running) { running.add(it) } }
    }

    fun samba(vararg args: String): Server {
        assumeTrue("Samba/Node/Root nicht vorhanden", desktopDir() != null && ok(listOf("node", "--version")) && ok(listOf("smbd", "--version")) &&
            runCatching { ProcessBuilder("id", "-u").start().inputStream.bufferedReader().readText().trim() == "0" }.getOrDefault(false))
        return start("test/fixtures/samba.js", args.toList())
    }

    fun webdav(vararg args: String): Server {
        assumeTrue("WsgiDAV/Node nicht vorhanden", desktopDir() != null && ok(listOf("node", "--version")) && ok(listOf("wsgidav", "--version")))
        return start("test/fixtures/webdav.js", args.toList())
    }

    /** Datei über Node anlegen: die Test-JVM läuft evtl. ohne UTF-8-Locale und würde Umlaute in Namen zerstören */
    fun put(root: File, rel: String, data: ByteArray) {
        val tmp = File.createTempFile("nas", ".bin").apply { writeBytes(data) }
        val esc = (root.path + "/" + rel).map { if (it.code < 128 && it != '"' && it != '\\') it.toString() else "\\u%04x".format(it.code) }.joinToString("")
        val js = "const fs=require('fs'),p=require('path');const t=\"$esc\";fs.mkdirSync(p.dirname(t),{recursive:true});fs.copyFileSync(process.argv[1],t);fs.chmodSync(t,0o644);" +
            "for(let d=p.dirname(t);d.length>${root.path.length};d=p.dirname(d))fs.chmodSync(d,0o755);"
        assertEquals(0, ProcessBuilder("node", "-e", js, tmp.path).redirectErrorStream(true).start().waitFor())
        tmp.delete()
    }

    fun mkdir(root: File, rel: String) {
        val esc = (root.path + "/" + rel).map { if (it.code < 128 && it != '"' && it != '\\') it.toString() else "\\u%04x".format(it.code) }.joinToString("")
        assertEquals(0, ProcessBuilder("node", "-e", "require('fs').mkdirSync(\"$esc\",{recursive:true,mode:0o755})").start().waitFor())
    }

    // ------------------------------------------------------------------ falsches UGREEN-NAS für die Suche
    class FakeUgreen(private val udp: DatagramSocket, private val web: ServerSocket) {
        val mdnsPort get() = udp.localPort
        val webPort get() = web.localPort
        fun close() { udp.close(); web.close() }
    }

    private fun dnsName(out: ByteArrayOutputStream, n: String) { for (p in n.split('.')) { val b = p.toByteArray(); out.write(b.size); out.write(b) }; out.write(0) }
    private fun rr(out: ByteArrayOutputStream, name: String, type: Int, data: ByteArray) {
        dnsName(out, name); out.write(0); out.write(type); out.write(0x80); out.write(1); out.write(byteArrayOf(0, 0, 0, 120))
        out.write(data.size shr 8); out.write(data.size and 255); out.write(data)
    }
    private fun mdnsAnswer(id: ByteArray, smbPort: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id); out.write(byteArrayOf(0x84.toByte(), 0, 0, 0, 0, 4, 0, 0, 0, 0))
        val inst = "DXP4800PLUS-1A2B._smb._tcp.local"
        rr(out, "_smb._tcp.local", 12, ByteArrayOutputStream().also { dnsName(it, inst) }.toByteArray())
        rr(out, inst, 33, ByteArrayOutputStream().also { it.write(byteArrayOf(0, 0, 0, 0, (smbPort shr 8).toByte(), smbPort.toByte())); dnsName(it, "dxp4800plus-1a2b.local") }.toByteArray())
        rr(out, "dxp4800plus-1a2b.local", 1, byteArrayOf(127, 0, 0, 1))
        val txt = "model=DXP4800 Plus".toByteArray()
        rr(out, inst, 16, byteArrayOf(txt.size.toByte()) + txt)
        return out.toByteArray()
    }

    /** antwortet auf mDNS (Legacy-Unicast) wie ein UGREEN DXP4800 Plus und zeigt eine UGOS-Startseite */
    fun fakeUgreen(smbPort: Int): FakeUgreen {
        val udp = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            val b = ByteArray(1500)
            runCatching { while (true) { val p = DatagramPacket(b, b.size); udp.receive(p); val a = mdnsAnswer(b.copyOf(2), smbPort); udp.send(DatagramPacket(a, a.size, p.socketAddress)) } }
        }
        val web = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val c = web.accept()
                    thread(isDaemon = true) {
                        runCatching {
                            c.use { sock ->
                                val r = sock.getInputStream().bufferedReader()
                                while (r.readLine()?.isNotEmpty() == true) { }
                                val body = "<html><head><title>UGOS Pro</title></head><body>UGREEN NASync DXP4800 Plus</body></html>"
                                sock.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray())
                            }
                        }
                    }
                }
            }
        }
        return FakeUgreen(udp, web)
    }
}
