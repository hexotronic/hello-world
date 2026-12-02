package com.hexotronic.fluxplayer.render

import android.opengl.GLES20
import android.opengl.GLES30
import android.util.Log

/** Ein Render-Pass eines mpv-User-Shaders („//!HOOK“-Format). */
data class HookPass(
    val hook: String,
    val desc: String,
    val binds: List<String>,
    val save: String,
    val width: String,
    val height: String,
    val body: String,
    val unsupported: List<String> = emptyList(),
    /** //!OFFSET in Ausgabepixeln dieses Passes (null = kein Versatz). */
    val offset: FloatArray? = null,
    /** //!OFFSET ALIGN: Ausgabe ist am Original ausgerichtet (Versatz zurücksetzen). */
    val alignOffset: Boolean = false
)

/** Eingebettete Textur eines mpv-Shaders („//!TEXTURE“, z. B. Gewichtstabellen von RAVU). */
class HookTexture(
    val name: String,
    val width: Int,
    val height: Int,
    val format: String,
    val linear: Boolean,
    val repeat: Boolean,
    val data: ByteArray
) {
    val isFloat32: Boolean get() = format.endsWith("32f")
}

/** Kompletter mpv-Shader: Render-Passes plus eingebettete Texturen. */
class HookShader(val passes: List<HookPass>, val textures: List<HookTexture>, val errors: List<String> = emptyList())

/**
 * Parser und GLSL-ES-3.00-Generator für mpv-User-Shader (z. B. Anime4K, FSRCNNX, RAVU, NNEDI3).
 * Unterstützt: DESC, HOOK, BIND, SAVE, WIDTH, HEIGHT (umgekehrte polnische Notation, auch OUTPUT = Zielgröße),
 * OFFSET (Pixelversatz, wird am Ende ausgeglichen), TEXTURE/SIZE/FORMAT/FILTER/BORDER (eingebettete
 * Texturen) sowie COMPONENTS und WHEN (ignoriert – wir entscheiden selbst). Nicht unterstützt: COMPUTE.
 */
object MpvHook {

    /** Deklarationen lokaler vec2-Variablen (meist Texturkoordinaten) -> highp. */
    private val HIGHP_VEC2 = Regex("(^|[^\\w.])vec2(\\s+[A-Za-z_]\\w*\\s*[=;,)])")

    /**
     * Texturformat -> (interne GL-Formatkonstante, Format, Typ, Bytes pro Pixel).
     * Wie in mpv kommen auch 16-Bit-Float-Formate als 32-Bit-Floats; die GPU wandelt beim Hochladen.
     */
    val TEXTURE_FORMATS: Map<String, IntArray> = mapOf(
        "rgba16f" to intArrayOf(0x881A, 0x1908, 0x1406, 16),
        "rgba32f" to intArrayOf(0x8814, 0x1908, 0x1406, 16),
        "rgba8" to intArrayOf(0x8058, 0x1908, 0x1401, 4),
        "rg16f" to intArrayOf(0x822F, 0x8227, 0x1406, 8),
        "rg32f" to intArrayOf(0x8230, 0x8227, 0x1406, 8),
        "rg8" to intArrayOf(0x822B, 0x8227, 0x1401, 2),
        "r16f" to intArrayOf(0x822D, 0x1903, 0x1406, 4),
        "r32f" to intArrayOf(0x822E, 0x1903, 0x1406, 4),
        "r8" to intArrayOf(0x8229, 0x1903, 0x1401, 1)
    )

    /** Größe für OUTPUT bei der Prüfung (2x von 640×360). */
    private val CHECK_OUTPUT = intArrayOf(1280, 720)

    fun parse(text: String): List<HookPass> = parseShader(text).passes

