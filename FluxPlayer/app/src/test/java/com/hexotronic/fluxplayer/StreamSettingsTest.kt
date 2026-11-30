package com.hexotronic.fluxplayer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Übertragungs-Einstellungen: Grenzen, Profile und gleiche Werte wie FluxPlayer für Windows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StreamSettingsTest {

    @Test
    fun uebertragungsEinstellungenWieWindows() {
        val S = com.hexotronic.fluxplayer.lan.StreamSettings
        assertArrayEquals(intArrayOf(864, 1920), S.encodeSize(1080, 2400, 1080, 16)) // Hochformat: kürzere Seite 1080
        assertArrayEquals(intArrayOf(1920, 864), S.encodeSize(2400, 1080, 1080, 16))
        assertArrayEquals(intArrayOf(3840, 2160), S.encodeSize(3840, 2160, 0, 2))
        assertArrayEquals(intArrayOf(1920, 802), S.encodeSize(3440, 1440, 1080, 2))
        assertEquals(14_929_920, S.autoBitrate(1920, 1080, 60, "realtime"))
        assertEquals(23_887_872, S.autoBitrate(1920, 1080, 60, "quality"))
        assertEquals(2_000_000, S.autoBitrate(640, 360, 30, "realtime"))
        val s = S.from(org.json.JSONObject("""{"fps":500,"bufferMin":900,"bufferMax":100,"codec":"x","resolution":999}"""))
        assertEquals(120, s.fps)
        assertEquals(100, s.bufferMin)
        assertEquals(1080, s.resolution)
        assertEquals("auto", s.codec)
        assertEquals("custom", s.preset)
        assertEquals("latency", s.withPreset("latency").preset)
        assertEquals("balanced", com.hexotronic.fluxplayer.lan.StreamSettings().preset)
        assertEquals("custom", com.hexotronic.fluxplayer.lan.StreamSettings().with("fps", 30).preset)
        assertEquals(Triple(200.0, 200.0, 200.0), com.hexotronic.fluxplayer.lan.StreamSettings().with("bufferMode", "fixed").with("bufferMs", 200).clockOptions())
        assertEquals(com.hexotronic.fluxplayer.lan.StreamSettings().with("fps", 30), S.parse(com.hexotronic.fluxplayer.lan.StreamSettings().with("fps", 30).toJson().toString()))
        val c = com.hexotronic.fluxplayer.lan.PlayoutClock(50.0, 250.0, 80.0)
        c.arrive(1_000_000, 5000.0)
        c.setLimits(200.0, 200.0)
        assertEquals(200.0, c.delay, 1e-9)
        assertEquals(1000.0 + 5000.0 - 1000.0 + 200.0, c.time(1_000_000)!!, 1e-6)

        // gleiche Profile, Standardwerte und Formeln wie FluxPlayer für Windows (mirror-protocol.js)
        val dir = listOf(java.io.File("../desktop"), java.io.File("desktop")).firstOrNull { java.io.File(it, "src/renderer/player/mirror-protocol.js").exists() } ?: return
        val js = try {
            val pr = ProcessBuilder(
                "node", "-e",
                "const P=require('./src/renderer/player/mirror-protocol.js');console.log(JSON.stringify({presets:P.STREAM_PRESETS,defaults:P.STREAM_DEFAULTS," +
                    "sizes:[[1080,2400,1080,16],[2400,1080,720,16],[3840,2160,0,2],[1366,768,1440,2],[1170,2532,480,16]].map(a=>P.encodeSize(...a))," +
                    "rates:[[1920,1080,60,'realtime'],[1280,720,30,'quality'],[3840,2160,120,'quality']].map(a=>P.autoBitrate(...a))," +
                    "clamped:P.streamSettings({fps:7,bitrate:-3,keyframeSec:99.6,audioOffsetMs:-900,bufferMax:5,fit:'cover',dropLate:'ja'})}))"
            ).directory(dir).redirectErrorStream(true).start()
            val out = pr.inputStream.bufferedReader().readText()
            if (pr.waitFor() != 0) return
            org.json.JSONObject(out.trim().lines().last())
        } catch (_: java.io.IOException) {
            return // kein Node installiert
        }
        val presets = js.getJSONObject("presets")
        assertEquals(S.PRESETS.keys.toList(), presets.keys().asSequence().toList())
        for ((name, p) in S.PRESETS) {
            val jp = presets.getJSONObject(name)
            assertEquals(name, jp.keys().asSequence().toSet(), p.keys)
            for ((k, v) in p) assertEquals("$name.$k", jp.get(k).toString(), v.toString())
        }
        val defaults = js.getJSONObject("defaults")
        val kd = com.hexotronic.fluxplayer.lan.StreamSettings()
        for (k in S.KEYS) assertEquals("Standard $k", defaults.get(k).toString(), kd.get(k).toString())
        val sizes = js.getJSONArray("sizes")
        val inputs = listOf(intArrayOf(1080, 2400, 1080, 16), intArrayOf(2400, 1080, 720, 16), intArrayOf(3840, 2160, 0, 2), intArrayOf(1366, 768, 1440, 2), intArrayOf(1170, 2532, 480, 16))
        inputs.forEachIndexed { i, a ->
            val e = sizes.getJSONArray(i)
            assertArrayEquals(intArrayOf(e.getInt(0), e.getInt(1)), S.encodeSize(a[0], a[1], a[2], a[3]))
        }
        val rates = js.getJSONArray("rates")
        assertEquals(rates.getInt(0), S.autoBitrate(1920, 1080, 60, "realtime"))
        assertEquals(rates.getInt(1), S.autoBitrate(1280, 720, 30, "quality"))
        assertEquals(rates.getInt(2), S.autoBitrate(3840, 2160, 120, "quality"))
        val clamped = js.getJSONObject("clamped")
        val kc = S.from(org.json.JSONObject("""{"fps":7,"bitrate":-3,"keyframeSec":99.6,"audioOffsetMs":-900,"bufferMax":5,"fit":"cover","dropLate":"ja"}"""))
        for (k in S.KEYS) assertEquals("Begrenzt $k", clamped.get(k).toString(), kc.get(k).toString())
        assertEquals(clamped.getString("preset"), kc.preset)
    }

}
