package com.hexotronic.fluxplayer

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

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
}