    fun parseShader(text: String): HookShader {
        val passes = ArrayList<HookPass>()
        val textures = ArrayList<HookTexture>()
        val errors = ArrayList<String>()
        var desc = ""
        var hook = ""
        val unsupported = ArrayList<String>()
        var binds = ArrayList<String>()
        var save = ""
        var width = ""
        var height = ""
        var offset: FloatArray? = null
        var align = false
        var texName: String? = null
        var texSize = ""
        var texFormat = ""
        var texFilter = ""
        var texBorder = ""
        val body = StringBuilder()
        var inHeader = false
        var started = false

        fun flush() {
            if (started) {
                val tn = texName
                if (tn != null) {
                    val t = buildTexture(tn, texSize, texFormat, texFilter, texBorder, body)
                    if (t is HookTexture) textures += t else errors += t as String
                } else {
                    passes += HookPass(
                        hook, desc, binds.toList(), save, width, height, body.toString().trim(), unsupported.toList(),
                        offset, align
                    )
                }
            }
            desc = ""; hook = ""; binds = ArrayList(); save = ""; width = ""; height = ""
            offset = null; align = false
            texName = null; texSize = ""; texFormat = ""; texFilter = ""; texBorder = ""
            unsupported.clear()
            body.setLength(0)
        }

        for (raw in text.lines()) {
            val line = raw.trimEnd()
            if (line.startsWith("//!")) {
                if (!inHeader) {
                    flush()
                    inHeader = true
                    started = true
                }
                val key = line.substring(3).substringBefore(' ').uppercase()
                val value = line.substring(3).substringAfter(' ', "").trim()
                when (key) {
                    "DESC" -> desc = value
                    "HOOK" -> hook = value
                    "BIND" -> binds += value
                    "SAVE" -> save = value
                    "WIDTH" -> width = value
                    "HEIGHT" -> height = value
                    "TEXTURE" -> texName = value
                    "SIZE" -> texSize = value
                    "FORMAT" -> texFormat = value
                    "FILTER" -> texFilter = value
                    "BORDER" -> texBorder = value
                    "OFFSET" -> {
                        if (value.equals("ALIGN", ignoreCase = true)) {
                            align = true
                        } else {
                            val v = value.split(Regex("\\s+")).mapNotNull { it.toFloatOrNull() }
                            if (v.size == 2) offset = floatArrayOf(v[0], v[1]) else unsupported += "OFFSET $value"
                        }
                    }
                    "COMPONENTS", "WHEN" -> Unit
                    else -> unsupported += key
                }
            } else {
                inHeader = false
                if (started) body.append(raw).append('\n')
            }
        }
        flush()
        val fixed = passes.map { p ->
            val h = p.hook.ifEmpty { "MAIN" }
            val sizeRef = p.binds.firstOrNull { it != "HOOKED" && textures.none { t -> t.name == it } } ?: h
            p.copy(
                hook = h,
                save = p.save.ifEmpty { h },
                width = p.width.ifEmpty { "$sizeRef.w" },
                height = p.height.ifEmpty { "$sizeRef.h" }
            )
        }
        return HookShader(fixed, textures, errors)
    }

    /** Baut eine eingebettete Textur; liefert bei Fehlern eine Begründung (String). */
    private fun buildTexture(name: String, size: String, format: String, filter: String, border: String, body: CharSequence): Any {
        val dims = size.split(Regex("\\s+")).filter { it.isNotEmpty() }.mapNotNull { it.toIntOrNull() }
        if (dims.size != 2 || dims[0] <= 0 || dims[1] <= 0) return "Textur $name: nur 2D-Texturen werden unterstützt (SIZE $size)."
        val fmt = format.lowercase()
        val info = TEXTURE_FORMATS[fmt] ?: return "Textur $name: Format „$format“ wird nicht unterstützt."
        if (border.isNotEmpty() && !border.equals("CLAMP", true) && !border.equals("REPEAT", true)) {
            return "Textur $name: Rand „$border“ wird nicht unterstützt."
        }
        val expected = dims[0] * dims[1] * info[3]
        val data = ByteArray(expected)
        var n = 0
        var hi = -1
        for (c in body) {
            val v = Character.digit(c, 16)
            if (v < 0) {
                if (c.isWhitespace()) continue
                return "Textur $name: Daten sind kein Hex-Text."
            }
            if (hi < 0) {
                hi = v
            } else {
                if (n >= expected) return "Textur $name: zu viele Daten."
                data[n++] = ((hi shl 4) or v).toByte()
                hi = -1
            }
        }
        if (n != expected) return "Textur $name: Datenlänge passt nicht zu SIZE/FORMAT ($n statt $expected Byte)."
        return HookTexture(name, dims[0], dims[1], fmt, filter.equals("LINEAR", true), border.equals("REPEAT", true), data)
    }

