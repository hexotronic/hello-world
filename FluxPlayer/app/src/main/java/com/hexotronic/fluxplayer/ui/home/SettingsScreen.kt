package com.hexotronic.fluxplayer.ui.home

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hexotronic.fluxplayer.BuildConfig
import com.hexotronic.fluxplayer.data.AspectMode
import com.hexotronic.fluxplayer.data.DecoderPreference
import com.hexotronic.fluxplayer.data.FrameGenFps
import com.hexotronic.fluxplayer.data.FrameGenMode
import com.hexotronic.fluxplayer.data.FrameGenQuality
import com.hexotronic.fluxplayer.data.OrientationMode
import com.hexotronic.fluxplayer.data.Prefs
import com.hexotronic.fluxplayer.data.UpscaleFactor
import com.hexotronic.fluxplayer.data.UpscalerCatalog
import com.hexotronic.fluxplayer.data.UpscalerMode
import com.hexotronic.fluxplayer.net.UpscalerDownloader
import com.hexotronic.fluxplayer.ui.common.CustomValueDialog
import com.hexotronic.fluxplayer.ui.common.ValueChips
import com.hexotronic.fluxplayer.ui.common.ValueSlider
import com.hexotronic.fluxplayer.ui.common.ValueSpec
import com.hexotronic.fluxplayer.ui.common.fmtValue
import com.hexotronic.fluxplayer.ui.player.CATALOG_URL_KEY
import com.hexotronic.fluxplayer.ui.player.CustomMotionEditor
import com.hexotronic.fluxplayer.ui.player.DialogFrame
import com.hexotronic.fluxplayer.ui.player.FPS_SPEC
import com.hexotronic.fluxplayer.ui.player.RENDER_SCALES
import com.hexotronic.fluxplayer.ui.player.UPSCALE_SPEC
import com.hexotronic.fluxplayer.ui.player.UpscalerCatalogContent
import com.hexotronic.fluxplayer.ui.player.ratioLabel
import com.hexotronic.fluxplayer.ui.theme.Accent
import com.hexotronic.fluxplayer.ui.theme.ThemeSpec
import com.hexotronic.fluxplayer.ui.theme.ThemeState
import com.hexotronic.fluxplayer.ui.theme.hexColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Bereiche der Einstellungen (Übersicht → Detailseite). */
private enum class Page(val title: String, val icon: ImageVector) {
    APPEARANCE("Darstellung", Icons.Rounded.Palette),
    FRAMEGEN("Frame-Generierung", Icons.Rounded.AutoAwesome),
    UPSCALER("Upscaler & Downscaler", Icons.Rounded.HighQuality),
    PLAYBACK("Wiedergabe", Icons.Rounded.PlayCircle),
    GESTURES("Gesten & Steuerung", Icons.Rounded.TouchApp),
    SUBTITLES("Untertitel", Icons.Rounded.Subtitles),
    NETWORK("Netzwerk & Live-Spiegelung", Icons.Rounded.Wifi),
    VPN("VPN", Icons.Rounded.GppGood),
    ABOUT("Über FluxPlayer", Icons.Rounded.Info)
}

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val p = remember { Prefs(context) }
    var page by remember { mutableStateOf<Page?>(null) }
    // Werte neu lesen, wenn eine Seite geöffnet/geschlossen wird (Zusammenfassungen aktuell halten)
    var version by remember { mutableStateOf(0) }
    BackHandler(enabled = page != null) { page = null; version++ }
    val current = page
    if (current == null) {
        SettingsOverview(p, version) { page = it }
    } else {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { page = null; version++ }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück") }
                Icon(current.icon, null, tint = Accent, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text(current.title, style = MaterialTheme.typography.titleLarge)
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 28.dp)) {
                when (current) {
                    Page.APPEARANCE -> AppearancePage(p)
                    Page.FRAMEGEN -> FrameGenPage(p)
                    Page.UPSCALER -> UpscalerPage(p)
                    Page.PLAYBACK -> PlaybackPage(p)
                    Page.GESTURES -> GesturesPage(p)
                    Page.SUBTITLES -> SubtitlesPage(p)
                    Page.NETWORK -> NetworkPage(p)
                    Page.VPN -> Column(Modifier.padding(top = 8.dp)) { VpnSettingsContent(p) }
                    Page.ABOUT -> AboutPage()
                }
            }
        }
    }
}

