package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.data.UpscalerMode
import com.hexotronic.fluxplayer.render.MpvHook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MpvHookTest {

    private fun asset(mode: UpscalerMode) = File("src/main/assets/" + mode.asset).readText()

    @Test
    fun parsesAllAnime4KModels() {
        for (mode in UpscalerMode.entries.filter { it.asset != null }) {
            val passes = MpvHook.parse(asset(mode))
            assertEquals("$mode gültig", null, MpvHook.validate(asset(mode)))
            assertTrue("$mode Passes", passes.size >= 5)
            assertTrue(passes.all { it.hook == "MAIN" })
            assertEquals("MAIN", passes.last().save)
            assertTrue(passes.last().width.endsWith("2 *"))
            assertTrue(passes.all { it.body.contains("vec4 hook()") })
            assertTrue(passes.first().binds.contains("MAIN"))
            // Shader-Quelle muss vollständig sein
            val fs = MpvHook.fragmentSource(passes.last())
            assertTrue(fs.startsWith("#version 300 es"))
            assertTrue(fs.contains("fragColor = hook();"))
        }
    }

    @Test
    fun evaluatesSizeExpressions() {
        val sizes = mapOf("MAIN" to intArrayOf(854, 480), "conv2d_last_tf" to intArrayOf(854, 480))
        assertEquals(854, MpvHook.evalSize("MAIN.w", sizes))
        assertEquals(960, MpvHook.evalSize("conv2d_last_tf.h 2 *", sizes))
        assertEquals(427, MpvHook.evalSize("MAIN.w 2 /", sizes))
        assertEquals(1708, MpvHook.evalSize("MAIN.w MAIN.w +", sizes))
    }

    @Test
    fun dumpPassesForGpuTest() {
        val dir = File("build/shaders").apply { mkdirs() }
        File(dir, "luma_in.glsl").writeText(com.hexotronic.fluxplayer.render.Shaders.LUMA_IN_FS)
        File(dir, "luma_combine.glsl").writeText(com.hexotronic.fluxplayer.render.Shaders.LUMA_COMBINE_FS)
        fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
        val sources = ArrayList<Pair<String, String>>()
        File("src/main/assets/upscalers").listFiles { f -> f.name.endsWith(".glsl") }!!.forEach { sources += it.nameWithoutExtension to it.readText() }
        val candidates = HashSet<String>()
        System.getenv("FLUX_CANDIDATES")?.let { c ->
            File(c).listFiles { f -> f.name.endsWith(".glsl") || f.name.endsWith(".hook") }?.forEach {
                sources += ("cand_" + it.nameWithoutExtension) to it.readText()
                candidates += "cand_" + it.nameWithoutExtension
            }
        }
        val report = StringBuilder()
        for ((name, text) in sources) {
            val err = MpvHook.validate(text)
            if (name in candidates) {
                report.append(name).append(": ").append(err ?: "ok").append('\n')
                if (err != null) continue
            }
            assertEquals("$name muss gültig sein", null, err)
            val shader = MpvHook.parseShader(text)
            val passesJson = shader.passes.joinToString(",\n", "[\n", "\n]") { p ->
                val off = p.offset?.let { "[${it[0]},${it[1]}]" } ?: "null"
                "{\"hook\":" + q(p.hook) + ",\"binds\":[" + p.binds.joinToString(",") { q(it) } + "],\"save\":" + q(p.save) +
                    ",\"width\":" + q(p.width) + ",\"height\":" + q(p.height) + ",\"offset\":" + off + ",\"align\":" + p.alignOffset +
                    ",\"fs\":" + q(MpvHook.fragmentSource(p, !MpvHook.needsHighp(p), shader.textures)) +
                    ",\"fs32\":" + q(MpvHook.fragmentSource(p, false, shader.textures)) + "}"
            }
            val texJson = shader.textures.joinToString(",", "[", "]") { t ->
                "{\"name\":" + q(t.name) + ",\"w\":" + t.width + ",\"h\":" + t.height + ",\"format\":" + q(t.format) +
                    ",\"linear\":" + t.linear + ",\"repeat\":" + t.repeat + ",\"b64\":" + q(java.util.Base64.getEncoder().encodeToString(t.data)) + "}"
            }
            File(dir, "ai_$name.json").writeText("{\"passes\":$passesJson,\"textures\":$texJson}")
        }
        if (candidates.isNotEmpty()) File(dir, "candidates.txt").writeText(report.toString())
    }

    @Test
    fun parsesEmbeddedTexturesOffsetsAndOutputSize() {
        // 2×1 rgba16f = 32 Byte: wie in mpv als 32-Bit-Floats 1.0 (0x3f800000, little endian „0000803f“)
        val text = "//!DESC Test\n//!HOOK LUMA\n//!BIND HOOKED\n//!BIND LUT\n//!SAVE tmp\nvec4 hook() { return texture(LUT, vec2(0.5)) * HOOKED_tex(HOOKED_pos); }\n" +
            "//!HOOK LUMA\n//!BIND HOOKED\n//!BIND tmp\n//!WIDTH OUTPUT.w\n//!HEIGHT OUTPUT.h\n//!OFFSET -0.5 0.25\nvec4 hook() { return tmp_tex(tmp_pos); }\n" +
            "//!TEXTURE LUT\n//!SIZE 2 1\n//!FORMAT rgba16f\n//!FILTER LINEAR\n" + "0000803f".repeat(8) + "\n"
        assertEquals(null, MpvHook.validate(text))
        val sh = MpvHook.parseShader(text)
        assertEquals(2, sh.passes.size)
        assertEquals(1, sh.textures.size)
        val t = sh.textures[0]
        assertEquals("LUT", t.name)
        assertEquals(2, t.width)
        assertTrue(t.linear)
        assertEquals(32, t.data.size)
        assertEquals(0x80, t.data[2].toInt() and 0xff)
        assertEquals(0x3f, t.data[3].toInt())
        assertEquals(-0.5f, sh.passes[1].offset!![0], 1e-6f)
        assertEquals("OUTPUT.w", sh.passes[1].width)
        // eingebettete Textur wird als Sampler unter ihrem Namen deklariert
        val fs = MpvHook.fragmentSource(sh.passes[0], true, sh.textures)
        assertTrue(fs.contains("uniform sampler2D LUT;"))
        assertTrue(!fs.contains("LUT_raw"))
        // tmp hat keine eigene Größe -> Größenbezug HOOKED; OUTPUT = Ziel
        assertEquals(1920, MpvHook.evalSize("OUTPUT.w", mapOf("OUTPUT" to intArrayOf(1920, 1080))))
    }

    @Test
    fun highPrecisionForUnstableNets() {
        val p = MpvHook.parse("//!HOOK LUMA\n//!BIND HOOKED\n//!WIDTH HOOKED.w 2 *\nvec4 hook() { float a = exp(HOOKED_tex(HOOKED_pos).x); return vec4(a); }\n")[0]
        assertTrue(MpvHook.needsHighp(p))
        assertTrue(MpvHook.fragmentSource(p, !MpvHook.needsHighp(p)).contains("precision highp float"))
    }

    @Test
    fun rejectsUnsupportedShaders() {
        assertTrue(MpvHook.validate("just text") != null)
        val compute = "//!HOOK MAIN\n//!BIND MAIN\n//!COMPUTE 8 8\n//!WIDTH MAIN.w 2 *\nvoid hook() { }\n"
        assertTrue(MpvHook.validate(compute)!!.contains("COMPUTE"))
        val badTex = "//!TEXTURE LUT\n//!SIZE 2 2\n//!FORMAT rgba16f\n00ff\n//!HOOK MAIN\n//!BIND MAIN\n//!BIND LUT\n//!WIDTH MAIN.w 2 *\nvec4 hook() { return MAIN_tex(MAIN_pos); }\n"
        assertTrue(MpvHook.validate(badTex)!!.contains("Datenlänge"))
        val noUpscale = "//!HOOK MAIN\n//!BIND MAIN\nvec4 hook() { return MAIN_tex(MAIN_pos); }\n"
        assertTrue(MpvHook.validate(noUpscale)!!.contains("kein Upscaler"))
        val ok = "//!HOOK MAIN\n//!BIND HOOKED\n//!WIDTH HOOKED.w 2 *\n//!HEIGHT HOOKED.h 2 *\nvec4 hook() { return HOOKED_tex(HOOKED_pos); }\n"
        assertEquals(null, MpvHook.validate(ok))
    }
}