    /**
     * Prüft, ob ein (z. B. vom Nutzer geladener) mpv-Shader mit diesem Player läuft.
     * @return null wenn ok, sonst eine verständliche Begründung.
     */
    fun validate(text: String): String? {
        val shader = try {
            parseShader(text)
        } catch (e: Exception) {
            return "Datei konnte nicht gelesen werden."
        }
        val passes = shader.passes
        if (passes.isEmpty()) return "Keine mpv-Shader-Passes (//!HOOK) gefunden."
        shader.errors.firstOrNull()?.let { return it }
        val hook = passes.first().hook
        if (hook != "MAIN" && hook != "LUMA") return "Nur Shader für MAIN oder LUMA werden unterstützt (gefunden: $hook)."
        if (passes.any { it.hook != hook }) return "Shader mit mehreren Hook-Zielen werden nicht unterstützt."
        val unsupported = passes.flatMap { it.unsupported }.toSet()
        if (unsupported.isNotEmpty()) {
            val compute = if ("COMPUTE" in unsupported) " – Compute-Shader (z. B. CuNNy, neue ArtCNN-Versionen) laufen hier nicht; ArtCNN gibt es im Katalog als passende Version" else ""
            return "Nicht unterstützte Direktiven: ${unsupported.joinToString()}$compute."
        }
        val texNames = shader.textures.map { it.name }.toSet()
        val known = HashSet<String>().apply { add(hook); add("HOOKED"); addAll(texNames) }
        val sizes = HashMap<String, IntArray>().apply {
            put(hook, intArrayOf(640, 360))
            put("HOOKED", intArrayOf(640, 360))
            put("OUTPUT", CHECK_OUTPUT)
        }
        var outW = 640
        for (p in passes) {
            val missing = p.binds.filter { it !in known }
            if (missing.isNotEmpty()) return "Unbekannte Texturen: ${missing.joinToString()}."
            val w = try {
                evalSize(p.width, sizes)
            } catch (e: Exception) {
                return "Größenangabe nicht auswertbar: ${p.width}"
            }
            val h = try {
                evalSize(p.height, sizes)
            } catch (e: Exception) {
                return "Größenangabe nicht auswertbar: ${p.height}"
            }
            if (w <= 0 || h <= 0 || w > 640 * 8) return "Ungültige Ausgabegröße."
            if (p.save in texNames) return "Ein Pass überschreibt die eingebettete Textur ${p.save}."
            known += p.save
            if (p.save == hook) {
                outW = w
                sizes[hook] = intArrayOf(w, h)
                sizes["HOOKED"] = intArrayOf(w, h)
            } else {
                sizes[p.save] = intArrayOf(w, h)
            }
            if (!p.body.contains("hook()")) return "Pass ohne hook()-Funktion."
        }
        if (passes.none { it.save == hook }) return "Der Shader schreibt kein Ergebnis zurück ($hook)."
        if (outW <= 640) return "Das ist kein Upscaler (Ausgabe nicht größer als Eingabe)."
        return null
    }

    /**
     * Rechnung in voller Genauigkeit nötig? Netze mit exp()/Bit-Tricks (NNEDI3) laufen in FP16 über.
     */
    fun needsHighp(pass: HookPass): Boolean =
        pass.body.contains("intBitsToFloat") || pass.body.contains("exp(")

