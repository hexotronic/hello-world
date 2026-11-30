package com.hexotronic.fluxplayer.lan

import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Übertragungs-Einstellungen der Live-Spiegelung – gleiche Namen, Profile, Grenzen und Formeln wie
 * `streamSettings` in desktop/src/renderer/player/mirror-protocol.js.
 */
data class StreamSettings(
    // Senden
    val fps: Int = 60,
    /** Kürzere Bildseite in Pixeln; 0 = Original (bis 4K). */
    val resolution: Int = 1080,
    /** Mbit/s; 0 = automatisch nach Bildgröße und fps. */
    val bitrate: Int = 0,
    val adaptive: Boolean = true,
    val keyframeSec: Int = 10,
    val codec: String = "auto",
    val encoderMode: String = "realtime",
    val sendAudio: Boolean = true,
    // Empfangen
    val bufferMode: String = "auto",
    val bufferMs: Int = 70,
    val bufferMin: Int = 50,
    val bufferMax: Int = 250,
    val audioOffsetMs: Int = 0,
    val playAudio: Boolean = true,
    val dropLate: Boolean = true,
    val fit: String = "contain"
) {
    /** Name des Profils, dem die Werte entsprechen, sonst "custom". */
    val preset: String
        get() = PRESETS.entries.firstOrNull { (_, p) -> p.all { (k, v) -> get(k) == v } }?.key ?: "custom"

    fun get(key: String): Any = when (key) {
        "fps" -> fps
        "resolution" -> resolution
        "bitrate" -> bitrate
        "adaptive" -> adaptive
        "keyframeSec" -> keyframeSec
        "codec" -> codec
        "encoderMode" -> encoderMode
        "sendAudio" -> sendAudio
        "bufferMode" -> bufferMode
        "bufferMs" -> bufferMs
        "bufferMin" -> bufferMin
        "bufferMax" -> bufferMax
        "audioOffsetMs" -> audioOffsetMs
        "playAudio" -> playAudio
        "dropLate" -> dropLate
        "fit" -> fit
        else -> throw IllegalArgumentException(key)
    }

    fun toJson(): JSONObject = JSONObject().also { o -> KEYS.forEach { o.put(it, get(it)) } }

    /** Einen Wert ändern (geprüft). */
    fun with(key: String, value: Any): StreamSettings = from(toJson().put(key, value))

    fun withPreset(name: String): StreamSettings {
        val p = PRESETS[name] ?: return this
        val o = toJson()
        p.forEach { (k, v) -> o.put(k, v) }
        return from(o)
    }

    /** Ziel-Bitrate in Bit/s für eine Kodiergröße. */
    fun targetBitrate(w: Int, h: Int, fpsNow: Int = fps): Int = if (bitrate > 0) bitrate * 1_000_000 else autoBitrate(w, h, fpsNow, encoderMode)

    /** Puffer-Grenzen: start, min, max (ms); fest = alle gleich. */
    fun clockOptions(): Triple<Double, Double, Double> =
        if (bufferMode == "fixed") Triple(bufferMs.toDouble(), bufferMs.toDouble(), bufferMs.toDouble())
        else Triple(bufferMs.coerceIn(bufferMin, bufferMax).toDouble(), bufferMin.toDouble(), bufferMax.toDouble())

    companion object {
        val KEYS = listOf(
            "fps", "resolution", "bitrate", "adaptive", "keyframeSec", "codec", "encoderMode", "sendAudio",
            "bufferMode", "bufferMs", "bufferMin", "bufferMax", "audioOffsetMs", "playAudio", "dropLate", "fit"
        )
        val PRESETS: Map<String, Map<String, Any>> = linkedMapOf(
            "latency" to mapOf("fps" to 60, "resolution" to 720, "bitrate" to 0, "adaptive" to true, "keyframeSec" to 4, "encoderMode" to "realtime", "bufferMode" to "auto", "bufferMs" to 30, "bufferMin" to 15, "bufferMax" to 120, "dropLate" to true),
            "balanced" to mapOf("fps" to 60, "resolution" to 1080, "bitrate" to 0, "adaptive" to true, "keyframeSec" to 10, "encoderMode" to "realtime", "bufferMode" to "auto", "bufferMs" to 70, "bufferMin" to 50, "bufferMax" to 250, "dropLate" to true),
            "smooth" to mapOf("fps" to 60, "resolution" to 1080, "bitrate" to 0, "adaptive" to true, "keyframeSec" to 10, "encoderMode" to "realtime", "bufferMode" to "auto", "bufferMs" to 150, "bufferMin" to 120, "bufferMax" to 500, "dropLate" to false),
            "quality" to mapOf("fps" to 60, "resolution" to 0, "bitrate" to 0, "adaptive" to true, "keyframeSec" to 10, "encoderMode" to "quality", "bufferMode" to "auto", "bufferMs" to 150, "bufferMin" to 100, "bufferMax" to 400, "dropLate" to true)
        )
        val PRESET_NAMES = mapOf("latency" to "Geringe Latenz", "balanced" to "Ausgewogen", "smooth" to "Flüssig", "quality" to "Beste Qualität", "custom" to "Eigene")
        val FPS_CHOICES = listOf(15, 24, 30, 48, 60, 90, 120)
        val RESOLUTION_CHOICES = listOf(480, 720, 1080, 1440, 2160, 0)
        private val RANGES = mapOf(
            "fps" to (10 to 120), "bitrate" to (0 to 100), "keyframeSec" to (1 to 30), "bufferMs" to (0 to 1000),
            "bufferMin" to (0 to 1000), "bufferMax" to (20 to 2000), "audioOffsetMs" to (-500 to 500)
        )

        /** Gespeicherte Werte prüfen und mit Standardwerten auffüllen (wie streamSettings in JS). */
        fun from(o: JSONObject?): StreamSettings {
            val d = StreamSettings()
            if (o == null) return d
            fun num(k: String, def: Int): Int {
                val v = o.opt(k) as? Number ?: (o.opt(k) as? String)?.toDoubleOrNull() ?: return def
                val dv = v.toDouble()
                if (!dv.isFinite()) return def
                val (a, b) = RANGES.getValue(k)
                return Math.round(dv).toInt().coerceIn(a, b)
            }
            fun choice(k: String, options: List<String>, def: String) = o.optString(k, def).takeIf { it in options } ?: def
            fun bool(k: String, def: Boolean) = (o.opt(k) as? Boolean) ?: def
            val res = (o.opt("resolution") as? Number)?.toInt()?.takeIf { it in RESOLUTION_CHOICES } ?: d.resolution
            var s = StreamSettings(
                fps = num("fps", d.fps), resolution = res, bitrate = num("bitrate", d.bitrate), adaptive = bool("adaptive", d.adaptive),
                keyframeSec = num("keyframeSec", d.keyframeSec), codec = choice("codec", listOf("auto", "h264", "vp8"), d.codec),
                encoderMode = choice("encoderMode", listOf("realtime", "quality"), d.encoderMode), sendAudio = bool("sendAudio", d.sendAudio),
                bufferMode = choice("bufferMode", listOf("auto", "fixed"), d.bufferMode), bufferMs = num("bufferMs", d.bufferMs),
                bufferMin = num("bufferMin", d.bufferMin), bufferMax = num("bufferMax", d.bufferMax), audioOffsetMs = num("audioOffsetMs", d.audioOffsetMs),
                playAudio = bool("playAudio", d.playAudio), dropLate = bool("dropLate", d.dropLate), fit = choice("fit", listOf("contain", "cover"), d.fit)
            )
            if (s.bufferMin > s.bufferMax) s = s.copy(bufferMin = s.bufferMax)
            return s
        }

        fun parse(json: String?): StreamSettings = try {
            from(json?.let { JSONObject(it) })
        } catch (_: Exception) {
            StreamSettings()
        }

        /** Bitrate nach Bildgröße und fps (ca. 0,12 Bit pro Pixel), „Qualität“ 1,6-fach. */
        fun autoBitrate(w: Int, h: Int, fps: Int, mode: String): Int {
            val q = mode == "quality"
            val v = w.toDouble() * h * fps * 0.12 * (if (q) 1.6 else 1.0)
            return v.coerceIn(2e6, if (q) 80e6 else 50e6).roundToInt()
        }

        /**
         * Kodiergröße: kürzere Seite ≤ resolution (0 = bis 2160), längere ≤ resolution·16/9 und ≤ 4096,
         * nie größer als die Quelle; Vielfache von align.
         */
        fun encodeSize(w: Int, h: Int, resolution: Int, align: Int = 2): IntArray {
            val res = if (resolution > 0) resolution else 2160
            val short = min(w, h).toDouble()
            val long = max(w, h).toDouble()
            val k = minOf(1.0, res / short, res * 16.0 / 9.0 / long, 4096.0 / long)
            fun fit(v: Int) = max(align * 8, kotlin.math.floor(v * k / align).toInt() * align)
            return intArrayOf(fit(w), fit(h))
        }
    }
}