private fun summary(page: Page, p: Prefs): String = when (page) {
    Page.APPEARANCE -> (ThemeSpec.BASES[ThemeState.base]?.label ?: "Dunkel") + " · " +
        (ThemeSpec.ACCENTS.firstOrNull { it.second == ThemeState.accent }?.first ?: "Eigene Farbe") +
        (if (ThemeState.dynamic) " · Systemfarben" else "") + " · Text ${(ThemeState.textScale * 100).roundToInt()} %"
    Page.FRAMEGEN -> p.frameGenMode.label + " · " + p.frameGenQuality.label + " · " +
        p.frameGenFps.let { if (it < 0) "System-fps" else if (it == 0) "Display-Max." else "$it fps" }
    Page.UPSCALER -> (if (!p.upscalerEnabled) "Aus" else if (p.upscalerAuto) "Automatisch" else p.upscaler.label) +
        (if (p.upscalerEnabled && !p.upscalerAuto && p.upscaleFactor > 0) " · " + fmtValue(p.upscaleFactor.toDouble(), "×") else "") + " · Render ${p.renderScale} %"
    Page.PLAYBACK -> "Sprung ${p.seekStepSeconds} s · " + (if (p.keepSpeed) "Tempo merken" else "Start mit " + fmtValue(p.defaultSpeed.toDouble(), "×")) +
        if (p.resumePlayback) " · fortsetzen" else ""
    Page.GESTURES -> "Lang drücken ${fmtValue(p.longPressSpeedValue.toDouble(), "×")} · Lautstärke bis ${p.volumeBoostMax} % · Leiste ${fmtValue(p.controlsHideMs / 1000.0, "s")}"
    Page.SUBTITLES -> "Größe ${(p.subtitleScale * 100).roundToInt()} % · " + (SUB_COLORS.firstOrNull { it.first == p.subtitleColor }?.second ?: "eigene Farbe") +
        " · Hintergrund ${p.subtitleBgOpacity} %"
    Page.NETWORK -> (if (p.largeBuffer) "Großer Puffer · " else "") + "Live-Spiegelung: " +
        (com.hexotronic.fluxplayer.lan.StreamSettings.PRESET_NAMES[p.streamSettings.preset] ?: "")
    Page.VPN -> com.hexotronic.fluxplayer.net.VpnMonitor.state.value.let { vpnBadgeText(it) } +
        (if (VpnUiState.onlyWeb(p)) " · Web-Videos nur mit VPN" else "")
    Page.ABOUT -> "Version ${BuildConfig.VERSION_NAME}"
}

@Composable
private fun SettingsOverview(p: Prefs, version: Int, open: (Page) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Page.entries.forEach { pg ->
            val text = remember(version, pg, ThemeState.base, ThemeState.accent, ThemeState.textScale, ThemeState.dynamic) { summary(pg, p) }
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(MaterialTheme.shapes.large).clickable { open(pg) }
            ) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                        Icon(pg.icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(pg.title, style = MaterialTheme.typography.titleMedium)
                        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                    }
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Bausteine

/** Gruppe als Karte mit Überschrift. */
@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = Accent, modifier = Modifier.padding(start = 6.dp, top = 16.dp, bottom = 6.dp))
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 6.dp), content = content)
    }
}

/** Inhalt mit seitlichem Abstand innerhalb einer Gruppe. */
@Composable
private fun Inset(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), content = content)

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))

@Composable
private fun SwitchSetting(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun <T> ChoiceSetting(title: String, value: T, options: List<T>, label: (T) -> String, description: (T) -> String?, onSelect: (T) -> Unit) {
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
                        Row(Modifier.fillMaxWidth().clickable { onSelect(o); open = false }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = o == value, onClick = { onSelect(o); open = false })
                            Column {
                                Text(label(o))
                                description(o)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Schließen") } }
        )
    }
}