    /** Wertet einen Größenausdruck in umgekehrter polnischer Notation aus, z. B. „conv2d_tf.w 2 *“. */
    fun evalSize(expr: String, sizes: Map<String, IntArray>): Int {
        val stack = ArrayDeque<Double>()
        for (tok in expr.trim().split(Regex("\\s+"))) {
            when {
                tok == "+" || tok == "-" || tok == "*" || tok == "/" -> {
                    val b = stack.removeLast()
                    val a = stack.removeLast()
                    stack.addLast(
                        when (tok) {
                            "+" -> a + b
                            "-" -> a - b
                            "*" -> a * b
                            else -> a / b
                        }
                    )
                }
                tok.endsWith(".w") || tok.endsWith(".width") -> {
                    val name = tok.substringBeforeLast('.')
                    stack.addLast((sizes[name] ?: error("Unbekannte Textur $name"))[0].toDouble())
                }
                tok.endsWith(".h") || tok.endsWith(".height") -> {
                    val name = tok.substringBeforeLast('.')
                    stack.addLast((sizes[name] ?: error("Unbekannte Textur $name"))[1].toDouble())
                }
                else -> stack.addLast(tok.toDouble())
            }
        }
        return Math.round(stack.removeLast()).toInt()
    }

    /**
     * Erzeugt den Fragment-Shader eines Passes (alle Texturen decken denselben Bildausschnitt ab).
     * [fp16]: Netzrechnung in mediump (doppelt so schnell auf Mali/Adreno); Texturkoordinaten bleiben
     * highp (gl_FragCoord, Größen, lokale vec2-Variablen), damit auch große Bilder exakt abgetastet werden.
     */
    fun fragmentSource(pass: HookPass, fp16: Boolean = true, textures: List<HookTexture> = emptyList()): String {
        val sb = StringBuilder()
        sb.append("#version 300 es\n")
        if (fp16) {
            sb.append("precision mediump float;\nprecision highp int;\nprecision mediump sampler2D;\n")
        } else {
            sb.append("precision highp float;\nprecision highp int;\nprecision highp sampler2D;\n")
        }
        sb.append("uniform highp vec2 uOutSize;\nout vec4 fragColor;\n")
        for (name in pass.binds) {
            val t = textures.firstOrNull { it.name == name }
            if (t != null) {
                // eingebettete Textur: direkt als Sampler unter ihrem Namen (wie in mpv)
                sb.append("uniform ${if (t.isFloat32) "highp " else ""}sampler2D $name;\n")
                continue
            }
            sb.append("uniform sampler2D ${name}_raw;\n")
            sb.append("uniform highp vec2 ${name}_size;\n")
            sb.append("uniform highp vec2 ${name}_pt;\n")
            sb.append("#define ${name}_pos (gl_FragCoord.xy / uOutSize)\n")
            sb.append("#define ${name}_tex(pos) texture(${name}_raw, (pos))\n")
            sb.append("#define ${name}_texOff(off) ${name}_tex(${name}_pos + ${name}_pt * vec2(off))\n")
            sb.append("#define ${name}_mul 1.0\n")
        }
        val hooked = pass.hook
        if (hooked in pass.binds && "HOOKED" !in pass.binds) {
            for (suffix in listOf("raw", "size", "pt", "pos", "mul")) sb.append("#define HOOKED_$suffix ${hooked}_$suffix\n")
            sb.append("#define HOOKED_tex(pos) ${hooked}_tex(pos)\n#define HOOKED_texOff(off) ${hooked}_texOff(off)\n")
        }
        val body = if (fp16) HIGHP_VEC2.replace(pass.body) { m -> m.groupValues[1] + "highp vec2" + m.groupValues[2] } else pass.body
        sb.append(body).append('\n')
        sb.append("void main() {\n    fragColor = hook();\n}\n")
        return sb.toString()
    }
}

/**
 * Führt einen mpv-Hook-Upscaler (z. B. Anime4K CNN x2, RAVU, NNEDI3) auf der GPU aus.
 * Zwischenergebnisse liegen in RGBA16F-Texturen (Werte können negativ sein).
 * Nur auf dem GL-Thread (oder einem Kontext mit geteilten Objekten) verwenden.
 */
class HookUpscaler(private val shader: HookShader, private val drawQuad: () -> Unit) {