/** Zählt Ereignisse der letzten Sekunde (fps, Bytes/s) für die Info-Anzeige. */
class RateMeter(private val windowMs: Long = 1000) {
    private val ev = ArrayDeque<LongArray>()
    var total = 0L
        private set

    @Synchronized
    fun add(nowMs: Long, amount: Long = 1) {
        ev.addLast(longArrayOf(nowMs, amount))
        total += amount
        trim(nowMs)
    }

    @Synchronized
    fun rate(nowMs: Long): Double {
        trim(nowMs)
        return ev.sumOf { it[1] } * 1000.0 / windowMs
    }

    private fun trim(now: Long) {
        while (ev.isNotEmpty() && now - ev.first()[0] > windowMs) ev.removeFirst()
    }
}

/** Eine Zeile der Stream-Info (Wert orange, wenn auffällig). */
data class InfoRow(val label: String, val value: String, val warn: Boolean = false)
data class InfoGroup(val title: String, val rows: List<InfoRow>)

object InfoFormat {
    fun rate(bitsPerSecond: Double): String =
        if (bitsPerSecond >= 1e6) String.format(java.util.Locale.GERMANY, "%.1f Mbit/s", bitsPerSecond / 1e6) else "${(bitsPerSecond / 1e3).roundToInt()} kbit/s"
    fun fps(v: Double): String = String.format(java.util.Locale.GERMANY, "%.1f fps", v)
    fun duration(ms: Long): String {
        val s = ms / 1000
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }
    fun text(groups: List<InfoGroup>): String = groups.joinToString("\n\n") { g ->
        g.title.uppercase() + "\n" + g.rows.joinToString("\n") { "${it.label}: ${it.value}" }
    }
}