/** Farbwähler: Farbton, Sättigung, Helligkeit oder Farbcode. */
@Composable
private fun ColorPickerDialog(title: String, initial: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val hsv0 = remember { ThemeSpec.hexToHsv(initial) }
    var h by remember { mutableStateOf(hsv0[0].toFloat()) }
    var s by remember { mutableStateOf(hsv0[1].toFloat()) }
    var v by remember { mutableStateOf(hsv0[2].toFloat()) }
    var hex by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf(false) }
    fun fromSliders() { hex = ThemeSpec.hsvToHex(h.toDouble(), s.toDouble(), v.toDouble()); error = false }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                val shown = ThemeSpec.normalizeHex(hex) ?: initial
                Box(Modifier.fillMaxWidth().height(48.dp).clip(MaterialTheme.shapes.medium).background(hexColor(shown)))
                Text("Farbton", modifier = Modifier.padding(top = 10.dp))
                Box(
                    Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp))
                        .background(Brush.horizontalGradient((0..6).map { hexColor(ThemeSpec.hsvToHex(it * 60.0, 1.0, 1.0)) }))
                )
                Slider(value = h, onValueChange = { h = it; fromSliders() }, valueRange = 0f..360f)
                Text("Sättigung")
                Slider(value = s, onValueChange = { s = it; fromSliders() }, valueRange = 0f..1f)
                Text("Helligkeit")
                Slider(value = v, onValueChange = { v = it; fromSliders() }, valueRange = 0.2f..1f)
                OutlinedTextField(
                    value = hex,
                    onValueChange = { t ->
                        hex = t
                        val n = ThemeSpec.normalizeHex(t)
                        error = n == null
                        if (n != null) { val x = ThemeSpec.hexToHsv(n); h = x[0].toFloat(); s = x[1].toFloat(); v = x[2].toFloat() }
                    },
                    label = { Text("Farbcode (z. B. #4d8dff)") },
                    singleLine = true,
                    isError = error,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = { TextButton(onClick = { ThemeSpec.normalizeHex(hex)?.let(onPick) ?: run { error = true } }) { Text("Übernehmen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Swatches(colors: List<Pair<String, String>>, selected: String, onPick: (String) -> Unit, onCustom: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        colors.forEach { (hex, name) ->
            val on = hex == selected
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .border(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .padding(if (on) 5.dp else 0.dp).clip(CircleShape).background(hexColor(hex)).clickable { onPick(hex) }
            ) {}
        }
        val custom = colors.none { it.first == selected }
        Box(
            Modifier.size(40.dp).clip(CircleShape)
                .border(if (custom) 3.dp else 1.dp, if (custom) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                .padding(if (custom) 5.dp else 0.dp).clip(CircleShape)
                .background(Brush.sweepGradient((0..6).map { hexColor(ThemeSpec.hsvToHex(it * 60.0, 0.9, 1.0)) }))
                .clickable { onCustom() },
            contentAlignment = Alignment.Center
        ) { Text("✎", color = Color.White, fontWeight = FontWeight.Bold) }
    }
}

// ------------------------------------------------------------------ Darstellung

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppearancePage(p: Prefs) {
    val context = LocalContext.current
    fun save() = ThemeState.save(context)
    var colorDialog by remember { mutableStateOf(false) }
    var hide by remember { mutableStateOf(p.controlsHideMs) }
    var scrim by remember { mutableStateOf(p.controlsScrim) }

    // Vorschau
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text("Vorschau", style = MaterialTheme.typography.titleMedium)
            Text("So sehen Schaltflächen, Chips und Schalter aus.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {}) { Text("Abspielen") }
                FilterChip(selected = true, onClick = {}, label = { Text("Bewegung") })
                Switch(checked = true, onCheckedChange = {})
            }
        }
    }

    Group("Design") {
        Inset {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ThemeSpec.BASES.forEach { (id, b) ->
                    val on = ThemeState.base == id
                    Column(
                        Modifier.clip(MaterialTheme.shapes.medium).clickable { ThemeState.base = id; save() }.padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            Modifier.size(width = 72.dp, height = 46.dp).clip(MaterialTheme.shapes.medium)
                                .border(if (on) 3.dp else 1.dp, if (on) Accent else hexColor(b.line), MaterialTheme.shapes.medium)
                                .background(hexColor(b.bg)).padding(8.dp),
                            contentAlignment = Alignment.BottomStart
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(Modifier.size(width = 30.dp, height = 10.dp).clip(RoundedCornerShape(3.dp)).background(hexColor(b.surface3)))
                                Box(Modifier.size(width = 14.dp, height = 10.dp).clip(RoundedCornerShape(3.dp)).background(hexColor(ThemeState.accent)))
                            }
                        }
                        Text(b.label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
    }

    Group("Akzentfarbe") {
        Inset {
            Swatches(ThemeSpec.ACCENTS.map { it.second to it.first }, ThemeState.accent, { ThemeState.accent = it; save() }) { colorDialog = true }
            Hint("Tippe auf ✎ für eine eigene Farbe (Farbton/Sättigung/Helligkeit oder Farbcode).")
        }
        if (Build.VERSION.SDK_INT >= 31) {
            SwitchSetting("Systemfarben (Material You)", "Farben aus dem Hintergrundbild des Handys statt der Akzentfarbe", ThemeState.dynamic) { ThemeState.dynamic = it; save() }
        }
    }
    if (colorDialog) ColorPickerDialog("Eigene Akzentfarbe", ThemeState.accent, { colorDialog = false }) { ThemeState.accent = it; save(); colorDialog = false }

    Group("Form & Größe") {
        Inset {
            Text("Ecken")
            ValueChips(ValueSpec("Ecken-Rundung", 0.0, 32.0, 1.0, "dp"), listOf(0.0 to "Eckig", 8.0 to "Leicht", 16.0 to "Standard", 24.0 to "Rund"), ThemeState.radius.toDouble()) {
                ThemeState.radius = it.roundToInt(); save()
            }
            Spacer(Modifier.height(10.dp))
            Text("Textgröße")
            ValueChips(ValueSpec("Textgröße", 70.0, 160.0, 5.0, "%"), listOf(90.0 to "Klein", 100.0 to "Normal", 115.0 to "Groß", 130.0 to "Sehr groß"), (ThemeState.textScale * 100.0).roundToInt().toDouble()) {
                ThemeState.textScale = (it / 100).toFloat(); save()
            }
        }
    }

    Group("Player-Steuerleiste") {
        Inset {
            Text("Ausblenden nach")
            ValueChips(ValueSpec("Steuerleiste ausblenden nach", 1.0, 60.0, 0.5, "s"), listOf(2.0 to "2 s", 3.5 to "3,5 s", 5.0 to "5 s", 8.0 to "8 s"), hide / 1000.0) {
                hide = (it * 1000).roundToInt(); p.controlsHideMs = hide
            }
            Spacer(Modifier.height(8.dp))
            ValueSlider(ValueSpec("Abdunkelung hinter der Leiste", 0.0, 100.0, 5.0, "%"), scrim.toDouble(), description = "Wie stark das Video hinter den Bedienelementen abgedunkelt wird.") {
                scrim = it.roundToInt(); p.controlsScrim = scrim
            }
        }
    }
    OutlinedButton(onClick = {
        ThemeState.base = "dark"; ThemeState.accent = ThemeSpec.DEFAULT_ACCENT; ThemeState.dynamic = false; ThemeState.radius = 16; ThemeState.textScale = 1f; save()
        hide = 3500; p.controlsHideMs = hide; scrim = 60; p.controlsScrim = scrim
    }, modifier = Modifier.padding(top = 16.dp)) { Text("Standard-Design wiederherstellen") }
}

// ------------------------------------------------------------------ Frame-Generierung

@Composable
private fun FrameGenPage(p: Prefs) {
    var mode by remember { mutableStateOf(p.frameGenMode) }
    var quality by remember { mutableStateOf(p.frameGenQuality) }
    var motion by remember { mutableStateOf(p.customMotion) }
    var fps by remember { mutableStateOf(p.frameGenFps) }
    var boost by remember { mutableStateOf(p.slowMoBoost) }
    var stats by remember { mutableStateOf(p.showStats) }
    Group("Zwischenbilder") {
        ChoiceSetting("Modus", mode, FrameGenMode.entries, { it.label }, { it.description }) { mode = it; p.frameGenMode = it }
        ChoiceSetting("Qualität der Bewegungsschätzung", quality, FrameGenQuality.entries, { it.label }, { it.description }) { quality = it; p.frameGenQuality = it }
        if (quality == FrameGenQuality.CUSTOM) Inset { CustomMotionEditor(motion) { motion = it; p.customMotion = it } }
        SwitchSetting("Zeitlupen-Boost", "In Zeitlupe automatisch stärkere Bewegungsschätzung (bis „Ultra“)", boost) { boost = it; p.slowMoBoost = it }
        var mask by remember { mutableStateOf(p.artifactMask) }
        Inset {
            Text("Artefakt-Schutz")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((v, l) in listOf(0 to "Aus", 1 to "Normal", 2 to "Stark")) FilterChip(selected = mask == v, onClick = { mask = v; p.artifactMask = v }, label = { Text(l) })
            }
            Hint("An unsicheren Stellen (schnelle Bewegung, Verdeckungen) das nächste Originalbild statt einer Überblendung zeigen – keine Doppelkonturen/Schlieren, dort minimal weniger flüssig.")
        }
        var deint by remember { mutableStateOf(p.deinterlace) }
        SwitchSetting("Zeilensprung entfernen", "Alte Camcorder, DV, DVD, 1080i: Halbbilder erkennen und trennen statt Kammstreifen (wirkt nur, wenn Kämme gefunden werden).", deint) { deint = it; p.deinterlace = it }
    }
    Group("Ziel-Bildrate") {
        Inset {
            ValueChips(FPS_SPEC, FrameGenFps.entries.map { it.fps.toDouble() to when (it) { FrameGenFps.SYSTEM -> "System"; FrameGenFps.MAX -> "Display-Max."; else -> "${it.fps}" } }, fps.toDouble()) {
                fps = it.roundToInt(); p.frameGenFps = fps
            }
            Hint("„System“ lässt das Display unverändert, „Display-Max.“ nutzt die höchste Bildwiederholrate. Eigene Werte z. B. 72 oder 96 (Vielfache von 24-fps-Filmen).")
        }
        SwitchSetting("Statistik einblenden", "fps-Anzeige und Anteil generierter Bilder", stats) { stats = it; p.showStats = it }
    }
}

// ------------------------------------------------------------------ Upscaler

@Composable
private fun UpscalerPage(p: Prefs) {
    val context = LocalContext.current
    var upOn by remember { mutableStateOf(p.upscalerEnabled) }
    var upAuto by remember { mutableStateOf(p.upscalerAuto) }
    var upscaler by remember { mutableStateOf(p.upscaler) }
    var factor by remember { mutableStateOf(p.upscaleFactor) }
    var sharp by remember { mutableStateOf(p.sharpness) }
    var zoomUp by remember { mutableStateOf(p.zoomUpscale) }
    var renderScale by remember { mutableStateOf(p.renderScale) }
    var downDisplay by remember { mutableStateOf(p.downscaleToDisplay) }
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
        p.customUpscaler = file; p.upscaler = UpscalerMode.CUSTOM; p.upscalerAuto = false; p.upscalerEnabled = true
        activeCustom = file; upscaler = UpscalerMode.CUSTOM; upAuto = false; upOn = true
    }
    fun download(key: String, url: String, fileName: String?) {
        if (key in catalogProgress) return
        catalogProgress = catalogProgress + (key to -1f)
        catalogMessage = null
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                UpscalerDownloader.download(url, upDir, fileName) { pr -> scope.launch { if (key in catalogProgress) catalogProgress = catalogProgress + (key to pr) } }
            }
            catalogProgress = catalogProgress - key
            val f = r.fileName
            if (f != null) {
                installed = installedNow()
                if (upAuto && UpscalerCatalog.AUTO_REAL.any { UpscalerCatalog.byId(it)?.fileName == f }) {
                    // Realfilm-Modell: Automatik bleibt an und nutzt es bei Filmen & Spielen
                    catalogMessage = "✓ ${UpscalerCatalog.displayName(f)} geladen – die Automatik nutzt es bei Filmen & Spielen"
                } else {
                    useCustom(f)
                    catalogMessage = "✓ ${UpscalerCatalog.displayName(f)} geladen und aktiv"
                }
            } else catalogMessage = r.error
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
    Group("Upscaler") {
        SwitchSetting("Upscaler", "Videos hochrechnen und schärfen", upOn) { upOn = it; p.upscalerEnabled = it }
        Column(Modifier.fillMaxWidth().clickable { catalogOpen = true }.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text("Upscaler herunterladen")
            Text(
                if (installed.isEmpty()) "RAVU, NNEDI3, FSRCNNX und weitere Anime4K-Netze von den Projektseiten"
                else "${installed.size} installiert" + (activeCustom?.takeIf { upscaler == UpscalerMode.CUSTOM && !upAuto }?.let { " · aktiv: " + UpscalerCatalog.displayName(it) } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = Accent
            )
        }
        if (upOn) {
            SwitchSetting("Automatisch wählen", if (upAuto) "Misst die Rechenzeit auf deinem Gerät und nimmt das beste Modell, das flüssig läuft – KI nur bei Anime/Zeichentrick" else "Aus – Modell und Faktor selbst bestimmen", upAuto) {
                upAuto = it; p.upscalerAuto = it
            }
            if (upAuto) {
                var aiFilm by remember { mutableStateOf(p.upscaleAiFilm) }
                val real = UpscalerCatalog.autoRealFile(installed)
                Inset {
                    Hint(
                        if (real != null) "Filme & Spiele: ${UpscalerCatalog.displayName(real)} (natürlicher als Anime4K), Anime: Anime4K"
                        else "Tipp: „RAVU-Lite AR“ aus dem Katalog laden (oben) – dann nimmt die Automatik bei Filmen & Spielen dieses Realfilm-Modell, das natürlicher wirkt als Anime4K."
                    )
                }
                SwitchSetting(
                    "KI auch bei Filmen & Spielen",
                    if (aiFilm) "Deutlich schärfer; feine Naturtexturen (Kies, Laub) können leicht gemalt wirken"
                    else "KI nur bei Anime/Zeichentrick, sonst Kantenadaptiv (natürlicher, etwas weicher)",
                    aiFilm
                ) { aiFilm = it; p.upscaleAiFilm = it }
                if (!aiFilm) {
                    var content by remember { mutableStateOf(p.upscaleContent) }
                    Inset {
                        Text("Inhalt")
                        com.hexotronic.fluxplayer.ui.player.ContentChips(content) { content = it; p.upscaleContent = it }
                        Hint("„Automatisch erkennen“ prüft alle paar Sekunden ein kleines Vorschaubild: flächige Bilder mit klaren Linien = Anime.")
                    }
                }
            }
            if (!upAuto) {
                ChoiceSetting("Modell", upscaler, UpscalerMode.entries.filter { it.manual }, { it.label }, { it.description }) { upscaler = it; p.upscaler = it }
                Inset {
                    Text("Hochrechnen auf")
                    ValueChips(UPSCALE_SPEC, UpscaleFactor.entries.map { it.factor.toDouble() to if (it == UpscaleFactor.AUTO) "Auto (Display)" else it.label }, factor.toDouble()) {
                        factor = it.toFloat(); p.upscaleFactor = factor
                    }
                    Hint("Eigene Faktoren von 1,1× bis 8×.")
                }
            }
            Inset {
                ValueSlider(ValueSpec("Schärfe", 0.0, 100.0, 1.0, "%"), sharp * 100.0) { sharp = (it / 100).toFloat(); p.sharpness = sharp }
            }
            SwitchSetting("Zoom-Ausschnitt hochrechnen", "Beim Hineinzoomen nur den sichtbaren Teil bis 8× hochrechnen – schärfer und sparsamer", zoomUp) { zoomUp = it; p.zoomUpscale = it }
        }
    }
    Group("Downscaler") {
        Inset {
            Text("Render-Auflösung")
            ValueChips(ValueSpec("Render-Auflösung", 25.0, 100.0, 1.0, "%"), RENDER_SCALES.map { it.toDouble() to "$it %" }, renderScale.toDouble()) {
                renderScale = it.roundToInt(); p.renderScale = renderScale
            }
            Hint(if (renderScale >= 100) "Volle Auflösung." else "Frame-Generierung und Upscaler rechnen auf ca. ${renderScale * renderScale / 100} % der Pixel.")
        }
        SwitchSetting("Auf Anzeigegröße verkleinern", "Videos, die größer sind als ihre Anzeige (Hochformat, Bild-in-Bild, 4K), vorab verkleinern", downDisplay) {
            downDisplay = it; p.downscaleToDisplay = it
        }
    }
}

// ------------------------------------------------------------------ Wiedergabe

@Composable
private fun PlaybackPage(p: Prefs) {
    var resume by remember { mutableStateOf(p.resumePlayback) }
    var background by remember { mutableStateOf(p.backgroundPlayback) }
    var autoPip by remember { mutableStateOf(p.autoPip) }
    var closeAtEnd by remember { mutableStateOf(p.closeAtEnd) }
    var seekStep by remember { mutableStateOf(p.seekStepSeconds) }
    var keepSpeed by remember { mutableStateOf(p.keepSpeed) }
    var defaultSpeed by remember { mutableStateOf(p.defaultSpeed) }
    var aspect by remember { mutableStateOf(p.defaultAspect) }
    var customAspect by remember { mutableStateOf(p.customAspect) }
    var ratioEdit by remember { mutableStateOf(false) }
    var decoder by remember { mutableStateOf(p.decoder) }
    var renderPath by remember { mutableStateOf(p.renderPath) }
    var orientation by remember { mutableStateOf(p.orientation) }
    var perFile by remember { mutableStateOf(p.rememberPerFile) }
    var seekPreview by remember { mutableStateOf(p.seekPreview) }
    var skipIntro by remember { mutableStateOf(p.skipIntro) }
    var vlcFallback by remember { mutableStateOf(p.vlcFallback) }
    var nextCountdown by remember { mutableStateOf(p.nextCountdown) }
    var normalize by remember { mutableStateOf(p.loudnessNormalize) }
    var dialog by remember { mutableStateOf(p.dialogLevel) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var audioDelay by remember { mutableStateOf(com.hexotronic.fluxplayer.player.AudioOutput.run { start(ctx); offsetMs }) }
    Group("Allgemein") {
        SwitchSetting("Wiedergabe fortsetzen", "An der zuletzt gesehenen Stelle weitermachen", resume) { resume = it; p.resumePlayback = it }
        SwitchSetting("Spuren pro Video merken", "Tonspur, Untertitel und Untertitel-Verzögerung je Datei wiederherstellen", perFile) { perFile = it; p.rememberPerFile = it }
        SwitchSetting("Vorschaubild beim Spulen", "Beim Ziehen der Zeitleiste ein Bild der Zielstelle zeigen (lokale Videos)", seekPreview) { seekPreview = it; p.seekPreview = it }
        SwitchSetting("„Intro überspringen“ anbieten", "Bei Kapiteln wie „Intro“, „Vorspann“, „Rückblick“ oder „Abspann“ erscheint unten rechts ein Knopf (MKV/MP4 mit Kapiteln)", skipIntro) { skipIntro = it; p.skipIntro = it }
        SwitchSetting("Hintergrundwiedergabe", "Ton läuft weiter, wenn die App verlassen wird", background) { background = it; p.backgroundPlayback = it }
        SwitchSetting("Automatisch Bild-in-Bild", "Beim Verlassen der App als kleines Fenster weiterspielen", autoPip) { autoPip = it; p.autoPip = it }
        SwitchSetting("Player am Ende schließen", null, closeAtEnd) { closeAtEnd = it; p.closeAtEnd = it }
        SwitchSetting("Lautstärke angleichen", "Leise und laute Videos auf ähnliche Lautstärke bringen (auch im Equalizer des Players)", normalize) {
            normalize = it; p.loudnessNormalize = it; com.hexotronic.fluxplayer.player.Loudness.enabled = it
        }
        Inset {
            Text("Dialog verstärken")
            Text(
                "Stimmen anheben, Musik und Effekte an den Seiten leiser – auch im Equalizer des Players",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                com.hexotronic.fluxplayer.player.DialogBoost.LEVELS.forEach { lv ->
                    androidx.compose.material3.FilterChip(selected = dialog == lv.id, onClick = {
                        dialog = lv.id; p.dialogLevel = lv.id; com.hexotronic.fluxplayer.player.DialogBoost.level = lv.id
                    }, label = { Text(lv.label) })
                }
            }
        }
        Inset {
            val o = com.hexotronic.fluxplayer.player.AudioOutput
            Text("Ton-Versatz: " + (if (audioDelay > 0) "+" else "") + "$audioDelay ms")
            Text(
                "Ausgabegerät: " + o.deviceKey.ifEmpty { "nicht erkannt" } + " – wird je Gerät gemerkt. Negativ = Ton früher (Bluetooth-Kopfhörer meist −150 bis −300 ms).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            androidx.compose.material3.Slider(value = audioDelay.toFloat(), onValueChange = {
                audioDelay = (it / 10f).roundToInt() * 10; o.set(p, audioDelay)
            }, valueRange = -800f..800f)
        }
        Inset {
            Text("Countdown zum nächsten Video")
            Text(
                "„Nächstes Video in … s“ mit „Jetzt ansehen“ und „Abbrechen“ – bei Serien mit Kapiteln ab dem Abspann",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ValueChips(ValueSpec("Countdown", 0.0, 120.0, 1.0, "s"), listOf(0.0 to "Sofort", 5.0 to "5 s", 10.0 to "10 s", 15.0 to "15 s", 20.0 to "20 s"), nextCountdown.toDouble()) {
                nextCountdown = it.roundToInt(); p.nextCountdown = nextCountdown
            }
        }
    }
    Group("Springen & Tempo") {
        Inset {
            Text("Sprungweite")
            ValueChips(ValueSpec("Sprungweite", 1.0, 600.0, 1.0, "s"), listOf(5, 10, 15, 30, 60).map { it.toDouble() to "$it s" }, seekStep.toDouble()) {
                seekStep = it.roundToInt(); p.seekStepSeconds = seekStep
            }
            Spacer(Modifier.height(10.dp))
            Text("Tempo beim Öffnen")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = keepSpeed, onClick = { keepSpeed = true; p.keepSpeed = true }, label = { Text("Letztes beibehalten") })
                FilterChip(selected = !keepSpeed, onClick = { keepSpeed = false; p.keepSpeed = false }, label = { Text("Fester Wert") })
            }
            if (!keepSpeed) {
                ValueChips(ValueSpec("Tempo beim Öffnen", 0.05, 8.0, 0.01, "×"), listOf(1.0 to "1×", 1.25 to "1,25×", 1.5 to "1,5×", 2.0 to "2×"), defaultSpeed.toDouble()) {
                    defaultSpeed = it.toFloat(); p.defaultSpeed = defaultSpeed
                }
            }
        }
    }
    Group("Bild") {
        ChoiceSetting("Standard-Seitenverhältnis", aspect, AspectMode.entries, { if (it == AspectMode.CUSTOM) "Eigenes (${ratioLabel(customAspect)})" else it.label }, { null }) {
            aspect = it; p.defaultAspect = it
            if (it == AspectMode.CUSTOM) ratioEdit = true
        }
        if (aspect == AspectMode.CUSTOM) {
            Inset { OutlinedButton(onClick = { ratioEdit = true }) { Text("✎ Eigenes Seitenverhältnis: ${ratioLabel(customAspect)}") } }
        }
        ChoiceSetting("Ausrichtung", orientation, OrientationMode.entries, { it.label }, { null }) { orientation = it; p.orientation = it }
        ChoiceSetting("Decoder", decoder, DecoderPreference.entries, { it.label }, { it.description }) { decoder = it; p.decoder = it }
        ChoiceSetting("Bildaufbereitung", renderPath, com.hexotronic.fluxplayer.data.RenderPath.entries, { it.label }, { it.description }) {
            renderPath = it; p.renderPath = it
        }
    }
    Group("Formate") {
        SwitchSetting(
            "Fremde Formate mit VLC-Engine",
            "Kann Android Bild oder Ton eines Videos nicht dekodieren (z. B. WMV/VC-1, DivX, RealVideo, ProRes), übernimmt automatisch die eingebaute VLC-Engine",
            vlcFallback
        ) { vlcFallback = it; p.vlcFallback = it }
    }
    if (ratioEdit) {
        CustomValueDialog(
            ValueSpec("Eigenes Seitenverhältnis", 0.2, 5.0, 0.0), customAspect.toDouble(),
            parse = { ThemeSpec.parseRatio(it) }, hint = "z. B. 2,39:1 · 16:10 · 1,9 (zwischen 0,2 und 5)", initialText = ratioLabel(customAspect),
            onDismiss = { ratioEdit = false }
        ) { customAspect = it.toFloat(); p.customAspect = customAspect; ratioEdit = false }
    }
}

