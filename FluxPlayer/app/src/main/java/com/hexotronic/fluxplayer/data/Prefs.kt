package com.hexotronic.fluxplayer.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/** Zentrale Einstellungen (SharedPreferences). */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("flux_prefs", Context.MODE_PRIVATE)

    // Frame-Generierung
    var frameGenMode: FrameGenMode
        get() = enumValue("frame_gen_mode", FrameGenMode.MOTION)
        set(v) = putString("frame_gen_mode", v.name)
    var frameGenQuality: FrameGenQuality
        get() = enumValue("frame_gen_quality", FrameGenQuality.BALANCED)
        set(v) = putString("frame_gen_quality", v.name)
    var highRefreshRate: Boolean
        get() = sp.getBoolean("high_refresh", true)
        set(v) = putBool("high_refresh", v)
    /** Artefakt-Schutz der Zwischenbilder: 0 = aus (überblenden), 1 = normal, 2 = stark. */
    var artifactMask: Int
        get() = sp.getInt("frame_artifact_mask", 1).coerceIn(0, 2)
        set(v) = sp.edit().putInt("frame_artifact_mask", v.coerceIn(0, 2)).apply()
    /** Zeilensprung (alte Camcorder, DV, DVD, 1080i) erkennen und Halbbilder trennen. */
    var deinterlace: Boolean
        get() = sp.getBoolean("deinterlace", true)
        set(v) = putBool("deinterlace", v)
    var slowMoBoost: Boolean
        get() = sp.getBoolean("slowmo_boost", true)
        set(v) = putBool("slowmo_boost", v)
    /** Gewähltes Modell für „Selbst bestimmen“ (nie OFF – dafür gibt es den Schalter). */
    var upscaler: UpscalerMode
        get() = enumValue("upscaler", UpscalerMode.EDGE).let { if (it == UpscalerMode.OFF) UpscalerMode.EDGE else it }
        set(v) = putString("upscaler", (if (v == UpscalerMode.OFF) UpscalerMode.EDGE else v).name)
    var upscalerEnabled: Boolean
        get() = if (sp.contains("upscaler_on")) sp.getBoolean("upscaler_on", true)
        else enumValue("upscaler", UpscalerMode.EDGE) != UpscalerMode.OFF
        set(v) = putBool("upscaler_on", v)
    /** Dateiname des gewählten eigenen Upscalers (im App-Verzeichnis „upscalers“). */
    var customUpscaler: String?
        get() = sp.getString("custom_upscaler", null)
        set(v) = sp.edit().putString("custom_upscaler", v).apply()
    /** true = Player wählt Modell und Faktor selbst, false = selbst bestimmen. */
    var upscalerAuto: Boolean
        get() = sp.getBoolean("upscaler_auto", true)
        set(v) = putBool("upscaler_auto", v)
    /** Automatik: KI auch bei Filmen & Spielen (sonst nur bei Anime/Zeichentrick). */
    var upscaleAiFilm: Boolean
        get() = sp.getBoolean("upscale_ai_film", true)
        set(v) = putBool("upscale_ai_film", v)
    /** Inhalt für die Automatik: "auto" (erkennen), "film" (Film & Spiele), "anime" (Anime & Zeichentrick). */
    var upscaleContent: String
        get() = sp.getString("upscale_content", "auto").takeIf { it == "film" || it == "anime" } ?: "auto"
        set(v) = sp.edit().putString("upscale_content", v).apply()
    /** Hochrechnen: Vielfaches der Videoauflösung (frei 1,1–8×), 0 = automatisch (Displayauflösung). */
    var upscaleFactor: Float
        get() = if (sp.contains("upscale_factor_v")) sp.getFloat("upscale_factor_v", 0f)
        else enumValue("upscale_factor", UpscaleFactor.AUTO).factor // ältere Versionen: feste Stufen
        set(v) = sp.edit().putFloat("upscale_factor_v", v).apply()
    var sharpness: Float
        get() = sp.getFloat("sharpness", 0.3f)
        set(v) = sp.edit().putFloat("sharpness", v).apply()
    /** FluxLink (Verbindung mit FluxPlayer für Windows) aktiv. */
    var lanEnabled: Boolean
        get() = sp.getBoolean("lan_enabled", true)
        set(v) = putBool("lan_enabled", v)
    /** FluxLink im Hintergrund weiterlaufen lassen (Vordergrunddienst), damit der PC das Handy jederzeit erreicht. */
    var lanBackground: Boolean
        get() = sp.getBoolean("lan_background", false)
        set(v) = putBool("lan_background", v)
    /** Videos dieses Geräts für gekoppelte Geräte freigeben. */
    var lanShare: Boolean
        get() = sp.getBoolean("lan_share", true)
        set(v) = putBool("lan_share", v)
    /** „Weiterschauen“ mit gekoppelten Geräten abgleichen (FluxLink). */
    var syncContinue: Boolean
        get() = sp.getBoolean("sync_continue", true)
        set(v) = putBool("sync_continue", v)
    /** Schlüssel -> Zeitpunkt: vom anderen Gerät angebotene Videos, die hier entfernt wurden */
    var continueDismissed: Map<String, Long>
        get() = try {
            val o = org.json.JSONObject(sp.getString("continue_dismissed", null) ?: "{}")
            o.keys().asSequence().associateWith { o.optLong(it) }
        } catch (_: Exception) {
            emptyMap()
        }
        set(v) = sp.edit().putString("continue_dismissed", org.json.JSONObject(v.entries.sortedByDescending { it.value }.take(200).associate { it.key to it.value }).toString()).apply()
    /** Name dieses Geräts im Netzwerk. */
    var deviceName: String
        get() = sp.getString("device_name", null)?.takeIf { it.isNotBlank() }
            ?: (android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android")
        set(v) = sp.edit().putString("device_name", v.trim().take(40)).apply()
    /** Beim Zoomen nur den sichtbaren Ausschnitt hochrechnen (bis 8x). */
    var zoomUpscale: Boolean
        get() = sp.getBoolean("zoom_upscale", true)
        set(v) = putBool("zoom_upscale", v)
    /** Downscaler: Render-Auflösung in Prozent der Bildschirmauflösung. */
    var renderScale: Int
        get() = sp.getInt("render_scale", 100)
        set(v) = sp.edit().putInt("render_scale", v).apply()
    /** Videos, die größer sind als ihre Anzeige, vorab auf Anzeigegröße verkleinern. */
    var downscaleToDisplay: Boolean
        get() = sp.getBoolean("downscale_display", true)
        set(v) = putBool("downscale_display", v)
    /** Ziel-Bildrate: -1 = System, 0 = Display-Maximum, sonst fps (frei wählbar). */
    var frameGenFps: Int
        get() = when {
            sp.contains("fg_fps_v") -> sp.getInt("fg_fps_v", 0)
            sp.contains("fg_fps") -> enumValue("fg_fps", FrameGenFps.MAX).fps
            highRefreshRate -> 0
            else -> -1
        }
        set(v) = sp.edit().putInt("fg_fps_v", v).apply()
    /** Parameter der eigenen Qualitätsstufe der Bewegungsschätzung. */
    var customMotion: MotionParams
        get() = MotionParams.custom(sp.getInt("cm_fine", 2), sp.getInt("cm_coarse", 5), sp.getInt("cm_radius", 5), sp.getBoolean("cm_bidi", false))
        set(v) = sp.edit().putInt("cm_fine", v.fineLod).putInt("cm_coarse", v.coarseLod).putInt("cm_radius", v.coarseRadius).putBoolean("cm_bidi", v.bidirectional).apply()
    var showStats: Boolean
        get() = sp.getBoolean("show_stats", false)
        set(v) = putBool("show_stats", v)
    /** Übertragungs-Einstellungen der Live-Spiegelung (gleiche Werte wie in FluxPlayer für Windows). */
    var streamSettings: com.hexotronic.fluxplayer.lan.StreamSettings
        get() = com.hexotronic.fluxplayer.lan.StreamSettings.parse(sp.getString("stream_settings", null))
        set(v) = sp.edit().putString("stream_settings", v.toJson().toString()).apply()

    // Wiedergabe
    var resumePlayback: Boolean
        get() = sp.getBoolean("resume", true)
        set(v) = putBool("resume", v)
    var backgroundPlayback: Boolean
        get() = sp.getBoolean("background", false)
        set(v) = putBool("background", v)
    var autoPip: Boolean
        get() = sp.getBoolean("auto_pip", true)
        set(v) = putBool("auto_pip", v)
    var seekStepSeconds: Int
        get() = sp.getInt("seek_step", 10)
        set(v) = sp.edit().putInt("seek_step", v).apply()
    var defaultAspect: AspectMode
        get() = enumValue("default_aspect", AspectMode.FIT)
        set(v) = putString("default_aspect", v.name)
    var renderPath: RenderPath
        get() = enumValue("render_path", RenderPath.AUTO)
        set(v) = putString("render_path", v.name)
    var decoder: DecoderPreference
        get() = enumValue("decoder", DecoderPreference.AUTO)
        set(v) = putString("decoder", v.name)
    var orientation: OrientationMode
        get() = enumValue("orientation", OrientationMode.AUTO)
        set(v) = putString("orientation", v.name)
    var closeAtEnd: Boolean
        get() = sp.getBoolean("close_at_end", false)
        set(v) = putBool("close_at_end", v)
    /** Countdown „Nächstes Video“ am Ende in Sekunden (0 = sofort weiter, ohne Countdown). */
    var nextCountdown: Int
        get() = sp.getInt("next_countdown", 10).coerceIn(0, 120)
        set(v) = putInt("next_countdown", v.coerceIn(0, 120))
    /** Tempo neuer Videos: true = letztes beibehalten, false = [defaultSpeed]. */
    var keepSpeed: Boolean
        get() = sp.getBoolean("keep_speed", false)
        set(v) = putBool("keep_speed", v)
    var defaultSpeed: Float
        get() = sp.getFloat("default_speed", 1f)
        set(v) = sp.edit().putFloat("default_speed", v).apply()
    var lastSpeed: Float
        get() = sp.getFloat("last_speed", 1f)
        set(v) = sp.edit().putFloat("last_speed", v).apply()
    /** Tempo beim langen Drücken (frei wählbar). */
    var longPressSpeedValue: Float
        get() = sp.getFloat("long_press_speed", 2f)
        set(v) = sp.edit().putFloat("long_press_speed", v).apply()
    /** Eigenes Seitenverhältnis (AspectMode.CUSTOM). */
    var customAspect: Float
        get() = sp.getFloat("custom_aspect", 2.39f)
        set(v) = sp.edit().putFloat("custom_aspect", v).apply()
    /** Steuerleiste ausblenden nach (ms). */
    var controlsHideMs: Int
        get() = sp.getInt("controls_hide_ms", 3500)
        set(v) = sp.edit().putInt("controls_hide_ms", v).apply()
    /** Abdunkelung hinter der Steuerleiste (0–100 %). */
    var controlsScrim: Int
        get() = sp.getInt("controls_scrim", 60)
        set(v) = sp.edit().putInt("controls_scrim", v).apply()

    // Gesten
    var gestureSeek: Boolean
        get() = sp.getBoolean("g_seek", true)
        set(v) = putBool("g_seek", v)
    var gestureBrightness: Boolean
        get() = sp.getBoolean("g_brightness", true)
        set(v) = putBool("g_brightness", v)
    var gestureVolume: Boolean
        get() = sp.getBoolean("g_volume", true)
        set(v) = putBool("g_volume", v)
    var gestureDoubleTap: Boolean
        get() = sp.getBoolean("g_double_tap", true)
        set(v) = putBool("g_double_tap", v)
    var gestureZoom: Boolean
        get() = sp.getBoolean("g_zoom", true)
        set(v) = putBool("g_zoom", v)
    /** Randschutz für Android-Gesten in dp (0 = aus). */
    var edgeGuardDp: Int
        get() = sp.getInt("edge_guard_dp", 40)
        set(v) = sp.edit().putInt("edge_guard_dp", v).apply()
    var longPressSpeed: Boolean
        get() = sp.getBoolean("g_long_press", true)
        set(v) = putBool("g_long_press", v)
    var volumeBoost: Boolean
        get() = sp.getBoolean("volume_boost", true)
        set(v) = putBool("volume_boost", v)
    /** Höchste Lautstärke beim Wischen (100 = kein Boost, bis 300 %). */
    var volumeBoostMax: Int
        get() = if (sp.contains("boost_max")) sp.getInt("boost_max", 200) else if (volumeBoost) 200 else 100
        set(v) = sp.edit().putInt("boost_max", v).apply()
    /** Sekunden beim Doppeltippen (frei wählbar; 0 = wie Sprungweite). */
    /** „Live spiegeln“ im Player: "player" = nur das Player-Bild, "screen" = ganzer Handy-Bildschirm. */
    var mirrorTarget: String
        get() = sp.getString("mirror_target", "player") ?: "player"
        set(v) = sp.edit().putString("mirror_target", v).apply()

    /** Beim Teilen des Handy-Bildschirms Steuerung erlauben (Standard an). */
    var shareAllowControl: Boolean
        get() = sp.getBoolean("share_allow_control", true)
        set(v) = sp.edit().putBoolean("share_allow_control", v).apply()

    var doubleTapSeconds: Int
        get() = sp.getInt("double_tap_s", 0)
        set(v) = sp.edit().putInt("double_tap_s", v).apply()

    // Untertitel
    var subtitleScale: Float
        get() = sp.getFloat("sub_scale", 1f)
        set(v) = sp.edit().putFloat("sub_scale", v).apply()
    var subtitleBackground: Boolean
        get() = sp.getBoolean("sub_bg", false)
        set(v) = putBool("sub_bg", v)
    var subtitleColor: String
        get() = sp.getString("sub_color", null) ?: "#ffffff"
        set(v) = putString("sub_color", v)
    /** Deckkraft des Hintergrunds hinter Untertiteln (0–100 %). */
    var subtitleBgOpacity: Int
        get() = if (sp.contains("sub_bg_op")) sp.getInt("sub_bg_op", 0) else if (subtitleBackground) 60 else 0
        set(v) = sp.edit().putInt("sub_bg_op", v).apply()
    /** Kontur: outline, shadow, none. */
    var subtitleEdge: String
        get() = sp.getString("sub_edge", null) ?: "outline"
        set(v) = putString("sub_edge", v)
    /** Abstand vom unteren Rand (0–40 % der Bildhöhe). */
    var subtitlePosition: Int
        get() = sp.getInt("sub_pos", 6)
        set(v) = sp.edit().putInt("sub_pos", v).apply()

    // Darstellung
    var themeBase: String
        get() = sp.getString("theme_base", null) ?: "dark"
        set(v) = putString("theme_base", v)
    var accentColor: String
        get() = sp.getString("accent", null) ?: com.hexotronic.fluxplayer.ui.theme.ThemeSpec.DEFAULT_ACCENT
        set(v) = putString("accent", v)
    /** Material You (Systemfarben, ab Android 12). */
    var dynamicColor: Boolean
        get() = sp.getBoolean("dynamic_color", false)
        set(v) = putBool("dynamic_color", v)
    var cornerRadius: Int
        get() = sp.getInt("corner_radius", 16)
        set(v) = sp.edit().putInt("corner_radius", v).apply()
    var textScale: Float
        get() = sp.getFloat("text_scale", 1f)
        set(v) = sp.edit().putFloat("text_scale", v).apply()

    // Netzwerk
    var userAgent: String
        get() = sp.getString("user_agent", null)?.takeIf { it.isNotBlank() } ?: DEFAULT_USER_AGENT
        set(v) = putString("user_agent", v)
    var largeBuffer: Boolean
        get() = sp.getBoolean("large_buffer", false)
        set(v) = putBool("large_buffer", v)

    // Bibliothek
    var sortOrder: SortOrder
        get() = enumValue("sort", SortOrder.NAME)
        set(v) = putString("sort", v.name)
    var sortDescending: Boolean
        get() = sp.getBoolean("sort_desc", false)
        set(v) = putBool("sort_desc", v)

    // Equalizer
    /** Nachtmodus: Dynamik begrenzen (laute Stellen leiser, Dialoge lauter). */
    var nightMode: Boolean
        get() = sp.getBoolean("night_mode", false)
        set(v) = putBool("night_mode", v)
    /** Lautstärke angleichen: leise und laute Videos auf ähnliche Lautstärke bringen (wie am PC). */
    var loudnessNormalize: Boolean
        get() = sp.getBoolean("loudness_normalize", false)
        set(v) = putBool("loudness_normalize", v)

    /** „Dialog verstärken“: off, light, strong */
    var dialogLevel: String
        get() = sp.getString("dialog_level", "off") ?: "off"
        set(v) = putString("dialog_level", v)

    /** Ton-Versatz in ms (positiv = Ton später), wenn kein Gerät erkannt wird bzw. für Geräte ohne eigenen Wert */
    var audioDelayMs: Int
        get() = sp.getInt("audio_delay_ms", 0)
        set(v) = putInt("audio_delay_ms", v)

    /** Ton-Versatz je Ausgabegerät (Name -> ms), z. B. Bluetooth-Kopfhörer */
    var audioDelays: Map<String, Int>
        get() = try {
            val o = org.json.JSONObject(sp.getString("audio_delays", null) ?: "{}")
            val m = LinkedHashMap<String, Int>()
            o.keys().forEach { m[it] = o.optInt(it) }
            m
        } catch (_: Exception) {
            emptyMap()
        }
        set(v) = putString("audio_delays", org.json.JSONObject(v as Map<*, *>).toString())

    /** Formate, die Android nicht dekodieren kann (WMV/VC-1, DivX, RealVideo …), automatisch mit der VLC-Engine abspielen. */
    var vlcFallback: Boolean
        get() = sp.getBoolean("vlc_fallback", true)
        set(v) = putBool("vlc_fallback", v)

    /** Videos von Webseiten/Stream-Links nur starten, wenn ein VPN verbunden ist (Heimnetz, NAS, Dateien ausgenommen). */
    var vpnOnlyWeb: Boolean
        get() = sp.getBoolean("vpn_only_web", false)
        set(v) = putBool("vpn_only_web", v)
    /** Gemeinsam schauen: alle Gäste dürfen steuern */
    var partyAllControl: Boolean
        get() = sp.getBoolean("party_all_control", true)
        set(v) = putBool("party_all_control", v)
    /** Gemeinsam schauen: bei Puffern auf alle warten */
    var partyAutoWait: Boolean
        get() = sp.getBoolean("party_auto_wait", true)
        set(v) = putBool("party_auto_wait", v)
    /** Gemeinsam schauen: Chat im Bild */
    var partyOverlay: Boolean
        get() = sp.getBoolean("party_overlay", true)
        set(v) = putBool("party_overlay", v)

    /** VPN-Anzeige oben: "always", "on" (nur wenn verbunden), "off". */
    var vpnBadge: String
        get() = sp.getString("vpn_badge", "always").takeIf { it == "on" || it == "off" } ?: "always"
        set(v) = putString("vpn_badge", v)

    /** Untertitel, Tonspur und Untertitel-Versatz je Video merken. */
    var rememberPerFile: Boolean
        get() = sp.getBoolean("remember_per_file", true)
        set(v) = putBool("remember_per_file", v)

    /** Vorschaubild beim Spulen (lokale Videos). */
    var seekPreview: Boolean
        get() = sp.getBoolean("seek_preview", true)
        set(v) = putBool("seek_preview", v)

    /** Knopf „Intro überspringen“ bei passenden Kapiteln (Intro, Vorspann, Rückblick, Abspann). */
    var skipIntro: Boolean
        get() = sp.getBoolean("skip_intro", true)
        set(v) = putBool("skip_intro", v)

    /** Videos-Liste als Raster mit großen Vorschaubildern. */
    var videoGrid: Boolean
        get() = sp.getBoolean("video_grid", false)
        set(v) = putBool("video_grid", v)

    var eqEnabled: Boolean
        get() = sp.getBoolean("eq_enabled", false)
        set(v) = putBool("eq_enabled", v)
    var eqPreset: Int
        get() = sp.getInt("eq_preset", -1)
        set(v) = sp.edit().putInt("eq_preset", v).apply()
    var eqBands: List<Int>
        get() = sp.getString("eq_bands", null)?.split(',')?.mapNotNull { it.toIntOrNull() } ?: emptyList()
        set(v) = putString("eq_bands", v.joinToString(","))

    // Zuletzt genutzte Netzwerk-Adressen
    var urlHistory: List<String>
        get() {
            val raw = sp.getString("url_history", null) ?: return emptyList()
            return try {
                val arr = JSONArray(raw)
                List(arr.length()) { arr.getString(it) }
            } catch (_: Exception) {
                emptyList()
            }
        }
        set(v) = putString("url_history", JSONArray(v.take(50)).toString())

    /** Medienserver im Heimnetz: zuletzt gefundene und von Hand hinzugefügte (manual = true) */
    var dlnaServers: List<Pair<com.hexotronic.fluxplayer.lan.Dlna.Server, Boolean>>
        get() {
            val raw = sp.getString("dlna_servers", null) ?: return emptyList()
            return try {
                val arr = JSONArray(raw)
                List(arr.length()) { arr.getJSONObject(it) }.mapNotNull { o ->
                    com.hexotronic.fluxplayer.lan.Dlna.Server.fromJson(o)?.let { it to o.optBoolean("manual") }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
        set(v) = putString("dlna_servers", JSONArray(v.take(30).map { (s, m) -> s.toJson(m) }).toString())

    fun addUrlToHistory(url: String) {
        urlHistory = listOf(url) + urlHistory.filter { it != url }
    }

    private inline fun <reified T : Enum<T>> enumValue(key: String, default: T): T {
        val name = sp.getString(key, null) ?: return default
        return try {
            enumValueOf<T>(name)
        } catch (_: IllegalArgumentException) {
            default
        }
    }

    private fun putString(key: String, value: String) = sp.edit().putString(key, value).apply()
    private fun putBool(key: String, value: Boolean) = sp.edit().putBoolean(key, value).apply()
    private fun putInt(key: String, value: Int) = sp.edit().putInt(key, value).apply()

    companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