    constructor(passes: List<HookPass>, drawQuad: () -> Unit) : this(HookShader(passes, emptyList()), drawQuad)

    private class Target(val tex: Int, val fbo: Int, val w: Int, val h: Int)

    private val passes = shader.passes
    private val programs = IntArray(passes.size)
    private val outSizeLoc = IntArray(passes.size)
    private val bindLocs = Array(passes.size) { IntArray(passes[it].binds.size * 3) }
    private val targets = HashMap<String, Target>()
    private val userTex = HashMap<String, Int>()
    private val hookName = passes.firstOrNull()?.hook ?: "MAIN"
    private var progLumaIn = 0
    private var progCombine = 0
    private var progCopy = 0
    var ok = false
        private set

    /**
     * Verbleibender Bildversatz des letzten Ergebnisses (normierte Koordinaten, wird beim Abtasten addiert).
     * Bei LUMA-Shadern schon im Zusammenführen ausgeglichen (dann 0).
     */
    val outputOffset = FloatArray(2)

    init {
        try {
            for (t in shader.textures) userTex[t.name] = uploadTexture(t)
            passes.forEachIndexed { i, p ->
                val fp16 = !MpvHook.needsHighp(p)
                val prog = GlUtil.buildProgram(Shaders.VS_ES3, MpvHook.fragmentSource(p, fp16, shader.textures))
                programs[i] = prog
                outSizeLoc[i] = GLES20.glGetUniformLocation(prog, "uOutSize")
                p.binds.forEachIndexed { j, name ->
                    if (name in userTex) {
                        bindLocs[i][j * 3] = GLES20.glGetUniformLocation(prog, name)
                        bindLocs[i][j * 3 + 1] = -1
                        bindLocs[i][j * 3 + 2] = -1
                    } else {
                        bindLocs[i][j * 3] = GLES20.glGetUniformLocation(prog, "${name}_raw")
                        bindLocs[i][j * 3 + 1] = GLES20.glGetUniformLocation(prog, "${name}_size")
                        bindLocs[i][j * 3 + 2] = GLES20.glGetUniformLocation(prog, "${name}_pt")
                    }
                }
            }
            if (hookName == "LUMA") {
                progLumaIn = GlUtil.buildProgram(Shaders.VS_ES3, Shaders.LUMA_IN_FS)
                progCombine = GlUtil.buildProgram(Shaders.VS_ES3, Shaders.LUMA_COMBINE_FS)
            }
            ok = passes.isNotEmpty() && passes.any { it.save == hookName }
        } catch (e: Exception) {
            Log.w("HookUpscaler", "Shader konnte nicht gebaut werden", e)
            release()
        }
    }