// ------------------------------------------------------------------ Gesten

@Composable
private fun GesturesPage(p: Prefs) {
    var gSeek by remember { mutableStateOf(p.gestureSeek) }
    var gBright by remember { mutableStateOf(p.gestureBrightness) }
    var gVol by remember { mutableStateOf(p.gestureVolume) }
    var gDouble by remember { mutableStateOf(p.gestureDoubleTap) }
    var doubleSec by remember { mutableStateOf(p.doubleTapSeconds) }
    var gZoom by remember { mutableStateOf(p.gestureZoom) }
    var gLong by remember { mutableStateOf(p.longPressSpeed) }
    var longSpeed by remember { mutableStateOf(p.longPressSpeedValue) }
    var edge by remember { mutableStateOf(p.edgeGuardDp) }
    var boostMax by remember { mutableStateOf(p.volumeBoostMax) }
    Group("Wischen") {
        SwitchSetting("Wischen zum Spulen", "Horizontal wischen", gSeek) { gSeek = it; p.gestureSeek = it }
        SwitchSetting("Helligkeit", "Links vertikal wischen", gBright) { gBright = it; p.gestureBrightness = it }
        SwitchSetting("Lautstärke", "Rechts vertikal wischen", gVol) { gVol = it; p.gestureVolume = it }
        Inset {
            Text("Höchste Lautstärke beim Wischen")
            ValueChips(ValueSpec("Höchste Lautstärke", 100.0, 300.0, 5.0, "%"), listOf(100.0 to "100 % (kein Boost)", 150.0 to "150 %", 200.0 to "200 %", 300.0 to "300 %"), boostMax.toDouble()) {
                boostMax = it.roundToInt(); p.volumeBoostMax = boostMax; p.volumeBoost = boostMax > 100
            }
            Spacer(Modifier.height(10.dp))
            Text("Ränder für Android-Gesten freihalten")
            ValueChips(ValueSpec("Randschutz", 0.0, 160.0, 1.0, "dp"), listOf(0.0 to "Aus", 24.0 to "Schmal", 40.0 to "Normal", 64.0 to "Breit"), edge.toDouble()) {
                edge = it.roundToInt(); p.edgeGuardDp = edge
            }
            Hint("Wischer, die am Rand beginnen, spulen nicht – für Zurück-Geste, Benachrichtigungen und Home.")
        }
    }
    Group("Tippen & Drücken") {
        SwitchSetting("Doppeltippen zum Springen", "Links/rechts springen, Mitte Pause", gDouble) { gDouble = it; p.gestureDoubleTap = it }
        if (gDouble) Inset {
            ValueChips(ValueSpec("Sprung beim Doppeltippen", 1.0, 300.0, 1.0, "s"), listOf(0.0 to "Wie Sprungweite", 5.0 to "5 s", 10.0 to "10 s", 30.0 to "30 s"), doubleSec.toDouble()) {
                doubleSec = it.roundToInt(); p.doubleTapSeconds = doubleSec
            }
        }
        SwitchSetting("Pinch-Zoom", "Mit zwei Fingern zoomen und verschieben", gZoom) { gZoom = it; p.gestureZoom = it }
        SwitchSetting("Lang drücken = schneller", "Vorübergehend ${fmtValue(longSpeed.toDouble(), "×")}, solange der Finger liegt", gLong) { gLong = it; p.longPressSpeed = it }
        if (gLong) Inset {
            ValueChips(ValueSpec("Tempo beim langen Drücken", 0.1, 8.0, 0.05, "×"), listOf(1.5 to "1,5×", 2.0 to "2×", 3.0 to "3×", 4.0 to "4×"), longSpeed.toDouble()) {
                longSpeed = it.toFloat(); p.longPressSpeedValue = longSpeed
            }
        }
    }
}

