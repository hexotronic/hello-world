package com.hexotronic.fluxplayer.ui.theme

import kotlin.math.abs
import kotlin.math.pow

/**
 * Darstellung (Designs, Akzentfarben) und Eingabe eigener Werte – gleiche Regeln wie
 * desktop/src/renderer/player/ui-theme.js (FluxPlayer für Windows).
 */
object ThemeSpec {
    data class Base(val label: String, val light: Boolean, val bg: String, val surface: String, val surface2: String, val surface3: String, val line: String, val text: String, val muted: String)

    val BASES: Map<String, Base> = linkedMapOf(
        "dark" to Base("Dunkel", false, "#0e0f12", "#17181c", "#22242a", "#2a2d34", "#34363e", "#ececef", "#a9acb5"),
        "amoled" to Base("AMOLED-Schwarz", false, "#000000", "#0a0a0c", "#141417", "#1c1c20", "#26262c", "#ececef", "#9a9aa3"),
        "midnight" to Base("Mitternachtsblau", false, "#0b1020", "#111830", "#1a2240", "#222b4d", "#2c3760", "#e8ecf8", "#a3acc8"),
        "graphite" to Base("Graphit", false, "#1c1d21", "#25272c", "#2f3238", "#383b42", "#454952", "#f0f0f2", "#b3b6bd"),
        "light" to Base("Hell", true, "#f4f4f6", "#ffffff", "#ececf0", "#e2e2e8", "#d0d0d8", "#18181c", "#5c5f68")
    )

    val ACCENTS = listOf(
        "Orange" to "#ff7a3d", "Rot" to "#ff5252", "Pink" to "#ff5fa2", "Violett" to "#9b6dff", "Indigo" to "#6f7cff",
        "Blau" to "#4d8dff", "Türkis" to "#3dd9c1", "Grün" to "#3ccf73", "Gelb" to "#ffc53d", "Silber" to "#c8ccd4"
    )
    const val DEFAULT_ACCENT = "#ff7a3d"

    data class Palette(
        val base: String, val light: Boolean, val bg: String, val surface: String, val surface2: String, val surface3: String,
        val line: String, val text: String, val muted: String, val accent: String, val accentDim: String, val onAccent: String,
        val accentText: String, val error: String
    )

    /** '#abc', 'abc', '#AABBCC' -> '#aabbcc'; sonst null. */
    fun normalizeHex(input: String?): String? {
        var s = input?.trim()?.removePrefix("#")?.lowercase() ?: return null
        if (Regex("^[0-9a-f]{3}$").matches(s)) s = s.map { "$it$it" }.joinToString("")
        return if (Regex("^[0-9a-f]{6}$").matches(s)) "#$s" else null
    }

    fun hexToRgb(hex: String): IntArray {
        val h = normalizeHex(hex) ?: "#000000"
        return intArrayOf(h.substring(1, 3).toInt(16), h.substring(3, 5).toInt(16), h.substring(5, 7).toInt(16))
    }

    /** Wie Math.round in JavaScript (halbe Werte nach oben). */
    private fun jsRound(v: Double): Int = kotlin.math.floor(v + 0.5).toInt()

    fun rgbToHex(r: Double, g: Double, b: Double): String =
        "#" + listOf(r, g, b).joinToString("") { jsRound(it).coerceIn(0, 255).toString(16).padStart(2, '0') }

    fun mix(a: String, b: String, t: Double): String {
        val x = hexToRgb(a)
        val y = hexToRgb(b)
        return rgbToHex(x[0] + (y[0] - x[0]) * t, x[1] + (y[1] - x[1]) * t, x[2] + (y[2] - x[2]) * t)
    }

    fun luminance(hex: String): Double {
        val c = hexToRgb(hex).map {
            val s = it / 255.0
            if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2]
    }

