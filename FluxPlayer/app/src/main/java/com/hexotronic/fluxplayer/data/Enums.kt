package com.hexotronic.fluxplayer.data

/** Art der Frame-Generierung (Zwischenbildberechnung). */
enum class FrameGenMode(val label: String, val description: String) {
    OFF("Aus", "Originale Bildrate des Videos"),
    BLEND("Überblenden", "Zwischenbilder durch weiches Überblenden – sehr sparsam"),
    MOTION("Bewegungsinterpolation", "Bewegungskompensierte Zwischenbilder (optischer Fluss auf der GPU)"),
    MOTION_PRO(
        "Bewegung Pro",
        "Wie Bewegungsinterpolation, plus Kanten-Verfeinerung mit Farbvergleich und präzisem Warping – " +
            "sauberere Objektkonturen (gemessen +0,6 bis +3 dB), etwas mehr GPU-Last"
    );

    val usesMotion: Boolean get() = this == MOTION || this == MOTION_PRO
}

/**
 * Qualitätsstufe der Bewegungsschätzung.
 * [fineLod] = Mipmap-Stufe des feinsten Bewegungsfelds (3 = 1/8 Auflösung, 1 = 1/2),
 * [coarseLod] = Stufe der groben Vollsuche, dazwischen wird auf jeder Stufe verfeinert,
 * [coarseRadius] = Suchradius der groben Stufe, [fineRadius] = Suchradius je Kandidat der Verfeinerung,
 * [bidirectional] = zusätzlich Rückwärtsfluss + Verdeckungserkennung.
 */
enum class FrameGenQuality(
    val label: String,
    val description: String,
    val fineLod: Int,
    val coarseLod: Int,
    val coarseRadius: Int,
    val fineRadius: Int,
    val bidirectional: Boolean
) {
    PERFORMANCE("Leistung", "Schnell, für ältere Geräte", 4, 6, 4, 1, false),
    BALANCED("Ausgewogen", "Empfohlen für normale Wiedergabe", 3, 5, 5, 1, false),
    QUALITY("Qualität", "Feineres Bewegungsfeld, braucht eine starke GPU", 2, 5, 5, 1, false),
    ULTRA(
        "Ultra (Zeitlupe)",
        "Halbe Auflösung, 4 Pyramidenstufen, bidirektional mit Verdeckungserkennung – sehr GPU-intensiv, ideal für Zeitlupe",
        1, 5, 5, 1, true
    ),
    CUSTOM("Eigene Einstellung", "Feinheit, Suchreichweite und Rückwärtsfluss selbst festlegen", 2, 5, 5, 1, false);

    val params: MotionParams get() = MotionParams(label, fineLod, coarseLod, coarseRadius, fineRadius, bidirectional)
}

/** Parameter der Bewegungsschätzung (feste Stufen und „Eigene Einstellung“). */
data class MotionParams(
    val label: String,
    val fineLod: Int,
    val coarseLod: Int,
    val coarseRadius: Int,
    val fineRadius: Int,
    val bidirectional: Boolean
) {
    companion object {
        /** Eigene Stufe, auf sinnvolle Grenzen gebracht (feinste Stufe 1/2 bis 1/16, Suchradius 3–8). */
        fun custom(fineLod: Int, coarseLod: Int, coarseRadius: Int, bidirectional: Boolean): MotionParams {
            val f = fineLod.coerceIn(1, 4)
            return MotionParams("Eigene", f, coarseLod.coerceIn(f + 1, 7), coarseRadius.coerceIn(3, 8), 1, bidirectional)
        }
    }
}

/** Ziel-Bildrate der Frame-Generierung (Ausgabe-fps). */
enum class FrameGenFps(val label: String, val fps: Int) {
    SYSTEM("System (Display nicht umschalten)", -1),
    MAX("Display-Maximum", 0),
    F30("30 fps", 30),
    F48("48 fps", 48),
    F60("60 fps", 60),
    F90("90 fps", 90),
    F120("120 fps", 120),
    F144("144 fps", 144)
}