// ------------------------------------------------------------------ Untertitel

private val SUB_COLORS = listOf("#ffffff" to "Weiß", "#ffe14d" to "Gelb", "#9fe6ff" to "Hellblau", "#b6ff9f" to "Hellgrün", "#ffb3d1" to "Rosa")

@Composable
private fun SubtitlesPage(p: Prefs) {
    var scale by remember { mutableStateOf(p.subtitleScale) }
    var color by remember { mutableStateOf(p.subtitleColor) }
    var bg by remember { mutableStateOf(p.subtitleBgOpacity) }
    var edge by remember { mutableStateOf(p.subtitleEdge) }
    var pos by remember { mutableStateOf(p.subtitlePosition) }
    var colorDialog by remember { mutableStateOf(false) }
    // Vorschau
    Box(
        Modifier.fillMaxWidth().padding(top = 8.dp).height(110.dp).clip(MaterialTheme.shapes.large)
            .background(Brush.linearGradient(listOf(Color(0xFF39506B), Color(0xFFC9B48E)))),
        contentAlignment = Alignment.BottomCenter
    ) {
        val fg = hexColor(color)
        Text(
            "So sehen Untertitel aus",
            color = fg,
            fontSize = (16 * scale).sp,
            fontWeight = FontWeight.SemiBold,
            style = TextStyle(shadow = if (edge == "none") null else Shadow(Color.Black, blurRadius = if (edge == "shadow") 6f else 3f)),
            modifier = Modifier.padding(bottom = (6 + pos).dp).background(Color.Black.copy(alpha = bg / 100f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp)
        )
    }
    Group("Schrift") {
        Inset {
            Text("Größe")
            ValueChips(ValueSpec("Untertitel-Größe", 25.0, 400.0, 5.0, "%"), listOf(75.0 to "Klein", 100.0 to "Normal", 130.0 to "Groß", 170.0 to "Sehr groß"), (scale * 100.0).roundToInt().toDouble()) {
                scale = (it / 100).toFloat(); p.subtitleScale = scale
            }
            Spacer(Modifier.height(10.dp))
            Text("Farbe")
            Swatches(SUB_COLORS, color, { color = it; p.subtitleColor = it }) { colorDialog = true }
            Spacer(Modifier.height(10.dp))
            Text("Kontur")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("outline" to "Kontur", "shadow" to "Schatten", "none" to "Keine").forEach { (v, l) ->
                    FilterChip(selected = edge == v, onClick = { edge = v; p.subtitleEdge = v }, label = { Text(l) })
                }
            }
        }
    }
    Group("Hintergrund & Position") {
        Inset {
            ValueSlider(ValueSpec("Hintergrund", 0.0, 100.0, 5.0, "%"), bg.toDouble()) { bg = it.roundToInt(); p.subtitleBgOpacity = bg }
            ValueSlider(ValueSpec("Abstand vom unteren Rand", 0.0, 40.0, 1.0, "%"), pos.toDouble()) { pos = it.roundToInt(); p.subtitlePosition = pos }
            Hint("Verzögerung und Spurauswahl gibt es im Player unter „Untertitel“.")
        }
    }
    if (colorDialog) ColorPickerDialog("Untertitel-Farbe", color, { colorDialog = false }) { color = it; p.subtitleColor = it; colorDialog = false }
}

