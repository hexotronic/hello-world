package com.hexotronic.fluxplayer.data

/**
 * Herunterladbare Upscaler (mpv-User-Shader) von den Projektseiten.
 * Alle Einträge wurden mit dem eingebauten Shader-Interpreter getestet (GPU-Harness, PSNR gegen Original).
 * [cost] = Rechenaufwand relativ zum eingebauten „KI S“ (gemessen, 854×480 → 2×).
 */
data class CatalogEntry(
    val id: String,
    val name: String,
    val group: CatalogGroup,
    val description: String,
    val cost: Float,
    val sizeKb: Int,
    val project: String,
    val license: String,
    val url: String,
    val fileName: String
) {
    val speedLabel: String
        get() = when {
            cost <= 1.3f -> "sehr schnell"
            cost <= 3.5f -> "schnell"
            cost <= 8f -> "mittel"
            cost <= 16f -> "langsam"
            else -> "sehr langsam"
        }

    val costLabel: String
        get() = if (cost < 10f) String.format(java.util.Locale.GERMANY, "%.1f×", cost) else "${Math.round(cost)}×"
}

enum class CatalogGroup(val title: String, val hint: String) {
    REAL("Realfilm & allgemein", "Kantenschärfer ohne Malerei-Look – für Filme, Serien, Handyvideos"),
    ANIME("Anime & Zeichentrick", "Klare Linien, flache Flächen, Text"),
    STILL("Sehr schwer – für Pause & Schnappschüsse", "Auf dem Handy meist zu langsam für flüssige Wiedergabe")
}

data class CatalogSite(val name: String, val url: String, val description: String)

object UpscalerCatalog {

    private const val A4K = "https://raw.githubusercontent.com/bloc97/Anime4K/master/glsl/"
    private const val PRE = "https://raw.githubusercontent.com/bjin/mpv-prescalers/master/"
    private const val FSRCNNX = "https://github.com/igv/FSRCNN-TensorFlow/releases/download/1.1/"
    /** Letzter Stand mit normalen Fragment-Shadern (neuere ArtCNN-Versionen sind Compute-Shader). */
    private const val ARTCNN = "https://raw.githubusercontent.com/Artoriuz/ArtCNN/6304600fc27f388c1147740dda8704c85db9ca89/GLSL/"