/** Upscaler: wird einmal pro Videobild angewendet (nicht pro Display-Refresh). */
enum class UpscalerMode(val label: String, val description: String, val asset: String? = null) {
    OFF("Aus", "Keine Hochskalierung – Bild wird nur von der GPU gefiltert"),
    BICUBIC("Bikubisch", "Catmull-Rom, schnell und schärfer als bilinear – gut für Filme, Spiele und feine Texturen"),
    EDGE("Kantenadaptiv", "Bikubisch plus Treppenglättung beim Vergrößern, sehr schnell – Standard für Filme und Spiele"),
    AI_S("KI S (Anime4K)", "Neuronales Netz für Anime/Zeichentrick, klein – läuft auf fast allen Geräten flüssig", "upscalers/Anime4K_Upscale_CNN_x2_S.glsl"),
    AI_M("KI M (Anime4K)", "Für Anime/Zeichentrick, mittel – deutlich schärfere Linien (bei Filmen/Spielen kein Gewinn)", "upscalers/Anime4K_Upscale_CNN_x2_M.glsl"),
    AI_L("KI L (Anime4K)", "Für Anime/Zeichentrick, groß – sehr gute Linien, für starke GPUs", "upscalers/Anime4K_Upscale_CNN_x2_L.glsl"),
    AI_VL("KI VL (Anime4K)", "Für Anime/Zeichentrick, größtes Netz – beste Linien, sehr GPU-intensiv", "upscalers/Anime4K_Upscale_CNN_x2_VL.glsl"),
    AI_M_DENOISE("KI M + Entrauschen", "Wie KI M, entfernt zusätzlich Rauschen und Kompressionsartefakte (Streams, alte Videos)", "upscalers/Anime4K_Upscale_Denoise_CNN_x2_M.glsl"),
    CUSTOM("Eigener Upscaler", "Selbst geladene mpv-Shader-Datei (.glsl)"),
    /** Nur Automatik: geladenes Realfilm-Modell aus dem Katalog (RAVU-Lite AR …) für Filme & Spiele. */
    REAL("Realfilm-KI", "Heruntergeladenes Realfilm-Modell (RAVU/FSRCNNX) – wählt die Automatik bei Filmen & Spielen");

    val isAi: Boolean get() = asset != null || this == CUSTOM || this == REAL
    /** In der manuellen Modellauswahl anbieten? */
    val manual: Boolean get() = this != OFF && this != CUSTOM && this != REAL
}

/** Wie stark hochgerechnet wird (bezogen auf die Videoauflösung). */
enum class UpscaleFactor(val label: String, val factor: Float) {
    AUTO("Automatisch (Displayauflösung)", 0f),
    X1_5("1,5×", 1.5f),
    X2("2×", 2f),
    X3("3×", 3f),
    X4("4×", 4f)
}

/** Seitenverhältnis / Skalierungsmodus. */
enum class AspectMode(val label: String, val ratio: Float?) {
    FIT("Einpassen", null),
    FILL("Füllen (Zuschneiden)", null),
    STRETCH("Strecken", null),
    ORIGINAL("Original (1:1 Pixel)", null),
    R16_9("16:9", 16f / 9f),
    R4_3("4:3", 4f / 3f),
    R21_9("21:9", 21f / 9f),
    R185("1.85:1", 1.85f),
    R235("2.35:1", 2.35f),
    R1_1("1:1", 1f),
    CUSTOM("Eigenes", null)
}

enum class DecoderPreference(val label: String, val description: String) {
    AUTO("Automatisch", "Hardware bevorzugt, FFmpeg als Rückfall"),
    HARDWARE("Hardware", "Nur Hardware-Decoder des Geräts (MediaCodec)"),
    SOFTWARE("Software (FFmpeg)", "FFmpeg-Decoder – maximale Formatunterstützung")
}

/** Wie das Video auf den Bildschirm kommt. */
enum class RenderPath(val label: String, val description: String) {
    AUTO("Automatisch", "Volle Aufbereitung; auf schwachen Grafikchips (z. B. Mali-G52) mit der sparsamsten Qualitätsstufe"),
    FULL("Volle Aufbereitung", "Frame-Generierung, Upscaler und Deinterlacer immer verfügbar"),
    DIRECT("Direktanzeige", "Video ohne Zwischenpuffer direkt auf den Bildschirm – keine Zwischenbilder/Upscaler, sparsam")
}

enum class OrientationMode(val label: String) {
    AUTO("Automatisch (nach Video)"),
    SENSOR("Sensor (frei drehen)"),
    LANDSCAPE("Querformat"),
    PORTRAIT("Hochformat")
}

enum class SortOrder(val label: String) {
    NAME("Name"),
    DATE("Datum"),
    SIZE("Größe"),
    DURATION("Länge")
}
