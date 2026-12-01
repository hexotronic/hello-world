package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.ui.theme.ThemeSpec
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Darstellung und eigene Werte: gleiche Ergebnisse wie FluxPlayer für Windows (ui-theme.js). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThemeSpecTest {

    @Test
    fun palettenUndWerte() {
        for (b in ThemeSpec.BASES.keys) for ((_, a) in ThemeSpec.ACCENTS) {
            val p = ThemeSpec.palette(b, a)
            assertTrue("Text lesbar ($b)", ThemeSpec.contrast(p.text, p.bg) >= 7)
            assertTrue("Akzent als Text ($b, $a)", ThemeSpec.contrast(p.accentText, p.surface) >= 2.9)
            assertTrue("Text auf Akzent ($b, $a)", ThemeSpec.contrast(p.onAccent, p.accent) >= 3)
        }
        assertEquals("#141414", ThemeSpec.palette("dark", "#ff7a3d").onAccent)
        assertEquals("dark", ThemeSpec.palette("unbekannt", "kaputt").base)
        assertEquals("#aabbcc", ThemeSpec.normalizeHex("ABC"))
        assertEquals("#ff0000", ThemeSpec.hsvToHex(0.0, 1.0, 1.0))
        val hsv = ThemeSpec.hexToHsv("#4d8dff")
        assertEquals("#4d8dff", ThemeSpec.hsvToHex(hsv[0], hsv[1], hsv[2]))
        assertEquals(1.75, ThemeSpec.parseNumber("1,75")!!, 1e-9)
        assertEquals(75.0, ThemeSpec.parseNumber("75 fps")!!, 1e-9)
        assertNull(ThemeSpec.parseNumber("1,2,3"))
        assertEquals(16.0 / 9, ThemeSpec.parseRatio("16:9")!!, 1e-9)
        assertEquals(2.39, ThemeSpec.parseRatio("2,39:1")!!, 1e-9)
        assertNull(ThemeSpec.parseRatio("50"))
        assertEquals(1.7, ThemeSpec.customValue("1,7", 0.25, 8.0, 0.05)!!, 1e-9)
        assertEquals(8.0, ThemeSpec.customValue("99", 0.25, 8.0, 0.05)!!, 1e-9)
    }

    @Test
    fun gleichWieWindows() {
        val dir = listOf(File("../desktop"), File("desktop")).firstOrNull { File(it, "src/renderer/player/ui-theme.js").exists() } ?: return
        val inputs = JSONObject()
            .put("palettes", JSONArray().apply {
                for (b in ThemeSpec.BASES.keys + "kaputt") for ((_, a) in ThemeSpec.ACCENTS + ("x" to "#123") + ("y" to "zz")) put(JSONArray().put(b).put(a))
            })
            .put("numbers", JSONArray(listOf("1,75", " 2.5 × ", "75 fps", "-250 ms", "1,2,3", "", ".5", "+3", "7%")))
            .put("ratios", JSONArray(listOf("16:9", "2,39:1", "2.39", "4/3", "16:0", "50", "21x9", "1,85")))
            .put("customs", JSONArray(listOf(JSONArray(listOf("1,7", 0.25, 8, 0.05)), JSONArray(listOf("0,3333", 0.0625, 16, 0.01)), JSONArray(listOf("75", 10, 240, 1)), JSONArray(listOf("-900", -500, 500, 5)))))
            .put("hsv", JSONArray(listOf(JSONArray(listOf(200, 0.7, 1)), JSONArray(listOf(15, 0.76, 1)), JSONArray(listOf(359, 0.2, 0.4)))))
        val js = try {
            val p = ProcessBuilder(
                "node", "-e",
                "const T=require('./src/renderer/player/ui-theme.js');let d='';process.stdin.setEncoding('utf8');process.stdin.on('data',c=>d+=c).on('end',()=>{const i=JSON.parse(d);" +
                    "console.log(JSON.stringify({palettes:i.palettes.map(([b,a])=>T.palette(b,a)),numbers:i.numbers.map(T.parseNumber),ratios:i.ratios.map(T.parseRatio)," +
                    "customs:i.customs.map(([t,a,b,s])=>T.customValue(t,a,b,s)),hsv:i.hsv.map(([h,s,v])=>T.hsvToHex(h,s,v))}))})"
            ).directory(dir).redirectErrorStream(true).start()
            p.outputStream.use { it.write(inputs.toString().toByteArray(Charsets.UTF_8)) }
            val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
            if (p.waitFor() != 0) return
            JSONObject(out.trim().lines().last())
        } catch (_: java.io.IOException) {
            return
        }
        val pal = js.getJSONArray("palettes")
        val pin = inputs.getJSONArray("palettes")
        for (i in 0 until pin.length()) {
            val k = ThemeSpec.palette(pin.getJSONArray(i).getString(0), pin.getJSONArray(i).getString(1))
            val j = pal.getJSONObject(i)
            val kt = mapOf("base" to k.base, "bg" to k.bg, "surface" to k.surface, "accent" to k.accent, "accentDim" to k.accentDim, "onAccent" to k.onAccent, "accentText" to k.accentText, "error" to k.error)
            for ((key, v) in kt) assertEquals("Palette $i.$key", j.getString(key), v)
        }
        fun cmp(name: String, list: JSONArray, values: List<Double?>) {
            values.forEachIndexed { i, v ->
                if (list.isNull(i)) assertNull("$name $i", v) else assertEquals("$name $i", list.getDouble(i), v!!, 1e-9)
            }
        }
        val nums = inputs.getJSONArray("numbers")
        cmp("Zahl", js.getJSONArray("numbers"), (0 until nums.length()).map { ThemeSpec.parseNumber(nums.getString(it)) })
        val rats = inputs.getJSONArray("ratios")
        cmp("Verhältnis", js.getJSONArray("ratios"), (0 until rats.length()).map { ThemeSpec.parseRatio(rats.getString(it)) })
        val cus = inputs.getJSONArray("customs")
        cmp("Wert", js.getJSONArray("customs"), (0 until cus.length()).map { val c = cus.getJSONArray(it); ThemeSpec.customValue(c.getString(0), c.getDouble(1), c.getDouble(2), c.getDouble(3)) })
        val hsv = inputs.getJSONArray("hsv")
        for (i in 0 until hsv.length()) {
            val c = hsv.getJSONArray(i)
            assertEquals("HSV $i", js.getJSONArray("hsv").getString(i), ThemeSpec.hsvToHex(c.getDouble(0), c.getDouble(1), c.getDouble(2)))
        }
    }
}