    val ENTRIES: List<CatalogEntry> = listOf(
        CatalogEntry(
            "ravu-lite-ar-r4", "RAVU-Lite AR (r4)", CatalogGroup.REAL,
            "Lernender Kanten-Prescaler mit Anti-Ringing. Getestet: harte Kanten 35,7 dB statt 29,1 dB (bikubisch), Foto +0,3 dB.",
            1.2f, 237, "mpv-prescalers (bjin)", "LGPL-3.0", PRE + "ravu-lite-ar-r4.hook", "ravu-lite-ar-r4.glsl"
        ),
        CatalogEntry(
            "ravu-lite-r3", "RAVU-Lite (r3)", CatalogGroup.REAL,
            "Schnellster Upscaler im Katalog, schneller als KI S. Getestet: Kanten 33,3 dB, Foto +0,2 dB.",
            0.7f, 123, "mpv-prescalers (bjin)", "LGPL-3.0", PRE + "ravu-lite-r3.hook", "ravu-lite-r3.glsl"
        ),
        CatalogEntry(
            "ravu-zoom-ar-r3", "RAVU-Zoom AR (r3)", CatalogGroup.REAL,
            "Rechnet in einem Schritt auf jede Zielgröße (nicht nur 2×) – gut für krumme Faktoren und den Zoom. Kanten 34,9 dB.",
            2.6f, 5110, "mpv-prescalers (bjin)", "LGPL-3.0", PRE + "ravu-zoom-ar-r3.hook", "ravu-zoom-ar-r3.glsl"
        ),
        CatalogEntry(
            "nnedi3-nns32", "NNEDI3 (32 Neuronen)", CatalogGroup.REAL,
            "Klassischer neuronaler Kanten-Interpolator (bekannt aus AviSynth/mpv). Sehr ruhig, kaum Artefakte.",
            2.7f, 60, "mpv-prescalers (bjin)", "LGPL-3.0", PRE + "nnedi3-nns32-win8x4.hook", "nnedi3-nns32-win8x4.glsl"
        ),
        CatalogEntry(
            "nnedi3-nns64", "NNEDI3 (64 Neuronen, 8×6)", CatalogGroup.REAL,
            "Größeres NNEDI3-Netz, etwas sauberere Diagonalen.",
            5f, 166, "mpv-prescalers (bjin)", "LGPL-3.0", PRE + "nnedi3-nns64-win8x6.hook", "nnedi3-nns64-win8x6.glsl"
        ),
        CatalogEntry(
            "fsrcnnx-8", "FSRCNNX 8", CatalogGroup.REAL,
            "Neuronales Super-Resolution-Netz für Realfilm. Getestet: Kanten 34,3 dB.",
            3.3f, 70, "FSRCNN-TensorFlow (igv)", "GPL-3.0", FSRCNNX + "FSRCNNX_x2_8-0-4-1.glsl", "FSRCNNX_x2_8-0-4-1.glsl"
        ),
        CatalogEntry(
            "fsrcnnx-16", "FSRCNNX 16", CatalogGroup.REAL,
            "Größere FSRCNNX-Variante. Getestet: Kanten 35,5 dB, feine Texturen wie bikubisch.",
            10f, 241, "FSRCNN-TensorFlow (igv)", "GPL-3.0", FSRCNNX + "FSRCNNX_x2_16-0-4-1.glsl", "FSRCNNX_x2_16-0-4-1.glsl"
        ),
        CatalogEntry(
            "artcnn-c4f8", "ArtCNN C4F8", CatalogGroup.ANIME,
            "Kleines ArtCNN-Netz: saubere Linien, kaum Artefakte. Getestet: Anime-Kanten 40,3 dB.",
            3.9f, 58, "ArtCNN (Artoriuz)", "MIT", ARTCNN + "ArtCNN_C4F8.glsl", "ArtCNN_C4F8.glsl"
        ),
        CatalogEntry(
            "artcnn-c4f16", "ArtCNN C4F16", CatalogGroup.ANIME,
            "Sehr originalgetreu, auch bei Fotos natürlich. Getestet: Anime-Kanten 43,7 dB (KI VL 42,5, Anime4K UL 43,6). " +
                "Am PC nimmt die Automatik es bei Anime, wenn die Grafikkarte es schafft.",
            13f, 205, "ArtCNN (Artoriuz)", "MIT", ARTCNN + "ArtCNN_C4F16.glsl", "ArtCNN_C4F16.glsl"
        ),
        CatalogEntry(
            "artcnn-c4f16-ds", "ArtCNN C4F16 Entrauschen+Schärfen", CatalogGroup.ANIME,
            "Wie C4F16, entfernt zusätzlich Rauschen und Blockartefakte und schärft deutlich – für Streams und alte Aufnahmen.",
            13f, 205, "ArtCNN (Artoriuz)", "MIT", ARTCNN + "ArtCNN_C4F16_DS.glsl", "ArtCNN_C4F16_DS.glsl"
        ),
        CatalogEntry(
            "artcnn-c4f32", "ArtCNN C4F32", CatalogGroup.ANIME,
            "Bestes Netz im Katalog. Getestet: Anime-Kanten 45,1 dB. Für starke PCs (z. B. RTX 2070 Super bei 720p-Quellen in Echtzeit).",
            46f, 778, "ArtCNN (Artoriuz)", "MIT", ARTCNN + "ArtCNN_C4F32.glsl", "ArtCNN_C4F32.glsl"
        ),
        CatalogEntry(
            "a4k-den-s", "Anime4K Entrauschen S", CatalogGroup.ANIME,
            "Hochrechnen + Rauschen/Blockartefakte entfernen, so schnell wie KI S – ideal für Streams mit wenig Bitrate.",
            1f, 18, "Anime4K (bloc97)", "MIT", A4K + "Upscale%2BDenoise/Anime4K_Upscale_Denoise_CNN_x2_S.glsl", "Anime4K_Upscale_Denoise_CNN_x2_S.glsl"
        ),
        CatalogEntry(
            "a4k-den-l", "Anime4K Entrauschen L", CatalogGroup.ANIME,
            "Größeres Entrausch-Netz. Getestet: Kanten 37,1 dB.",
            3.9f, 72, "Anime4K (bloc97)", "MIT", A4K + "Upscale%2BDenoise/Anime4K_Upscale_Denoise_CNN_x2_L.glsl", "Anime4K_Upscale_Denoise_CNN_x2_L.glsl"
        ),
        CatalogEntry(
            "a4k-den-vl", "Anime4K Entrauschen VL", CatalogGroup.ANIME,
            "Sehr großes Entrausch-Netz. Getestet: Kanten 39,0 dB.",
            7f, 143, "Anime4K (bloc97)", "MIT", A4K + "Upscale%2BDenoise/Anime4K_Upscale_Denoise_CNN_x2_VL.glsl", "Anime4K_Upscale_Denoise_CNN_x2_VL.glsl"
        ),
        CatalogEntry(
            "a4k-cnn-ul", "Anime4K CNN UL", CatalogGroup.ANIME,
            "Größtes Anime4K-CNN – schärfste Linien. Getestet: Kanten 40,8 dB (KI VL: 39), Foto +0,4 dB.",
            15f, 283, "Anime4K (bloc97)", "MIT", A4K + "Upscale/Anime4K_Upscale_CNN_x2_UL.glsl", "Anime4K_Upscale_CNN_x2_UL.glsl"
        ),
        CatalogEntry(
            "a4k-den-ul", "Anime4K Entrauschen UL", CatalogGroup.ANIME,
            "Größtes Entrausch-Netz. Getestet: Kanten 39,9 dB.",
            14f, 283, "Anime4K (bloc97)", "MIT", A4K + "Upscale%2BDenoise/Anime4K_Upscale_Denoise_CNN_x2_UL.glsl", "Anime4K_Upscale_Denoise_CNN_x2_UL.glsl"
        ),
        CatalogEntry(
            "a4k-gan-x2-s", "Anime4K GAN 2× S", CatalogGroup.ANIME,
            "GAN-Netz: erfindet feine Linien-Details dazu (wirkt schärfer, ist aber weniger originalgetreu).",
            5f, 74, "Anime4K (bloc97)", "MIT", A4K + "Upscale/Anime4K_Upscale_GAN_x2_S.glsl", "Anime4K_Upscale_GAN_x2_S.glsl"
        ),
        CatalogEntry(
            "a4k-gan-x2-m", "Anime4K GAN 2× M", CatalogGroup.ANIME,
            "Größeres GAN-Netz, mehr erfundene Details.",
            8.6f, 143, "Anime4K (bloc97)", "MIT", A4K + "Upscale/Anime4K_Upscale_GAN_x2_M.glsl", "Anime4K_Upscale_GAN_x2_M.glsl"
        ),
        CatalogEntry(
            "a4k-gan-x3-l", "Anime4K GAN 3× L", CatalogGroup.STILL,
            "Rechnet in einem Schritt 3× hoch.",
            22f, 233, "Anime4K (bloc97)", "MIT", A4K + "Upscale/Anime4K_Upscale_GAN_x3_L.glsl", "Anime4K_Upscale_GAN_x3_L.glsl"
        ),
        CatalogEntry(
            "a4k-gan-x3-vl", "Anime4K GAN 3× VL", CatalogGroup.STILL,
            "Großes 3×-GAN.",
            43f, 416, "Anime4K (bloc97)", "MIT", A4K + "Upscale/Anime4K_Upscale_GAN_x3_VL.glsl", "Anime4K_Upscale_GAN_x3_VL.glsl"
        ),
        CatalogEntry(
            "a4k-gan-x4-ul", "Anime4K GAN 4× UL", CatalogGroup.STILL,
            "Rechnet in einem Schritt 4× hoch.",
            71f, 684, "Anime4K (bloc97)", "MIT", A4K + "Upscale/Anime4K_Upscale_GAN_x4_UL.glsl", "Anime4K_Upscale_GAN_x4_UL.glsl"
        ),
        CatalogEntry(
            "a4k-gan-x4-uul", "Anime4K GAN 4× UUL", CatalogGroup.STILL,
            "Das größte Anime4K-Netz (84 Durchgänge). Getestet: Kanten 40,6 dB.",
            165f, 1066, "Anime4K (bloc97)", "MIT", A4K + "Upscale/Anime4K_Upscale_GAN_x4_UUL.glsl", "Anime4K_Upscale_GAN_x4_UUL.glsl"
        )
    )

