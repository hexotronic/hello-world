package com.hexotronic.fluxplayer.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hexotronic.fluxplayer.BuildConfig
import com.hexotronic.fluxplayer.data.AspectMode
import com.hexotronic.fluxplayer.data.DecoderPreference
import com.hexotronic.fluxplayer.data.FrameGenFps
import com.hexotronic.fluxplayer.data.FrameGenMode
import com.hexotronic.fluxplayer.data.FrameGenQuality
import com.hexotronic.fluxplayer.data.OrientationMode
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.data.UpscaleFactor
import com.hexotronic.fluxplayer.data.UpscalerMode
import com.hexotronic.fluxplayer.ui.theme.Accent
import com.hexotronic.fluxplayer.data.UpscalerCatalog
import com.hexotronic.fluxplayer.net.UpscalerDownloader
import com.hexotronic.fluxplayer.ui.player.CATALOG_URL_KEY
import com.hexotronic.fluxplayer.ui.player.DialogFrame
import com.hexotronic.fluxplayer.ui.player.UpscalerCatalogContent
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val p = remember { Prefs(context) }

    var fgMode by remember { mutableStateOf(p.frameGenMode) }
    var fgQuality by remember { mutableStateOf(p.frameGenQuality) }
    var fgFps by remember { mutableStateOf(p.frameGenFps) }
    var stats by remember { mutableStateOf(p.showStats) }
    var slowBoost by remember { mutableStateOf(p.slowMoBoost) }
    var upscaler by remember { mutableStateOf(p.upscaler) }
    var sharp by remember { mutableStateOf(p.sharpness) }
    var factor by remember { mutableStateOf(p.upscaleFactor) }
    var upOn by remember { mutableStateOf(p.upscalerEnabled) }
    var upAuto by remember { mutableStateOf(p.upscalerAuto) }
    var zoomUp by remember { mutableStateOf(p.zoomUpscale) }
    var renderScale by remember { mutableStateOf(p.renderScale) }
    var downDisplay by remember { mutableStateOf(p.downscaleToDisplay) }
    var resume by remember { mutableStateOf(p.resumePlayback) }
    var background by remember { mutableStateOf(p.backgroundPlayback) }
    var autoPip by remember { mutableStateOf(p.autoPip) }
    var closeAtEnd by remember { mutableStateOf(p.closeAtEnd) }
    var seekStep by remember { mutableStateOf(p.seekStepSeconds) }
    var aspect by remember { mutableStateOf(p.defaultAspect) }
    var decoder by remember { mutableStateOf(p.decoder) }
    var orientation by remember { mutableStateOf(p.orientation) }
    var gSeek by remember { mutableStateOf(p.gestureSeek) }
    var gBright by remember { mutableStateOf(p.gestureBrightness) }
    var gVol by remember { mutableStateOf(p.gestureVolume) }
    var gDouble by remember { mutableStateOf(p.gestureDoubleTap) }
    var gZoom by remember { mutableStateOf(p.gestureZoom) }
    var gLong by remember { mutableStateOf(p.longPressSpeed) }
    var edge by remember { mutableStateOf(p.edgeGuardDp) }
    var boost by remember { mutableStateOf(p.volumeBoost) }
    var subScale by remember { mutableStateOf(p.subtitleScale) }
    var subBg by remember { mutableStateOf(p.subtitleBackground) }
    var bigBuffer by remember { mutableStateOf(p.largeBuffer) }
    var ua by remember { mutableStateOf(p.userAgent) }
    // Upscaler-Katalog
    val scope = rememberCoroutineScope()
    val upDir = remember { java.io.File(context.filesDir, "upscalers") }
    fun installedNow() = upDir.listFiles { f -> f.name.endsWith(".glsl") && f.isFile }?.map { it.name }?.sorted() ?: emptyList()
    var installed by remember { mutableStateOf(installedNow()) }
    var activeCustom by remember { mutableStateOf(p.customUpscaler) }
    var catalogOpen by remember { mutableStateOf(false) }
    var catalogProgress by remember { mutableStateOf<Map<String, Float>>(emptyMap()) }
    var catalogMessage by remember { mutableStateOf<String?>(null) }
    fun useCustom(file: String) {
        p.customUpscaler = file
        p.upscaler = UpscalerMode.CUSTOM
        p.upscalerAuto = false
        p.upscalerEnabled = true
        activeCustom = file
        upscaler = UpscalerMode.CUSTOM
        upAuto = false
        upOn = true
    }
    fun download(key: String, url: String, fileName: String?) {
        if (key in catalogProgress) return
        catalogProgress = catalogProgress + (key to -1f)
        catalogMessage = null
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                UpscalerDownloader.download(url, upDir, fileName) { pr ->
                    scope.launch { if (key in catalogProgress) catalogProgress = catalogProgress + (key to pr) }
                }
            }
            catalogProgress = catalogProgress - key
            val f = r.fileName
            if (f != null) {
                installed = installedNow()
                useCustom(f)
                catalogMessage = "✓ ${UpscalerCatalog.displayName(f)} geladen und aktiv"
            } else {
                catalogMessage = r.error
            }
        }
    }

    if (catalogOpen) {
        DialogFrame("Upscaler herunterladen", { catalogOpen = false }) {
            UpscalerCatalogContent(
                installed = installed,
                active = activeCustom?.takeIf { upOn && !upAuto && upscaler == UpscalerMode.CUSTOM },
                progress = catalogProgress,
                message = catalogMessage,
                onDownload = { e -> download(e.id, e.url, e.fileName) },
                onUse = { e -> useCustom(e.fileName); catalogMessage = "✓ ${e.name} aktiv" },
                onDownloadUrl = { u -> download(CATALOG_URL_KEY, u, null) },
                onOpenSite = { u ->
                    try {
                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)))
                    } catch (_: Exception) {
                    }
                }
            )
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Section("Frame-Generierung")
        ChoiceSetting("Modus", fgMode, FrameGenMode.entries, { it.label }, { it.description }) {
            fgMode = it; p.frameGenMode = it
        }
        ChoiceSetting("Qualität", fgQuality, FrameGenQuality.entries, { it.label }, { it.description }) {
            fgQuality = it; p.frameGenQuality = it
        }
        SwitchSetting("Zeitlupen-Boost", "In Zeitlupe automatisch stärkere Bewegungsschätzung (bis „Ultra“)", slowBoost) {
            slowBoost = it; p.slowMoBoost = it
        }
        ChoiceSetting("Ziel-Bildrate", fgFps, FrameGenFps.entries, { it.label }, { null }) {
            fgFps = it; p.frameGenFps = it
        }
        SwitchSetting("Statistik einblenden", "fps-Anzeige und Anteil generierter Bilder", stats) {
            stats = it; p.showStats = it
        }

        Section("Upscaler")
        SwitchSetting("Upscaler", "Videos hochrechnen und schärfen", upOn) {
            upOn = it; p.upscalerEnabled = it
        }
        Column(
            Modifier.fillMaxWidth().clickable { catalogOpen = true }.padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Text("Upscaler herunterladen")
            Text(
                if (installed.isEmpty()) "RAVU, NNEDI3, FSRCNNX und weitere Anime4K-Netze von den Projektseiten"
                else "${installed.size} installiert" + (activeCustom?.takeIf { upscaler == UpscalerMode.CUSTOM && !upAuto }
                    ?.let { " · aktiv: " + UpscalerCatalog.displayName(it) } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = Accent
            )
        }
        if (upOn) {
            SwitchSetting(
                "Automatisch wählen",
                if (upAuto) "Misst die Rechenzeit auf deinem Gerät und nimmt das stärkste Modell, das flüssig läuft"
                else "Aus – Modell und Faktor selbst bestimmen",
                upAuto
            ) { upAuto = it; p.upscalerAuto = it }
            if (!upAuto) {
                ChoiceSetting("Modell", upscaler, UpscalerMode.entries.filter { it != UpscalerMode.OFF && it != UpscalerMode.CUSTOM }, { it.label }, { it.description }) {
                    upscaler = it; p.upscaler = it
                }
                ChoiceSetting("Hochrechnen auf", factor, UpscaleFactor.entries, { it.label }, { null }) {
                    factor = it; p.upscaleFactor = it
                }
            }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text("Schärfe: ${(sharp * 100).roundToInt()} %")
                Slider(value = sharp, onValueChange = {
                    sharp = (it * 20).roundToInt() / 20f
                    p.sharpness = sharp
                }, valueRange = 0f..1f)
            }
            SwitchSetting(
                "Zoom-Ausschnitt hochrechnen",
                "Beim Hineinzoomen nur den sichtbaren Teil bis 8× hochrechnen – schärfer und sparsamer",
                zoomUp
            ) { zoomUp = it; p.zoomUpscale = it }
        }

        Section("Downscaler")
        ChoiceSetting(
            "Render-Auflösung",
            renderScale,
            listOf(100, 85, 75, 66, 50),
            { "$it %" + if (it == 100) " (volle Auflösung)" else "" },
            { if (it == 100) null else "Frame-Generierung und Upscaler rechnen auf ca. ${it * it / 100} % der Pixel" }
        ) { renderScale = it; p.renderScale = it }
        SwitchSetting(
            "Auf Anzeigegröße verkleinern",
            "Videos, die größer sind als ihre Anzeige (Hochformat, Bild-in-Bild, 4K), vorab verkleinern",
            downDisplay
        ) { downDisplay = it; p.downscaleToDisplay = it }

        Section("Wiedergabe")
        SwitchSetting("Wiedergabe fortsetzen", "An der zuletzt gesehenen Stelle weitermachen", resume) {
            resume = it; p.resumePlayback = it
        }
        SwitchSetting("Hintergrundwiedergabe", "Ton läuft weiter, wenn die App verlassen wird", background) {
            background = it; p.backgroundPlayback = it
        }
        SwitchSetting("Automatisch Bild-in-Bild", "Beim Verlassen der App als kleines Fenster weiterspielen", autoPip) {
            autoPip = it; p.autoPip = it
        }
        SwitchSetting("Player am Ende schließen", null, closeAtEnd) {
            closeAtEnd = it; p.closeAtEnd = it
        }
        ChoiceSetting("Sprungweite", seekStep, listOf(5, 10, 15, 30, 60), { "$it Sekunden" }, { null }) {
            seekStep = it; p.seekStepSeconds = it
        }
        ChoiceSetting("Standard-Seitenverhältnis", aspect, AspectMode.entries, { it.label }, { null }) {
            aspect = it; p.defaultAspect = it
        }
        ChoiceSetting("Ausrichtung", orientation, OrientationMode.entries, { it.label }, { null }) {
            orientation = it; p.orientation = it
        }
        ChoiceSetting("Decoder", decoder, DecoderPreference.entries, { it.label }, { it.description }) {
            decoder = it; p.decoder = it
        }

        Section("Gesten")
        SwitchSetting("Wischen zum Spulen", "Horizontal wischen", gSeek) { gSeek = it; p.gestureSeek = it }
        ChoiceSetting(
            "Ränder für Android-Gesten freihalten",
            edge,
            listOf(0, 24, 40, 64),
            { if (it == 0) "Aus" else if (it == 24) "Schmal (24 dp)" else if (it == 40) "Normal (40 dp)" else "Breit (64 dp)" },
            { if (it == 0) "Wischen funktioniert bis zum Rand" else "Wischer, die am Rand beginnen, spulen nicht – für Zurück-Geste, Benachrichtigungen und Home" }
        ) { edge = it; p.edgeGuardDp = it }
        SwitchSetting("Helligkeit", "Links vertikal wischen", gBright) { gBright = it; p.gestureBrightness = it }
        SwitchSetting("Lautstärke", "Rechts vertikal wischen", gVol) { gVol = it; p.gestureVolume = it }
        SwitchSetting("Lautstärke-Boost bis 200 %", "Über das Maximum hinaus wischen", boost) { boost = it; p.volumeBoost = it }
        SwitchSetting("Doppeltippen zum Springen", "Links/rechts springen, Mitte Pause", gDouble) { gDouble = it; p.gestureDoubleTap = it }
        SwitchSetting("Pinch-Zoom", "Mit zwei Fingern zoomen und verschieben", gZoom) { gZoom = it; p.gestureZoom = it }
        SwitchSetting("Lang drücken = 2x", "Vorübergehend doppelte Geschwindigkeit", gLong) { gLong = it; p.longPressSpeed = it }

        Section("Untertitel")
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text("Schriftgröße: ${(subScale * 100).roundToInt()} %")
            Slider(value = subScale, onValueChange = {
                subScale = (it * 20).roundToInt() / 20f
                p.subtitleScale = subScale
            }, valueRange = 0.5f..2.5f)
        }
        SwitchSetting("Hintergrund hinter Untertiteln", null, subBg) { subBg = it; p.subtitleBackground = it }

        Section("Netzwerk")
        SwitchSetting("Großer Puffer", "Mehr vorladen bei instabilen Verbindungen (wirkt nach App-Neustart)", bigBuffer) {
            bigBuffer = it; p.largeBuffer = it
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            OutlinedTextField(
                value = ua,
                onValueChange = { ua = it; p.userAgent = it },
                label = { Text("User-Agent (wirkt nach App-Neustart)") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 3
            )
            TextButton(onClick = { ua = Prefs.DEFAULT_USER_AGENT; p.userAgent = "" }) { Text("Standard wiederherstellen") }
        }

        Section("Live-Spiegelung")
        Column(Modifier.fillMaxWidth().clickable { com.hexotronic.fluxplayer.StreamSettingsActivity.open(context) }.padding(horizontal = 16.dp, vertical = 10.dp)) {
            val st = p.streamSettings
            Text("Übertragung")
            Text(
                "${com.hexotronic.fluxplayer.lan.StreamSettings.PRESET_NAMES[st.preset]} · ${st.fps} fps · " +
                    (if (st.resolution == 0) "Original" else "${st.resolution}p") + " · Puffer " +
                    (if (st.bufferMode == "fixed") "${st.bufferMs} ms" else "${st.bufferMin}–${st.bufferMax} ms"),
                style = MaterialTheme.typography.bodySmall,
                color = Accent
            )
        }

        Section("Über")
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text("FluxPlayer ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Wiedergabe-Engine: AndroidX Media3 (ExoPlayer) mit FFmpeg-Erweiterung. " +
                    "Frame-Generierung: eigener OpenGL-ES-3-Renderer mit GPU-Bewegungsschätzung. " +
                    "Nur für den privaten Gebrauch.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = Accent,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp)
    )
}

@Composable
private fun SwitchSetting(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun <T> ChoiceSetting(
    title: String,
    value: T,
    options: List<T>,
    label: (T) -> String,
    description: (T) -> String?,
    onSelect: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title)
        Text(label(value), style = MaterialTheme.typography.bodySmall, color = Accent)
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    options.forEach { o ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onSelect(o); open = false }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = o == value, onClick = { onSelect(o); open = false })
                            Column {
                                Text(label(o))
                                description(o)?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Schließen") } }
        )
    }
}