    private fun uploadTexture(t: HookTexture): Int {
        val f = MpvHook.TEXTURE_FORMATS[t.format] ?: error("Format ${t.format}")
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES30.glTexStorage2D(GLES20.GL_TEXTURE_2D, 1, f[0], t.width, t.height)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        val buf = java.nio.ByteBuffer.allocateDirect(t.data.size).order(java.nio.ByteOrder.nativeOrder())
        buf.put(t.data).rewind()
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, t.width, t.height, f[1], f[2], buf)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
        // 32-Bit-Float lässt sich auf vielen GPUs nicht linear filtern -> dann nächstgelegenes Texel
        val linearOk = t.linear && (!t.isFloat32 ||
            (GLES20.glGetString(GLES20.GL_EXTENSIONS) ?: "").contains("OES_texture_float_linear"))
        val filter = if (linearOk) GLES20.GL_LINEAR else GLES20.GL_NEAREST
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter)
        val wrap = if (t.repeat) GLES20.GL_REPEAT else GLES20.GL_CLAMP_TO_EDGE
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, wrap)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, wrap)
        return ids[0]
    }

    /**
     * Ausgabegröße für eine Eingabe der Größe w×h (bei Anime4K x2: doppelt).
     * [targetW]/[targetH] = gewünschte Endgröße (OUTPUT, z. B. für RAVU-Zoom).
     */
    fun outputSize(w: Int, h: Int, targetW: Int = w * 2, targetH: Int = h * 2): IntArray {
        val sizes = HashMap<String, IntArray>()
        sizes[hookName] = intArrayOf(w, h)
        sizes["HOOKED"] = intArrayOf(w, h)
        sizes["OUTPUT"] = intArrayOf(targetW, targetH)
        var out = intArrayOf(w, h)
        for (p in passes) {
            val s = intArrayOf(MpvHook.evalSize(p.width, sizes), MpvHook.evalSize(p.height, sizes))
            if (p.save == hookName) {
                out = s
                sizes[hookName] = s
                sizes["HOOKED"] = s
            } else sizes[p.save] = s
        }
        return out
    }

    /** Rechnet [srcTex] (RGB, w×h) hoch und schreibt das Ergebnis in [outFbo] (Größe = [outputSize]). */
    fun run(srcTex: Int, w: Int, h: Int, outFbo: Int, targetW: Int = w * 2, targetH: Int = h * 2) {
        outputOffset[0] = 0f
        outputOffset[1] = 0f
        if (!ok) return
        val sizes = HashMap<String, IntArray>()
        val texIds = HashMap<String, Int>()
        GLES20.glDisable(GLES20.GL_BLEND)
        var input = srcTex
        if (hookName == "LUMA") {
            // Helligkeit (BT.709) für Luma-Netze extrahieren
            val y = target("__Y_IN", w, h)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, y.fbo)
            GLES20.glViewport(0, 0, w, h)
            GLES20.glUseProgram(progLumaIn)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(progLumaIn, "uSrc"), 0)
            drawQuad()
            input = y.tex
        }
        sizes[hookName] = intArrayOf(w, h)
        texIds[hookName] = input
        sizes["HOOKED"] = intArrayOf(w, h)
        texIds["HOOKED"] = input
        sizes["OUTPUT"] = intArrayOf(targetW, targetH)
        for ((name, id) in userTex) texIds[name] = id
        var outW = w
        var outH = h
        // Versatz des Hook-Ziels in normierten Koordinaten (mpv //!OFFSET, in Ausgabepixeln)
        var offX = 0f
        var offY = 0f
        passes.forEachIndexed { i, p ->
            val ow = MpvHook.evalSize(p.width, sizes)
            val oh = MpvHook.evalSize(p.height, sizes)
            val isOut = p.save == hookName
            val tgt = when {
                isOut && hookName == "MAIN" && i == passes.lastIndex -> null
                isOut -> target("__OUT_$i", ow, oh)
                else -> target(p.save, ow, oh)
            }
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, tgt?.fbo ?: outFbo)
            GLES20.glViewport(0, 0, ow, oh)
            GLES20.glUseProgram(programs[i])
            GLES20.glUniform2f(outSizeLoc[i], ow.toFloat(), oh.toFloat())
            p.binds.forEachIndexed { j, name ->
                val tex = texIds[name] ?: error("Textur $name fehlt")
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + j)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
                GLES20.glUniform1i(bindLocs[i][j * 3], j)
                val sz = sizes[name]
                // jeden Wert einzeln setzen: Faltungen nutzen meist nur _pt (Nachbarabstand), nicht _size –
                // früher hing _pt an _size, blieb dann 0 und jedes Netz sah nur den eigenen Pixel
                if (sz != null && bindLocs[i][j * 3 + 1] >= 0) GLES20.glUniform2f(bindLocs[i][j * 3 + 1], sz[0].toFloat(), sz[1].toFloat())
                if (sz != null && bindLocs[i][j * 3 + 2] >= 0) GLES20.glUniform2f(bindLocs[i][j * 3 + 2], 1f / sz[0], 1f / sz[1])
            }
            drawQuad()
            if (tgt != null) {
                val key = if (isOut) hookName else p.save
                sizes[key] = intArrayOf(ow, oh)
                texIds[key] = tgt.tex
                if (isOut) {
                    sizes["HOOKED"] = intArrayOf(ow, oh)
                    texIds["HOOKED"] = tgt.tex
                }
            }
            if (isOut) {
                outW = ow
                outH = oh
                if (p.alignOffset) {
                    offX = 0f
                    offY = 0f
                } else p.offset?.let {
                    offX += it[0] / ow
                    offY += it[1] / oh
                }
            }
        }
        val result = texIds[hookName] ?: return
        if (hookName == "LUMA") {
            // hochgerechnete Helligkeit + Farbe aus der bikubischen Vergrößerung
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outFbo)
            GLES20.glViewport(0, 0, outW, outH)
            GLES20.glUseProgram(progCombine)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, result)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(progCombine, "uSrc"), 0)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(progCombine, "uLuma"), 1)
            GLES20.glUniform2f(GLES20.glGetUniformLocation(progCombine, "uOutSize"), outW.toFloat(), outH.toFloat())
            GLES20.glUniform2f(GLES20.glGetUniformLocation(progCombine, "uLumaOff"), offX, offY)
            drawQuad()
        } else {
            if (passes.last().save != hookName) {
                // Ergebnis liegt in einer Zwischentextur (Hook-Ziel nicht im letzten Pass) -> kopieren
                if (progCopy == 0) progCopy = GlUtil.buildProgram(Shaders.VS_ES3, Shaders.BLIT_FS)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outFbo)
                GLES20.glViewport(0, 0, outW, outH)
                GLES20.glUseProgram(progCopy)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, result)
                GLES20.glUniform1i(GLES20.glGetUniformLocation(progCopy, "uTex"), 0)
                drawQuad()
            }
            outputOffset[0] = offX
            outputOffset[1] = offY
        }
    }

    private fun target(name: String, w: Int, h: Int): Target {
        val key = "$name@${w}x$h"
        targets[key]?.let { return it }
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES30.glTexStorage2D(GLES20.GL_TEXTURE_2D, 1, GLES30.GL_RGBA16F, w, h)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val fbo = GlUtil.createFramebuffer(ids[0])
        val t = Target(ids[0], fbo, w, h)
        targets[key] = t
        return t
    }

    /** Zwischentexturen freigeben (z. B. bei Auflösungswechsel). */
    fun releaseTargets() {
        for (t in targets.values) {
            GlUtil.deleteFramebuffer(t.fbo)
            GlUtil.deleteTexture(t.tex)
        }
        targets.clear()
    }

    fun release() {
        releaseTargets()
        for (id in userTex.values) GlUtil.deleteTexture(id)
        userTex.clear()
        for (p in programs) GlUtil.deleteProgram(p)
        programs.fill(0)
        GlUtil.deleteProgram(progLumaIn)
        GlUtil.deleteProgram(progCombine)
        GlUtil.deleteProgram(progCopy)
        progCopy = 0
        progLumaIn = 0
        progCombine = 0
        ok = false
    }

    companion object {
        /** Prüft, ob die GPU in RGBA16F rendern kann (Voraussetzung für die KI-Upscaler). */
        fun floatTargetsSupported(): Boolean {
            val version = GLES20.glGetString(GLES20.GL_VERSION) ?: ""
            val ext = GLES20.glGetString(GLES20.GL_EXTENSIONS) ?: ""
            val es32 = Regex("OpenGL ES (\\d+)\\.(\\d+)").find(version)?.let {
                val major = it.groupValues[1].toInt()
                val minor = it.groupValues[2].toInt()
                major > 3 || (major == 3 && minor >= 2)
            } ?: false
            if (!(es32 || ext.contains("GL_EXT_color_buffer_half_float") || ext.contains("GL_EXT_color_buffer_float"))) {
                return false
            }
            // tatsächlich ein RGBA16F-Framebuffer anlegen
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
            GLES30.glTexStorage2D(GLES20.GL_TEXTURE_2D, 1, GLES30.GL_RGBA16F, 4, 4)
            val fb = IntArray(1)
            GLES20.glGenFramebuffers(1, fb, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb[0])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, ids[0], 0)
            val ok = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glDeleteFramebuffers(1, fb, 0)
            GLES20.glDeleteTextures(1, ids, 0)
            return ok
        }
    }
}