    /** Projektseiten zum Stöbern; Shader-Links von dort lassen sich unten einfügen oder an FluxPlayer „teilen“. */
    val SITES: List<CatalogSite> = listOf(
        CatalogSite("Anime4K", "https://github.com/bloc97/Anime4K/tree/master/glsl", "Anime-Upscaler (MIT)"),
        CatalogSite("mpv-prescalers", "https://github.com/bjin/mpv-prescalers", "RAVU und NNEDI3"),
        CatalogSite("FSRCNNX", "https://github.com/igv/FSRCNN-TensorFlow/releases", "Realfilm-Netze"),
        CatalogSite("ArtCNN", "https://github.com/Artoriuz/ArtCNN", "Anime-Netze (MIT; im Katalog die Fragment-Versionen)"),
        CatalogSite("mpv User-Shader-Liste", "https://github.com/mpv-player/mpv/wiki/User-Scripts#user-shaders", "Weitere Shader (nicht alle laufen auf Android)")
    )

    /**
     * Realfilm-Modelle, die die Automatik bei Filmen & Spielen statt Anime4K nimmt, sobald eines geladen ist
     * (Reihenfolge = Vorrang; RAVU-Lite AR wirkt auf echten Bildern am natürlichsten).
     */
    val AUTO_REAL: List<String> = listOf("ravu-lite-ar-r4", "ravu-lite-r3", "fsrcnnx-8")

    /**
     * Am PC: schwere Anime-Netze über KI VL hinaus, die die Automatik nimmt, wenn sie geladen sind und die Grafikkarte
     * sie im Zeitbudget schafft (aufsteigend nach Aufwand).
     */
    val AUTO_ANIME_PLUS: List<String> = listOf("artcnn-c4f16", "artcnn-c4f32")

    /** Erstes geladenes Realfilm-Modell für die Automatik (Dateiname) oder null. */
    fun autoRealFile(installed: Collection<String>): String? =
        AUTO_REAL.mapNotNull { byId(it) }.firstOrNull { it.fileName in installed }?.fileName

    fun byId(id: String): CatalogEntry? = ENTRIES.firstOrNull { it.id == id }

    fun byFileName(fileName: String): CatalogEntry? = ENTRIES.firstOrNull { it.fileName == fileName }

    /** Anzeigename einer Upscaler-Datei (Katalogname, sonst Dateiname). */
    fun displayName(fileName: String): String = byFileName(fileName)?.name ?: fileName
}
