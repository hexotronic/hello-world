package com.hexotronic.fluxplayer

import com.hexotronic.fluxplayer.data.AspectMode
import com.hexotronic.fluxplayer.data.FrameGenMode
import com.hexotronic.fluxplayer.data.FrameGenQuality
import com.hexotronic.fluxplayer.data.UpscaleFactor
import com.hexotronic.fluxplayer.data.UpscalerCatalog
import com.hexotronic.fluxplayer.data.UpscalerMode
import com.hexotronic.fluxplayer.render.Shaders
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Exportiert Shader, Modi und Katalog für FluxPlayer für Windows (desktop/src/generated) –
 * so nutzen beide Versionen exakt dieselben GPU-Programme. Die Dateien sind eingecheckt;
 * dieser Test hält sie aktuell.
 */
class DesktopExportTest {

    private fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "") + "\""

    private fun obj(map: Map<String, String>) = map.entries.joinToString(",\n", "{\n", "\n}") { "  ${q(it.key)}: ${it.value}" }

    @Test
    fun exportForDesktop() {
        val desktop = listOf(File("../desktop"), File("desktop")).firstOrNull { File(it, "package.json").exists() } ?: return
        val out = File(desktop, "src/generated").apply { mkdirs() }

        val shaders = linkedMapOf(
            "vs" to q(Shaders.VS_ES3),
            "display" to q(Shaders.DISPLAY_FS),
            "upscale" to q(Shaders.UPSCALE_FS),
            "blit" to q(Shaders.BLIT_FS),
            "cut" to q(Shaders.CUT_FS),
            "conf" to q(Shaders.CONF_FS),
            "comb" to q(Shaders.COMB_FS),
            "deintState" to q(Shaders.DEINT_STATE_FS),
            "deint" to q(Shaders.DEINT_FS),
            "median" to q(Shaders.MEDIAN_FS),
            "boundary" to q(Shaders.boundaryFs(0.02f)),
            "fill" to q(Shaders.FILL_FS),
            "lumaIn" to q(Shaders.LUMA_IN_FS),
            "lumaCombine" to q(Shaders.LUMA_COMBINE_FS),
            "coarse" to obj(FrameGenQuality.entries.associate { it.name to q(Shaders.coarseFs(it.coarseRadius, 0.012f)) }),
            "refine" to obj(FrameGenQuality.entries.associate { it.name to q(Shaders.refineFs(it.fineRadius, 0.010f, 0.015f)) })
        )
        val modes = FrameGenMode.entries.joinToString(",") {
            "{\"id\":${q(it.name)},\"label\":${q(it.label)},\"description\":${q(it.description)},\"motion\":${it.usesMotion}}"
        }
        val qualities = FrameGenQuality.entries.joinToString(",") {
            "{\"id\":${q(it.name)},\"label\":${q(it.label)},\"description\":${q(it.description)},\"fineLod\":${it.fineLod}," +
                "\"coarseLod\":${it.coarseLod},\"bidirectional\":${it.bidirectional}}"
        }
        val upscalers = UpscalerMode.entries.joinToString(",") {
            "{\"id\":${q(it.name)},\"label\":${q(it.label)},\"description\":${q(it.description)},\"asset\":${it.asset?.let(::q) ?: "null"},\"ai\":${it.isAi}}"
        }
        val factors = UpscaleFactor.entries.joinToString(",") { "{\"id\":${q(it.name)},\"label\":${q(it.label)},\"factor\":${it.factor}}" }
        val aspects = AspectMode.entries.joinToString(",") { "{\"id\":${q(it.name)},\"label\":${q(it.label)},\"ratio\":${it.ratio ?: "null"}}" }
        val catalog = UpscalerCatalog.ENTRIES.joinToString(",") {
            "{\"id\":${q(it.id)},\"name\":${q(it.name)},\"group\":${q(it.group.name)},\"groupTitle\":${q(it.group.title)}," +
                "\"description\":${q(it.description)},\"cost\":${it.cost},\"sizeKb\":${it.sizeKb},\"project\":${q(it.project)}," +
                "\"license\":${q(it.license)},\"url\":${q(it.url)},\"fileName\":${q(it.fileName)},\"speed\":${q(it.speedLabel)},\"costLabel\":${q(it.costLabel)}}"
        }
        val sites = UpscalerCatalog.SITES.joinToString(",") { "{\"name\":${q(it.name)},\"url\":${q(it.url)},\"description\":${q(it.description)}}" }

        val header = "// Automatisch erzeugt von app/src/test/.../DesktopExportTest.kt – nicht von Hand ändern.\n"
        val umd = { name: String, body: String ->
            header + "(function (root) {\n  const data = " + body + ";\n" +
                "  if (typeof module !== 'undefined' && module.exports) module.exports = data; else root.$name = data;\n" +
                "})(typeof self !== 'undefined' ? self : this);\n"
        }
        File(out, "flux-shaders.js").writeText(umd("FLUX_SHADERS", obj(shaders)))
        File(out, "flux-data.js").writeText(
            umd(
                "FLUX_DATA",
                "{\"modes\":[$modes],\"qualities\":[$qualities],\"upscalers\":[$upscalers],\"factors\":[$factors]," +
                    "\"aspects\":[$aspects],\"catalog\":[$catalog],\"sites\":[$sites]," +
                    "\"autoReal\":[${UpscalerCatalog.AUTO_REAL.joinToString(",") { q(it) }}]," +
                    "\"autoAnimePlus\":[${UpscalerCatalog.AUTO_ANIME_PLUS.joinToString(",") { q(it) }}]}"
            )
        )
        val assets = File("src/main/assets")
        val models = UpscalerMode.entries.mapNotNull { it.asset }.associateWith { q(File(assets, it).readText()) }
        File(out, "flux-upscalers.js").writeText(umd("FLUX_UPSCALERS", obj(models)))
        File(out, "LICENSE-Anime4K.txt").writeText(File(assets, "upscalers/LICENSE-Anime4K.txt").readText())
        assertTrue(File(out, "flux-shaders.js").length() > 10_000)
    }
}