    fun contrast(a: String, b: String): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** Farbton/Sättigung/Helligkeit (h 0..360, s/v 0..1) -> Hex. */
    fun hsvToHex(h: Double, s: Double, v: Double): String {
        val hh = (((h % 360) + 360) % 360) / 60
        val c = v * s
        val x = c * (1 - abs((hh % 2) - 1))
        val m = v - c
        val (r, g, b) = when {
            hh < 1 -> Triple(c, x, 0.0)
            hh < 2 -> Triple(x, c, 0.0)
            hh < 3 -> Triple(0.0, c, x)
            hh < 4 -> Triple(0.0, x, c)
            hh < 5 -> Triple(x, 0.0, c)
            else -> Triple(c, 0.0, x)
        }
        return rgbToHex((r + m) * 255, (g + m) * 255, (b + m) * 255)
    }

    /** Hex -> Farbton/Sättigung/Helligkeit (für den Farbwähler). */
    fun hexToHsv(hex: String): DoubleArray {
        val (r, g, b) = hexToRgb(hex).map { it / 255.0 }
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        val h = when {
            d == 0.0 -> 0.0
            max == r -> 60 * (((g - b) / d) % 6)
            max == g -> 60 * ((b - r) / d + 2)
            else -> 60 * ((r - g) / d + 4)
        }
        return doubleArrayOf((h + 360) % 360, if (max == 0.0) 0.0 else d / max, max)
    }

    fun palette(baseName: String?, accentHex: String?): Palette {
        val known = BASES.containsKey(baseName)
        val base = BASES[baseName] ?: BASES.getValue("dark")
        val accent = normalizeHex(accentHex) ?: DEFAULT_ACCENT
        var accentText = accent
        var i = 0
        while (i < 8 && contrast(accentText, base.surface) < 3) {
            accentText = mix(accentText, if (base.light) "#000000" else "#ffffff", 0.15)
            i++
        }
        return Palette(
            if (known) baseName!! else "dark", base.light, base.bg, base.surface, base.surface2, base.surface3, base.line, base.text, base.muted,
            accent,
            if (base.light) mix(accent, "#ffffff", 0.72) else mix(accent, base.bg, 0.55),
            if (contrast(accent, "#141414") >= contrast(accent, "#ffffff")) "#141414" else "#ffffff",
            accentText,
            if (base.light) "#c62828" else "#ff6b6b"
        )
    }

    private val UNIT = Regex("(×|x|%|fps|hz|s|ms|dp|px)$", RegexOption.IGNORE_CASE)
    private val NUMBER = Regex("^[-+]?(\\d+(\\.\\d*)?|\\.\\d+)$")

    /** Zahl aus Eingabe (deutsches Komma erlaubt, Einheit am Ende wird ignoriert); null = ungültig. */
    fun parseNumber(text: String?): Double? {
        val s = text?.replace(Regex("\\s+"), "")?.replace(UNIT, "")?.replaceFirst(',', '.') ?: return null
        if (!NUMBER.matches(s)) return null
        return s.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /** Seitenverhältnis: '16:9', '2,39:1', '2.39' -> Zahl (0,2..5); null = ungültig. */
    fun parseRatio(text: String?): Double? {
        val s = text?.replace(Regex("\\s+"), "") ?: return null
        val m = Regex("^([0-9]+(?:[.,][0-9]+)?)[:/x×]([0-9]+(?:[.,][0-9]+)?)$", RegexOption.IGNORE_CASE).find(s)
        val v = if (m != null) {
            val a = m.groupValues[1].replace(',', '.').toDouble()
            val b = m.groupValues[2].replace(',', '.').toDouble()
            if (b <= 0) return null
            a / b
        } else parseNumber(s) ?: return null
        return if (v in 0.2..5.0) v else null
    }

    /** Eigener Wert: prüfen, auf [min, max] begrenzen, auf step runden; null = ungültig. */
    fun customValue(text: String?, min: Double, max: Double, step: Double = 0.0): Double? {
        val v = parseNumber(text) ?: return null
        val c = v.coerceIn(min, max)
        if (step <= 0) return c
        val r = kotlin.math.floor(c / step + 0.5) * step
        return kotlin.math.round(r * 1e6) / 1e6
    }
}
