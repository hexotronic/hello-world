package com.hexotronic.fluxplayer.render

/**
 * Einordnung des Grafikchips nach GL_RENDERER. Einfache Mali-Chips (Bifrost/Midgard der Einstiegsklasse, z. B.
 * Mali-G52 MC2 im POCO C95 Pro/Redmi) und PowerVR-Einstiegs-GPUs schaffen die volle Aufbereitung nicht sauber
 * flüssig – dort rechnet die Frame-Generierung automatisch mit der sparsamsten Stufe.
 */
object GpuProfile {
    private val weakMali = Regex("""\bMali-(T\d+|G31|G51|G52|G57|G71|G72)\b""", RegexOption.IGNORE_CASE)
    private val weakPowerVr = Regex("""PowerVR\s+(Rogue\s+)?(GE|GM|G6|GX|BXE|Series\s*6|Series\s*7)""", RegexOption.IGNORE_CASE)

    fun isWeak(renderer: String): Boolean = weakMali.containsMatchIn(renderer) || weakPowerVr.containsMatchIn(renderer)
}