// ------------------------------------------------------------------ Netzwerk

@Composable
private fun NetworkPage(p: Prefs) {
    val context = LocalContext.current
    var bigBuffer by remember { mutableStateOf(p.largeBuffer) }
    var ua by remember { mutableStateOf(p.userAgent) }
    Group("Streams") {
        SwitchSetting("Großer Puffer", "Mehr vorladen bei instabilen Verbindungen (wirkt nach App-Neustart)", bigBuffer) { bigBuffer = it; p.largeBuffer = it }
        Inset {
            OutlinedTextField(value = ua, onValueChange = { ua = it; p.userAgent = it }, label = { Text("User-Agent (wirkt nach App-Neustart)") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
            TextButton(onClick = { ua = Prefs.DEFAULT_USER_AGENT; p.userAgent = "" }) { Text("Standard wiederherstellen") }
        }
    }
    Group("Live-Spiegelung") {
        Column(Modifier.fillMaxWidth().clickable { com.hexotronic.fluxplayer.StreamSettingsActivity.open(context) }.padding(horizontal = 16.dp, vertical = 10.dp)) {
            val st = p.streamSettings
            Text("Übertragung")
            Text(
                "${com.hexotronic.fluxplayer.lan.StreamSettings.PRESET_NAMES[st.preset]} · ${st.fps} fps · " +
                    (if (st.resolution == 0) "Original" else "${st.resolution}p") + " · Puffer " +
                    (if (st.bufferMode == "fixed") "${st.bufferMs} ms" else "${st.bufferMin}–${st.bufferMax} ms"),
                style = MaterialTheme.typography.bodySmall, color = Accent
            )
        }
        Inset { Hint("Koppeln, Bildschirm teilen und Fernsteuern: Tab „Geräte“.") }
    }
}

@Composable
private fun AboutPage() {
    Group("FluxPlayer ${BuildConfig.VERSION_NAME}") {
        Inset {
            Text(
                "Wiedergabe-Engine: AndroidX Media3 (ExoPlayer) mit FFmpeg-Erweiterung. Frame-Generierung: eigener OpenGL-ES-3-Renderer " +
                    "mit GPU-Bewegungsschätzung. KI-Upscaler: Anime4K von bloc97 (MIT-Lizenz). Gleiche Einstellungen und Designs wie " +
                    "FluxPlayer für Windows. Nur für den privaten Gebrauch.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
