package com.hexotronic.fluxplayer.ui.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.Toc
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.C
import androidx.media3.common.Player
import com.hexotronic.fluxplayer.data.AspectMode
import com.hexotronic.fluxplayer.data.DecoderPreference
import com.hexotronic.fluxplayer.data.FrameGenFps
import com.hexotronic.fluxplayer.data.FrameGenMode
import com.hexotronic.fluxplayer.data.FrameGenQuality
import com.hexotronic.fluxplayer.data.OrientationMode
import com.hexotronic.fluxplayer.data.UpscaleFactor
import com.hexotronic.fluxplayer.data.UpscalerMode
import com.hexotronic.fluxplayer.player.ChapterReader
import com.hexotronic.fluxplayer.ui.common.CustomValueDialog
import com.hexotronic.fluxplayer.ui.common.ValueChips
import com.hexotronic.fluxplayer.ui.common.ValueSlider
import com.hexotronic.fluxplayer.ui.common.ValueSpec
import com.hexotronic.fluxplayer.ui.common.fmtValue
import com.hexotronic.fluxplayer.ui.theme.Accent
import com.hexotronic.fluxplayer.util.Format
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

@Composable
fun PlayerDialogs(ui: PlayerUiState, actions: PlayerActions) {
    val close = { actions.openDialog(null) }
    when (ui.dialog) {
        PlayerDialog.MENU -> MenuDialog(ui, actions, close)
        PlayerDialog.AUDIO -> TrackDialog("Audiospur", C.TRACK_TYPE_AUDIO, ui, actions, close, allowOff = false)
        PlayerDialog.SUBTITLES -> SubtitleDialog(ui, actions, close)
        PlayerDialog.VIDEO_QUALITY -> TrackDialog("Videoqualität / Videospur", C.TRACK_TYPE_VIDEO, ui, actions, close, allowOff = false)
        PlayerDialog.QUALITY -> QualityDialog(ui, actions, close)
        PlayerDialog.SPEED -> SpeedDialog(ui, actions, close)
        PlayerDialog.FRAME_GEN -> FrameGenDialog(ui, actions, close)
        PlayerDialog.UPSCALER -> UpscalerDialog(ui, actions, close)
        PlayerDialog.UPSCALER_CATALOG -> DialogFrame("Upscaler herunterladen", close) {
            UpscalerCatalogContent(
                installed = ui.customUpscalers,
                active = if (ui.upscalerEnabled && !ui.upscalerAuto && ui.upscaler == UpscalerMode.CUSTOM) ui.customUpscaler else null,
                progress = ui.catalogProgress,
                message = ui.catalogMessage,
                onDownload = { actions.downloadUpscaler(it.id) },
                onUse = { actions.selectCustomUpscaler(it.fileName) },
                onDownloadUrl = { actions.downloadUpscalerFromUrl(it) },
                onOpenSite = { actions.openWebsite(it) }
            )
        }
        PlayerDialog.CAST -> CastDialog(ui, actions, close)
        PlayerDialog.ZOOM -> ZoomDialog(ui, actions, close)
        PlayerDialog.ADJUST -> AdjustDialog(ui, actions, close)
        PlayerDialog.EQUALIZER -> EqualizerDialog(ui, actions, close)
        PlayerDialog.SLEEP -> SleepDialog(actions, close)
        PlayerDialog.PLAYLIST -> PlaylistDialog(ui, actions, close)
        PlayerDialog.INFO -> InfoDialog(actions, close)
        PlayerDialog.CHAPTERS -> ChaptersDialog(ui, actions, close)
        PlayerDialog.BOOKMARKS -> BookmarksDialog(ui, actions, close)
        PlayerDialog.CLIP -> ClipDialog(ui, actions, close)
        PlayerDialog.PARTY -> PartyDialog(actions, close)
        PlayerDialog.DECODER -> ChoiceDialog(
            "Decoder", DecoderPreference.entries, ui.decoder, { it.label }, { it.description }, close
        ) { actions.setDecoder(it) }
        PlayerDialog.ORIENTATION -> ChoiceDialog(
            "Bildschirmausrichtung", OrientationMode.entries, ui.orientation, { it.label }, { null }, close
        ) { actions.setOrientation(it) }
        null -> Unit
    }
    ui.choices?.let { list ->
        DialogFrame(ui.choicesTitle ?: "Gefundene Videoquellen", { actions.dismissChoices() }, scroll = false) {
            Text("Auf der Seite wurden mehrere Quellen gefunden:", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.size(8.dp))
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                itemsIndexed(list) { _, e ->
                    Column(
                        Modifier.fillMaxWidth().clickable { actions.chooseCandidate(e) }.padding(vertical = 10.dp)
                    ) {
                        Text(e.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(e.uri, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------ Bausteine

@Composable
fun DialogFrame(title: String, onDismiss: () -> Unit, scroll: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(0.94f).padding(vertical = 16.dp)
        ) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Fertig") }
                }
                Spacer(Modifier.size(8.dp))
                val bounded = Modifier.heightIn(max = 560.dp)
                val inner = if (scroll) bounded.verticalScroll(rememberScrollState()) else bounded
                Column(inner) { content() }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = Accent,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
    )
}

@Composable
private fun RadioRow(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.padding(start = 6.dp)) {
            Text(title)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun <T> ChoiceDialog(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    description: (T) -> String?,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit
) {
    DialogFrame(title, onDismiss) {
        options.forEach { o ->
            RadioRow(label(o), description(o), o == selected) {
                onSelect(o)
                onDismiss()
            }
        }
    }
}

@Composable
private fun MenuItem(icon: ImageVector, title: String, value: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = Accent)
        Spacer(Modifier.width(16.dp))
        Text(title, modifier = Modifier.weight(1f))
        if (value != null) {
            Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ------------------------------------------------------------------------------ Dialoge

private class Tile(val icon: ImageVector, val label: String, val value: String? = null, val active: Boolean = false, val onClick: () -> Unit)

@Composable
private fun TileGroup(title: String, tiles: List<Tile>) {
    SectionTitle(title)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    val cols = if (maxWidth > 440.dp) 4 else 3
    Column {
    tiles.chunked(cols).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { t ->
                Surface(
                    onClick = t.onClick,
                    shape = RoundedCornerShape(16.dp),
                    color = if (t.active) Accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier.weight(1f).heightIn(min = 84.dp)
                ) {
                    Column(Modifier.padding(horizontal = 8.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(t.icon, null, tint = if (t.active) Accent else MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.size(4.dp))
                        Text(t.label, style = MaterialTheme.typography.labelMedium, maxLines = 2, textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurface)
                        t.value?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = if (t.active) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
            repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    }
    }
}

@Composable
private fun MenuDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    DialogFrame("Schnellmenü", close) {
        val ab = when {
            ui.abStart == null -> "A setzen"
            ui.abEnd == null -> "B setzen"
            else -> "aktiv"
        }
        val repeat = when (ui.repeatMode) {
            Player.REPEAT_MODE_ONE -> "Titel"
            Player.REPEAT_MODE_ALL -> "Alle"
            else -> "Aus"
        }
        val sleep = when {
            ui.sleepAtEnd -> "Videoende"
            ui.sleepEndsAt != null -> Format.time((ui.sleepEndsAt!! - System.currentTimeMillis()).coerceAtLeast(0))
            else -> "Aus"
        }
        TileGroup("Wiedergabe", buildList {
            add(Tile(Icons.Rounded.Speed, "Tempo", Format.speed(ui.speed), ui.speed != 1f) { actions.openDialog(PlayerDialog.SPEED) })
            add(Tile(Icons.Rounded.Loop, "A-B-Schleife", ab, ui.abStart != null) { actions.abRepeat() })
            add(Tile(if (ui.repeatMode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, "Wiederholen", repeat,
                ui.repeatMode != Player.REPEAT_MODE_OFF) { actions.cycleRepeat() })
            add(Tile(Icons.Rounded.Shuffle, "Zufall", if (ui.shuffle) "An" else "Aus", ui.shuffle) { actions.toggleShuffle() })
            add(Tile(Icons.Rounded.Bedtime, "Schlaf-Timer", sleep, ui.sleepAtEnd || ui.sleepEndsAt != null) { actions.openDialog(PlayerDialog.SLEEP) })
            add(Tile(Icons.Rounded.Headphones, "Im Hintergrund", if (ui.backgroundPlayback) "An" else "Aus", ui.backgroundPlayback) { actions.toggleBackground() })
            if (ui.playlist.size > 1) {
                add(Tile(Icons.AutoMirrored.Rounded.PlaylistPlay, "Liste", "${ui.currentIndex + 1} von ${ui.playlist.size}") { actions.openDialog(PlayerDialog.PLAYLIST) })
            }
            if (ui.chapters.isNotEmpty()) {
                add(Tile(Icons.AutoMirrored.Rounded.Toc, "Kapitel", ui.chapters.getOrNull(ui.chapterIndex)?.title ?: "${ui.chapters.size}") { actions.openDialog(PlayerDialog.CHAPTERS) })
            }
            if (ui.seekable && ui.duration > 0) {
                add(Tile(Icons.Rounded.Bookmark, "Lesezeichen", if (ui.bookmarks.isEmpty()) "Setzen" else "${ui.bookmarks.size}", ui.bookmarks.isNotEmpty()) {
                    actions.openDialog(PlayerDialog.BOOKMARKS)
                })
            }
        })
        TileGroup("Ton & Untertitel", listOf(
            Tile(Icons.Rounded.Audiotrack, "Tonspur") { actions.openDialog(PlayerDialog.AUDIO) },
            Tile(Icons.Rounded.Subtitles, "Untertitel", if (ui.subtitleDelayMs != 0L) Format.delay(ui.subtitleDelayMs) else null, ui.subtitleDelayMs != 0L) {
                actions.openDialog(PlayerDialog.SUBTITLES)
            },
            Tile(Icons.Rounded.Equalizer, "Equalizer", listOfNotNull("Nachtmodus".takeIf { ui.nightMode }, "Angleichen".takeIf { ui.normalize }).joinToString(" · ").ifEmpty { null }, ui.nightMode || ui.normalize) { actions.openDialog(PlayerDialog.EQUALIZER) }
        ))
        TileGroup("Bild", listOf(
            Tile(Icons.Rounded.AutoAwesome, "Frame-Gen", ui.frameGenMode.label, ui.frameGenMode != FrameGenMode.OFF) { actions.openDialog(PlayerDialog.FRAME_GEN) },
            Tile(Icons.Rounded.AutoFixHigh, "Upscaler", when {
                !ui.upscalerEnabled -> "Aus"
                ui.upscalerAuto -> "Automatisch"
                else -> ui.upscaler.label
            }, ui.upscalerEnabled) { actions.openDialog(PlayerDialog.UPSCALER) },
            Tile(Icons.Rounded.AspectRatio, "Zoom & Format", "${ui.aspect.label} · ${ui.zoomPercent} %", ui.zoomPercent != 100) { actions.openDialog(PlayerDialog.ZOOM) },
            Tile(Icons.Rounded.Tune, "Bildwerte") { actions.openDialog(PlayerDialog.ADJUST) },
            Tile(Icons.Rounded.HighQuality, "Qualität") { actions.openDialog(PlayerDialog.VIDEO_QUALITY) },
            Tile(Icons.Rounded.PhotoCamera, "Bildschirmfoto") { close(); actions.snapshot() },
            Tile(Icons.Rounded.ScreenRotation, "Ausrichtung", ui.orientation.label) { actions.openDialog(PlayerDialog.ORIENTATION) },
            Tile(Icons.Rounded.Memory, "Decoder", ui.decoder.label) { actions.openDialog(PlayerDialog.DECODER) }
        ))
        TileGroup("Mehr", buildList {
            add(Tile(Icons.Rounded.Cast, "An Gerät senden", ui.remote?.deviceName, ui.remote != null) { actions.openDialog(PlayerDialog.CAST) })
            val pv = com.hexotronic.fluxplayer.party.Party.view
            add(Tile(Icons.Rounded.Groups, "Gemeinsam schauen", pv?.let { "${it.members.count { m -> m.online }} dabei" }, pv != null) {
                actions.openDialog(PlayerDialog.PARTY)
            })
            if (ui.seekable && ui.duration > 0 && !ui.isLive) {
                add(Tile(Icons.Rounded.ContentCut, "Ausschnitt", if (ui.clipProgress != null) "${((ui.clipProgress ?: 0f) * 100).roundToInt()} %" else "Speichern",
                    ui.clipProgress != null) { actions.clipOpen() })
            }
            add(Tile(Icons.Rounded.Info, "Medien-Infos") { actions.openDialog(PlayerDialog.INFO) })
        })
        Text(
            "Tipp: Doppeltippen links/rechts spult, lange drücken = schneller, wischen = Helligkeit/Lautstärke. In der Pause: Bild für Bild über die Knöpfe in der Mitte.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun TrackDialog(title: String, type: Int, ui: PlayerUiState, actions: PlayerActions, close: () -> Unit, allowOff: Boolean) {
    val version = ui.tracksVersion
    val tracks = remember(version) { actions.tracks(type) }
    DialogFrame(title, close) {
        if (tracks.isEmpty()) {
            Text("Keine Spuren verfügbar.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            RadioRow("Automatisch", null, false) { actions.autoTrack(type); close() }
            if (allowOff) RadioRow("Aus", null, tracks.none { it.selected }) { actions.selectTrack(type, null); close() }
            tracks.forEach { t ->
                RadioRow(t.label, t.detail, t.selected) { actions.selectTrack(type, t); close() }
            }
        }
    }
}

@Composable
private fun QualityDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    DialogFrame("Qualität", close) {
        val sources = ui.qualities.any { it.key is com.hexotronic.fluxplayer.data.MediaEntry }
        if (!sources) {
            val now = ui.qualityNow.takeIf { it > 0 }?.let { " – gerade ${com.hexotronic.fluxplayer.player.Quality.short(it)}" } ?: ""
            RadioRow("Automatisch", "Passt sich der Verbindung an$now", ui.qualityAuto) { actions.selectQuality(null); close() }
        }
        ui.qualities.forEachIndexed { i, q ->
            RadioRow(q.label, q.detail, !ui.qualityAuto && ui.qualitySelected == i) { actions.selectQuality(q); close() }
        }
    }
}

@Composable
private fun SubtitleDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    val tracks = remember(ui.tracksVersion) { actions.tracks(C.TRACK_TYPE_TEXT) }
    DialogFrame("Untertitel", close) {
        RadioRow("Aus", null, tracks.none { it.selected }) { actions.selectTrack(C.TRACK_TYPE_TEXT, null) }
        tracks.forEach { t ->
            RadioRow(t.label, t.detail, t.selected) { actions.selectTrack(C.TRACK_TYPE_TEXT, t) }
        }
        Spacer(Modifier.size(4.dp))
        OutlinedButton(onClick = { actions.loadSubtitleFile() }, modifier = Modifier.fillMaxWidth()) {
            Text("Untertitel-Datei laden (SRT, VTT, ASS, TTML)…")
        }
        if (ui.subtitleDelaySupported) {
            SectionTitle("Verzögerung")
            ValueChips(
                ValueSpec("Untertitel-Verzögerung", -60_000.0, 60_000.0, 10.0, "ms"),
                listOf(-500.0 to "−500", -100.0 to "−100", 0.0 to "0", 100.0 to "+100", 500.0 to "+500"),
                ui.subtitleDelayMs.toDouble()
            ) { actions.setSubtitleDelay(it.toLong()) }
            Text(
                "Positiv = Untertitel später. Eigene Werte bis ±60 s. Farbe, Kontur und Position: Einstellungen → Untertitel.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.size(8.dp))
        ValueSlider(ValueSpec("Schriftgröße", 25.0, 400.0, 5.0, "%"), ui.subtitleScale * 100.0, 50.0, 250.0) {
            actions.setSubtitleScale((it / 100).toFloat())
        }
    }
}

private const val MIN_SPEED = 0.05f
private const val MAX_SPEED = 8f
private val SPEED_LOG_RANGE = ln(MAX_SPEED / MIN_SPEED)

private fun snapSpeed(v: Float): Float =
    if (v < 1f) (v * 100f).roundToInt() / 100f else (v * 20f).roundToInt() / 20f

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeedDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    DialogFrame("Wiedergabegeschwindigkeit", close) {
        Text(Format.speed(ui.speed), style = MaterialTheme.typography.headlineMedium, color = Accent)
        // logarithmischer Regler: feine Schritte im Zeitlupenbereich
        val pos = (ln(ui.speed.coerceIn(MIN_SPEED, MAX_SPEED) / MIN_SPEED) / SPEED_LOG_RANGE).toFloat()
        Slider(
            value = pos,
            onValueChange = { p ->
                actions.setSpeed(snapSpeed((MIN_SPEED * exp(p * SPEED_LOG_RANGE)).toFloat()).coerceIn(MIN_SPEED, MAX_SPEED))
            },
            valueRange = 0f..1f
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val step = if (ui.speed <= 1f) 0.05f else 0.25f
            OutlinedButton(onClick = { actions.setSpeed(snapSpeed((ui.speed - step).coerceAtLeast(MIN_SPEED))) }) { Text("−") }
            OutlinedButton(onClick = { actions.setSpeed(snapSpeed((ui.speed + step).coerceAtMost(MAX_SPEED))) }) { Text("+") }
            OutlinedButton(onClick = { actions.setSpeed(1f) }) { Text("1x") }
        }
        val slow = listOf(0.05f, 0.1f, 0.15f, 0.2f, 0.25f, 0.33f, 0.5f, 0.75f)
        val fast = listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f, 6f, 8f)
        SectionTitle("Zeitlupe")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            slow.forEach { s ->
                FilterChip(selected = abs(ui.speed - s) < 1e-4f, onClick = { actions.setSpeed(s) }, label = { Text(Format.speed(s)) })
            }
        }
        SectionTitle("Schneller")
        ValueChips(
            ValueSpec("Geschwindigkeit", MIN_SPEED.toDouble(), MAX_SPEED.toDouble(), 0.01, "×"),
            fast.map { it.toDouble() to Format.speed(it) },
            // Zeitlupen-Vorgaben gelten als „bekannt“ (kein Eigener-Wert-Chip markiert)
            if (slow.any { abs(it - ui.speed) < 1e-4f }) 1.0 else ui.speed.toDouble(),
            customLabel = { Format.speed(ui.speed) }
        ) { actions.setSpeed(it.toFloat()) }
        val hint = buildString {
            append("Unter 0,1x wird der Ton stummgeschaltet (Grenze der Audio-Engine). ")
            if (ui.frameGenMode.usesMotion) {
                append("Die Frame-Generierung füllt die Zeitlupe mit berechneten Zwischenbildern")
                if (ui.slowMoBoost) append(" – Zeitlupen-Boost aktiv")
                append(". ")
            } else {
                append("Tipp: Für flüssige Zeitlupe Frame-Generierung „Bewegungsinterpolation“ einschalten. ")
            }
            append("Eigene Werte von 0,05× bis 8×, z. B. 1,37×. Lange auf das Video drücken = vorübergehend ${Format.speed(ui.longPressSpeed)} (Einstellungen → Gesten).")
        }
        Text(
            hint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpscalerDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    DialogFrame("Upscaler", close) {
        SwitchRow(
            "Upscaler",
            if (ui.upscalerEnabled) "An – Videos werden hochgerechnet und geschärft" else "Aus – Bild wird nur von der GPU gefiltert",
            ui.upscalerEnabled
        ) { actions.setUpscalerEnabled(it) }

        SectionTitle("Steuerung")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = ui.upscalerAuto,
                enabled = ui.upscalerEnabled,
                onClick = { actions.setUpscalerAuto(true) },
                label = { Text("Automatisch") }
            )
            FilterChip(
                selected = !ui.upscalerAuto,
                enabled = ui.upscalerEnabled,
                onClick = { actions.setUpscalerAuto(false) },
                label = { Text("Selbst bestimmen") }
            )
        }
        if (ui.upscalerAuto) {
            Text(
                "Der Player misst auf deinem Gerät, wie lange jedes Modell pro Bild braucht, und nimmt das Beste, das ins " +
                    "Zeitbudget passt (Kantenadaptiv → KI S → KI M → KI VL). Ruckelt es, schaltet er selbst herunter.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
            Row(Modifier.fillMaxWidth().clickable { actions.setUpscaleAiFilm(!ui.upscaleAiFilm) }.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("KI auch bei Filmen & Spielen")
                    Text(
                        if (ui.upscaleAiFilm) "Deutlich schärfer; feine Naturtexturen (Kies, Laub) können leicht gemalt wirken"
                        else "KI nur bei Anime/Zeichentrick, sonst Kantenadaptiv (natürlicher, etwas weicher)",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = ui.upscaleAiFilm, onCheckedChange = { actions.setUpscaleAiFilm(it) }, enabled = ui.upscalerEnabled)
            }
            if (!ui.upscaleAiFilm) {
                SectionTitle("Inhalt")
                ContentChips(ui.upscaleContent, ui.upscalerEnabled) { actions.setUpscaleContent(it) }
            }
            val real = com.hexotronic.fluxplayer.data.UpscalerCatalog.autoRealFile(ui.customUpscalers)
            Text(
                if (real != null) "Filme & Spiele: ${com.hexotronic.fluxplayer.data.UpscalerCatalog.displayName(real)} (natürlicher als Anime4K), Anime: Anime4K"
                else "Tipp: „RAVU-Lite AR“ aus dem Katalog laden – dann nimmt die Automatik bei Filmen & Spielen dieses Realfilm-Modell (wirkt natürlicher als Anime4K).",
                style = MaterialTheme.typography.bodySmall,
                color = if (real != null) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
            OutlinedButton(onClick = { actions.openDialog(PlayerDialog.UPSCALER_CATALOG) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Text("Weitere Upscaler herunterladen…")
            }
        } else {
            SectionTitle("Modell")
            UpscalerMode.entries.filter { it.manual }.forEach { m ->
                RadioRow(m.label, m.description, ui.upscaler == m) {
                    if (!ui.upscalerEnabled) actions.setUpscalerEnabled(true)
                    actions.setUpscaler(m)
                }
            }
            SectionTitle("Eigene Upscaler")
            if (ui.customUpscalers.isEmpty()) {
                Text(
                    "Noch keine geladen. Im Katalog gibt es getestete Modelle zum Herunterladen (RAVU, NNEDI3, FSRCNNX, " +
                        "weitere Anime4K-Netze); eigene mpv-User-Shader (.glsl/.hook für MAIN oder LUMA) gehen auch.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ui.customUpscalers.forEach { name ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        val entry = com.hexotronic.fluxplayer.data.UpscalerCatalog.byFileName(name)
                        val sub = entry?.let { "Heruntergeladen · ${it.speedLabel} · Aufwand ${it.costLabel}" } ?: "Eigene Datei"
                        RadioRow(entry?.name ?: name, sub, ui.upscaler == UpscalerMode.CUSTOM && ui.customUpscaler == name) {
                            actions.selectCustomUpscaler(name)
                        }
                    }
                    IconButton(onClick = { actions.deleteCustomUpscaler(name) }) {
                        Icon(Icons.Rounded.Delete, "Entfernen")
                    }
                }
            }
            Button(onClick = { actions.openDialog(PlayerDialog.UPSCALER_CATALOG) }, modifier = Modifier.fillMaxWidth()) {
                Text("Weitere Upscaler herunterladen…")
            }
            OutlinedButton(onClick = { actions.loadCustomUpscaler() }, modifier = Modifier.fillMaxWidth()) {
                Text("Upscaler-Datei vom Gerät laden (.glsl)…")
            }
            SectionTitle("Hochrechnen auf")
            ValueChips(
                UPSCALE_SPEC,
                UpscaleFactor.entries.map { it.factor.toDouble() to if (it == UpscaleFactor.AUTO) "Auto (Display)" else it.label },
                ui.upscaleFactor.toDouble(),
                enabled = ui.upscalerEnabled
            ) { actions.setUpscaleFactor(it.toFloat()) }
            Text(
                "Eigene Faktoren von 1,1× bis 8× (z. B. 1,7×). Größer als das Display lohnt sich nur zum Hineinzoomen und für " +
                    "Schnappschüsse (max. 2560 px). KI-Modelle rechnen je Durchgang 2× – ab 3× laufen sie zweimal.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.size(8.dp))
        ValueSlider(ValueSpec("Schärfe", 0.0, 100.0, 1.0, "%"), (ui.sharpness * 100.0), enabled = ui.upscalerEnabled) {
            actions.setSharpness((it / 100).toFloat())
        }
        SwitchRow(
            "Zoom-Ausschnitt hochrechnen",
            "Beim Hineinzoomen nur den sichtbaren Teil bis 8× hochrechnen – schärfer und sparsamer",
            ui.zoomUpscale
        ) { actions.setZoomUpscale(it) }
        if (ui.upscalerEnabled && ui.upscaleInfo.isNotEmpty()) {
            Text("Aktuell: " + ui.upscaleInfo, style = MaterialTheme.typography.bodySmall, color = Accent)
        }
        DownscalerSection(ui, actions)
        Text(
            "Tipp: In der Leiste unten schaltet „Upscale“ per Tippen an/aus, langes Drücken öffnet diese Einstellungen. " +
                "KI-Modelle: Anime4K von bloc97 (MIT-Lizenz).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

/**
 * Live spiegeln: wahlweise nur das fertige Player-Bild (mit Frame-Generierung/Upscaler) oder direkt den ganzen
 * Handy-Bildschirm – dann auf Wunsch gleich mit Steuerung durch das andere Gerät.
 */
@Composable
private fun MirrorSection(ui: PlayerUiState, actions: PlayerActions, devices: List<com.hexotronic.fluxplayer.lan.LanDevice>) {
    val lm = com.hexotronic.fluxplayer.lan.LanManager
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { com.hexotronic.fluxplayer.data.Prefs(context) }
    var target by remember { mutableStateOf(prefs.mirrorTarget) }
    Text("Live spiegeln", style = MaterialTheme.typography.labelLarge, color = Accent, modifier = Modifier.padding(bottom = 4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = target == "player", onClick = { target = "player"; prefs.mirrorTarget = "player" }, label = { Text("▶ Nur Player-Bild") })
        FilterChip(selected = target == "screen", onClick = { target = "screen"; prefs.mirrorTarget = "screen" }, label = { Text("📱 Ganzer Bildschirm") })
    }
    if (target == "screen") {
        ScreenMirrorPart(devices)
        return
    }
    Text(
        "Zeigt das fertige Bild dieses Handys – mit Frame-Generierung, Upscaler und Zoom – live auf dem anderen Gerät (mit Ton).",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    val st = remember { prefs.streamSettings }
    TextButton(onClick = { com.hexotronic.fluxplayer.StreamSettingsActivity.open(context) }) {
        Text(
            "⚙ Übertragung: ${com.hexotronic.fluxplayer.lan.StreamSettings.PRESET_NAMES[st.preset]} · ${st.fps} fps · " +
                (if (st.resolution == 0) "Original" else "${st.resolution}p")
        )
    }
    val active = lm.mirrorTargets
    if (active.isNotEmpty()) {
        Text("● Spiegelt an ${active.joinToString()} · ${lm.mirrorClients} verbunden", color = Accent, modifier = Modifier.padding(top = 8.dp))
        // Info: Live-Werte der eigenen Spiegelung
        var showInfo by remember { mutableStateOf(false) }
        var info by remember { mutableStateOf(lm.mirrorInfo()) }
        if (showInfo) {
            androidx.compose.runtime.LaunchedEffect(Unit) {
                while (true) {
                    info = lm.mirrorInfo()
                    kotlinx.coroutines.delay(500)
                }
            }
        }
        TextButton(onClick = { showInfo = !showInfo }) { Text(if (showInfo) "ⓘ Info ausblenden" else "ⓘ Info") }
        if (showInfo) {
            for (g in info.orEmpty()) for (r in g.rows) {
                Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                    Text(r.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Text(r.value, style = MaterialTheme.typography.bodySmall, color = if (r.warn) androidx.compose.ui.graphics.Color(0xFFFFB74D) else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
    for (d in devices.filter { it.online && it.paired && it.name !in active }) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(d.name, modifier = Modifier.weight(1f))
            OutlinedButton(enabled = !ui.castBusy, onClick = { actions.startMirror(d.id) }) { Text(if (active.isEmpty()) "Spiegeln" else "Auch dort") }
        }
    }
    if (active.isNotEmpty()) {
        Button(onClick = { actions.stopMirror() }, modifier = Modifier.padding(top = 4.dp)) { Text("Spiegelung beenden") }
    }
}

/** „Ganzer Bildschirm“: Handy-Bildschirm (auch andere Apps) live zeigen, Steuerung standardmäßig erlaubt. */
@Composable
private fun ScreenMirrorPart(devices: List<com.hexotronic.fluxplayer.lan.LanDevice>) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { com.hexotronic.fluxplayer.data.Prefs(context) }
    val svc = com.hexotronic.fluxplayer.lan.FluxAccessibilityService
    var allowControl by remember { mutableStateOf(prefs.shareAllowControl) }
    var accessibility by remember { mutableStateOf(svc.isEnabled(context)) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            accessibility = svc.isEnabled(context)
            kotlinx.coroutines.delay(1500)
        }
    }
    Text(
        "Zeigt den ganzen Handy-Bildschirm – auch andere Apps – live auf dem anderen Gerät; mit Steuerung darf es hier tippen, wischen und schreiben.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    val share = com.hexotronic.fluxplayer.lan.ScreenShare.state
    if (share != null) {
        Text(
            "● Ganzer Bildschirm wird gespiegelt" + (if (share.from.isNotBlank()) " an ${share.from}" else "") +
                " · ${share.viewers} verbunden · " + if (share.control) "Steuerung erlaubt" else "nur ansehen",
            color = Accent,
            modifier = Modifier.padding(top = 8.dp)
        )
        Button(onClick = { com.hexotronic.fluxplayer.lan.ScreenShare.stop(context) }, modifier = Modifier.padding(top = 4.dp)) { Text("Spiegeln beenden") }
        return
    }
    Row(Modifier.fillMaxWidth().clickable { allowControl = !allowControl; prefs.shareAllowControl = allowControl }.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Steuerung erlauben")
            Text("Das andere Gerät darf dieses Handy bedienen", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = allowControl, onCheckedChange = { allowControl = it; prefs.shareAllowControl = it })
    }
    if (allowControl && !accessibility) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Für die Steuerung einmalig die Bedienungshilfe „FluxPlayer Fernsteuerung“ einschalten – sonst nur ansehen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { svc.openSettings(context) }) { Text("Einschalten") }
        }
    }
    val online = devices.filter { it.online && it.paired }
    if (online.isEmpty()) Text("Erst ein Gerät koppeln (Tab „Geräte“).", modifier = Modifier.padding(top = 6.dp))
    for (d in online) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(d.name, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = {
                context.startActivity(com.hexotronic.fluxplayer.RemoteConsentActivity.share(context, d.id, d.name, allowControl && svc.isEnabled(context)))
            }) { Text(if (allowControl) "Spiegeln + Steuern" else "Spiegeln") }
        }
    }
}

/** Inhalt für die Upscaler-Automatik: erkennen, Film & Spiele oder Anime & Zeichentrick. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContentChips(current: String, enabled: Boolean = true, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((v, label) in listOf("auto" to "Automatisch erkennen", "film" to "Film & Spiele", "anime" to "Anime & Zeichentrick")) {
            FilterChip(selected = current == v, enabled = enabled, onClick = { onSelect(v) }, label = { Text(label) })
        }
    }
}

/** Video an ein gekoppeltes Gerät senden (FluxLink) und dort fernsteuern. */
@Composable
private fun CastDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    DialogFrame("An Gerät senden", close) {
        val r = ui.remote
        if (r != null) {
            Text("Läuft auf ${r.deviceName}", style = MaterialTheme.typography.titleMedium, color = Accent)
            Text(r.title.ifBlank { ui.title }, style = MaterialTheme.typography.bodyMedium)
            Text(
                when (r.state) { "playing" -> "Wiedergabe"; "paused" -> "Pausiert"; else -> "Wird gestartet…" } +
                    if (r.duration > 0) " · ${Format.time(r.position)} / ${Format.time(r.duration)}" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (r.duration > 0) {
                var drag by remember { mutableStateOf<Float?>(null) }
                Slider(
                    value = drag ?: (r.position.toFloat() / r.duration).coerceIn(0f, 1f),
                    onValueChange = { drag = it },
                    onValueChangeFinished = {
                        drag?.let { actions.remoteControl("seek", (it * r.duration).toLong()) }
                        drag = null
                    }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { actions.remoteControl("seek", (r.position - 10_000).coerceAtLeast(0)) }) { Text("−10 s") }
                Button(onClick = { actions.remoteControl("toggle") }) { Text(if (r.state == "playing") "Pause" else "Abspielen") }
                OutlinedButton(onClick = { actions.remoteControl("seek", r.position + 10_000) }) { Text("+10 s") }
            }
            Spacer(Modifier.size(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { actions.endRemote(takeBack = true) }) { Text("Hier weiterschauen") }
                TextButton(onClick = { actions.endRemote(takeBack = false) }) { Text("Dort beenden") }
            }
        } else {
            val devices = com.hexotronic.fluxplayer.lan.LanManager.devices
            MirrorSection(ui, actions, devices)
            Text("Video senden", style = MaterialTheme.typography.labelLarge, color = Accent, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
            Text(
                "Das Video läuft dann auf dem anderen Gerät weiter (ab der aktuellen Stelle); hier wird es zur Fernbedienung. " +
                    "Videos vom Handy werden dafür kurz im WLAN freigegeben.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (devices.none { it.online }) {
                Text(
                    "Keine Geräte gefunden. Öffne FluxPlayer für Windows im selben WLAN (oder füge den PC im Tab „Geräte“ per IP hinzu).",
                    modifier = Modifier.padding(top = 10.dp)
                )
            }
            for (d in devices) {
                var code by remember(d.id) { mutableStateOf("") }
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (d.platform == "android") Icons.Rounded.PhoneAndroid else Icons.Rounded.Computer,
                        null,
                        tint = if (d.online) Accent else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(d.name)
                        Text(
                            if (!d.online) "offline" else if (d.paired) "gekoppelt" else "Code von ${d.name} eingeben",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (d.online && d.paired) {
                        Button(enabled = !ui.castBusy, onClick = { actions.castTo(d.id) }) { Text("Senden") }
                    }
                }
                if (d.online && !d.paired) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = code,
                            onValueChange = { v -> code = v.filter { it.isDigit() }.take(6) },
                            singleLine = true,
                            label = { Text("Code") },
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.size(8.dp))
                        Button(enabled = code.length == 6 && !ui.castBusy, onClick = { actions.pairAndCast(d.id, code) }) { Text("Koppeln & senden") }
                    }
                }
            }
        }
        ui.castMessage?.let {
            Text(it, color = if (it.startsWith("✓")) Accent else MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

/** Downscaler: Render-Auflösung und Verkleinern auf Anzeigegröße – spart GPU-Leistung und Akku. */
@Composable
private fun DownscalerSection(ui: PlayerUiState, actions: PlayerActions) {
    SectionTitle("Downscaler – Ressourcen sparen")
    Text("Render-Auflösung", style = MaterialTheme.typography.bodyMedium)
    ValueChips(ValueSpec("Render-Auflösung", 25.0, 100.0, 1.0, "%"), RENDER_SCALES.map { it.toDouble() to "$it %" }, ui.renderScale.toDouble()) {
        actions.setRenderScale(it.roundToInt())
    }
    Text(
        "Unter 100 % rechnen Frame-Generierung und Upscaler auf weniger Pixeln; Android skaliert das Bild am Ende " +
            "hoch. 75 % spart fast die Hälfte, Bedienelemente und Untertitel bleiben scharf.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    SwitchRow(
        "Auf Anzeigegröße verkleinern",
        "Videos, die größer sind als ihre Anzeige (Hochformat, Bild-in-Bild, 4K), vorab verkleinern",
        ui.downscaleToDisplay
    ) { actions.setDownscaleToDisplay(it) }
}

val RENDER_SCALES = listOf(100, 85, 75, 66, 50)
val UPSCALE_SPEC = ValueSpec("Hochrechnen auf", 1.1, 8.0, 0.05, "×")
val FPS_SPEC = ValueSpec("Ziel-Bildrate", 10.0, 240.0, 1.0, "fps")

private val KNOWN_RATIOS = listOf(16f / 9 to "16:9", 4f / 3 to "4:3", 21f / 9 to "21:9", 16f / 10 to "16:10", 3f / 2 to "3:2", 5f / 4 to "5:4", 1f to "1:1", 9f / 16 to "9:16")

/** Seitenverhältnis lesbar: bekannte als „16:10“, sonst „2,39:1“. */
fun ratioLabel(v: Float): String =
    KNOWN_RATIOS.firstOrNull { abs(it.first - v) < 0.002f }?.second ?: (fmtValue((Math.round(v * 1000) / 1000.0)) + ":1")

/** Eigene Qualitätsstufe der Bewegungsschätzung: Feinheit, Suchreichweite, Suchradius, Rückwärtsfluss. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomMotionEditor(p: com.hexotronic.fluxplayer.data.MotionParams, onChange: (com.hexotronic.fluxplayer.data.MotionParams) -> Unit) {
    val mp = com.hexotronic.fluxplayer.data.MotionParams
    Column(Modifier.padding(start = 12.dp, bottom = 6.dp)) {
        Text("Feinheit des Bewegungsfelds", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1 to "1/2", 2 to "1/4", 3 to "1/8", 4 to "1/16").forEach { (v, l) ->
                FilterChip(selected = p.fineLod == v, onClick = { onChange(mp.custom(v, p.coarseLod, p.coarseRadius, p.bidirectional)) }, label = { Text(l) })
            }
        }
        Text("Suchreichweite (schnelle Bewegungen)", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(4 to "Mittel", 5 to "Weit", 6 to "Sehr weit", 7 to "Maximal").forEach { (v, l) ->
                FilterChip(selected = p.coarseLod == v, onClick = { onChange(mp.custom(p.fineLod, v, p.coarseRadius, p.bidirectional)) }, label = { Text(l) })
            }
        }
        Text("Suchradius der groben Stufe", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (3..8).forEach { v ->
                FilterChip(selected = p.coarseRadius == v, onClick = { onChange(mp.custom(p.fineLod, p.coarseLod, v, p.bidirectional)) }, label = { Text("$v") })
            }
        }
        SwitchRow("Rückwärtsfluss + Verdeckung", "Sauberer an Objekträndern, doppelte Rechenzeit", p.bidirectional) {
            onChange(mp.custom(p.fineLod, p.coarseLod, p.coarseRadius, it))
        }
    }
}

@Composable
private fun FrameGenDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    DialogFrame("Frame-Generierung", close) {
        Text(
            "Berechnet Zwischenbilder, damit Videos (z. B. 24/30 fps) flüssig mit der vollen Bildwiederholrate " +
                "deines Displays laufen.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SectionTitle("Modus")
        FrameGenMode.entries.forEach { m ->
            RadioRow(m.label, m.description, ui.frameGenMode == m) { actions.setFrameGenMode(m) }
        }
        SectionTitle("Qualität der Bewegungsschätzung")
        FrameGenQuality.entries.forEach { q ->
            RadioRow(q.label, q.description, ui.frameGenQuality == q) { actions.setFrameGenQuality(q) }
        }
        if (ui.frameGenQuality == FrameGenQuality.CUSTOM) CustomMotionEditor(ui.customMotion) { actions.setCustomMotion(it) }
        SwitchRow(
            "Zeitlupen-Boost",
            "In Zeitlupe automatisch stärker rechnen: ≤ 0,6× mindestens „Qualität“, ≤ 0,3× „Ultra“ " +
                "(Bilder kommen seltener – mehr GPU-Zeit pro Bild)",
            ui.slowMoBoost
        ) { actions.setSlowMoBoost(it) }
        SectionTitle("Artefakt-Schutz")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((v, l) in listOf(0 to "Aus", 1 to "Normal", 2 to "Stark")) FilterChip(selected = ui.artifactMask == v, onClick = { actions.setArtifactMask(v) }, label = { Text(l) })
        }
        Text(
            "An unsicheren Stellen (schnelle Bewegung, Verdeckungen) das nächste Originalbild statt einer Überblendung zeigen – keine Doppelkonturen/Schlieren, dort minimal weniger flüssig.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SwitchRow("Zeilensprung entfernen", "Alte Camcorder, DV, DVD, 1080i: Halbbilder erkennen und trennen statt Kammstreifen (wirkt nur, wenn Kämme gefunden werden).", ui.deinterlace) { actions.setDeinterlace(it) }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        SectionTitle("Ziel-Bildrate (Ausgabe)")
        ValueChips(
            FPS_SPEC,
            FrameGenFps.entries.filter { it.fps <= 0 || it.fps <= ui.displayMaxHz + 1f }.map {
                it.fps.toDouble() to when (it) {
                    FrameGenFps.SYSTEM -> "System"
                    FrameGenFps.MAX -> "Max (${ui.displayMaxHz.roundToInt()} Hz)"
                    else -> "${it.fps}"
                }
            },
            ui.frameGenFps.toDouble()
        ) { actions.setFrameGenFps(it.roundToInt()) }
        Text(
            when {
                ui.frameGenFps < 0 -> "Das Display bleibt, wie das System es einstellt (aktuell ${ui.displayHz.roundToInt()} Hz)."
                ui.frameGenFps == 0 -> "Display auf maximale Bildwiederholrate – flüssigstes Bild, höchster Verbrauch."
                else -> "Ausgabe mit ${ui.frameGenFps} fps (Display ${ui.displayHz.roundToInt()} Hz). Eigene Werte z. B. 72 oder 96. " +
                    "Niedrigere Werte sparen Akku; ideal ist ein Vielfaches der Video-fps (z. B. 48/72/96/120 bei 24-fps-Filmen)."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        DownscalerSection(ui, actions)
        SwitchRow("Statistik einblenden", "Quell-/Ausgabe-fps und Anteil generierter Bilder", ui.showStats) { actions.setShowStats(it) }
        ui.stats?.let { s ->
            if (s.sourceFps > 0) {
                Text(
                    String.format(
                        Locale.GERMANY, "Aktuell: %.1f fps Quelle → %.0f fps Ausgabe (%d %% generiert)",
                        s.sourceFps, s.outputFps, s.generatedPercent
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = Accent
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ZoomDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    DialogFrame("Zoom & Seitenverhältnis", close) {
        SectionTitle("Seitenverhältnis")
        var ratioEdit by remember { mutableStateOf(false) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AspectMode.entries.filter { it != AspectMode.CUSTOM }.forEach { m ->
                FilterChip(selected = ui.aspect == m, onClick = { actions.setAspect(m) }, label = { Text(m.label) })
            }
            FilterChip(
                selected = ui.aspect == AspectMode.CUSTOM,
                onClick = { ratioEdit = true },
                label = { Text(if (ui.aspect == AspectMode.CUSTOM) "✎ " + ratioLabel(ui.customAspect) else "✎ Eigenes…") }
            )
        }
        if (ratioEdit) {
            CustomValueDialog(
                ValueSpec("Eigenes Seitenverhältnis", 0.2, 5.0, 0.0),
                ui.customAspect.toDouble(),
                parse = { com.hexotronic.fluxplayer.ui.theme.ThemeSpec.parseRatio(it) },
                hint = "z. B. 2,39:1 · 16:10 · 1,9 (zwischen 0,2 und 5)",
                initialText = ratioLabel(ui.customAspect),
                onDismiss = { ratioEdit = false }
            ) { actions.setCustomAspect(it.toFloat()); ratioEdit = false }
        }
        Spacer(Modifier.size(8.dp))
        ValueSlider(ValueSpec("Zoom", 25.0, 1000.0, 1.0, "%"), ui.zoomPercent.toDouble(), 25.0, 400.0) {
            actions.setZoomPercent(it.roundToInt())
        }
        ValueChips(ValueSpec("Zoom", 25.0, 1000.0, 1.0, "%"), listOf(50, 100, 125, 150, 200, 300).map { it.toDouble() to "$it %" }, ui.zoomPercent.toDouble()) {
            actions.setZoomPercent(it.roundToInt())
        }
        Spacer(Modifier.size(8.dp))
        OutlinedButton(onClick = { actions.resetZoom() }) { Text("Zoom zurücksetzen") }
        Text(
            "Mit zwei Fingern zoomen (bis 1000 %) und verschieben. Gezoomt verschiebt auch ein Finger das Bild.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

@Composable
private fun AdjustDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    val a = ui.adjustments
    fun set(i: Int, v: Float) {
        val n = a.copyOf()
        n[i] = v
        actions.setAdjustments(n)
    }
    DialogFrame("Bildeinstellungen", close) {
        SectionTitle(String.format(Locale.GERMANY, "Helligkeit: %+.2f", a[0]))
        Slider(value = a[0], onValueChange = { set(0, (it * 100).roundToInt() / 100f) }, valueRange = -0.5f..0.5f)
        SectionTitle(String.format(Locale.GERMANY, "Kontrast: %.2f", a[1]))
        Slider(value = a[1], onValueChange = { set(1, (it * 100).roundToInt() / 100f) }, valueRange = 0.5f..2f)
        SectionTitle(String.format(Locale.GERMANY, "Sättigung: %.2f", a[2]))
        Slider(value = a[2], onValueChange = { set(2, (it * 100).roundToInt() / 100f) }, valueRange = 0f..2.5f)
        SectionTitle(String.format(Locale.GERMANY, "Gamma: %.2f", a[3]))
        Slider(value = a[3], onValueChange = { set(3, (it * 100).roundToInt() / 100f) }, valueRange = 0.4f..2.5f)
        OutlinedButton(onClick = { actions.setAdjustments(floatArrayOf(0f, 1f, 1f, 1f)) }) { Text("Zurücksetzen") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EqualizerDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    val fx = actions.audioEffects()
    var enabled by remember { mutableStateOf(fx.enabled) }
    var preset by remember { mutableIntStateOf(fx.currentPreset()) }
    var levels by remember { mutableStateOf(fx.bandLevels()) }
    var boost by remember { mutableFloatStateOf(ui.boostPercent.toFloat()) }
    val presets = remember { fx.presets() }
    val (minL, maxL) = remember { fx.levelRange() }
    LaunchedEffect(preset) { levels = fx.bandLevels() }
    DialogFrame("Equalizer, Nachtmodus & Boost", close) {
        if (!fx.available) {
            Text("Der Equalizer ist auf diesem Gerät für diese Wiedergabe nicht verfügbar.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            SwitchRow("Equalizer aktiv", null, enabled) {
                enabled = it
                fx.enabled = it
            }
            if (presets.isNotEmpty()) {
                SectionTitle("Voreinstellungen")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    presets.forEachIndexed { i, name ->
                        FilterChip(selected = preset == i, onClick = {
                            fx.usePreset(i)
                            preset = i
                            levels = fx.bandLevels()
                        }, label = { Text(name) })
                    }
                }
            }
            SectionTitle("Bänder")
            levels.forEachIndexed { band, level ->
                val hz = fx.centerFrequencyHz(band)
                val label = if (hz >= 1000) String.format(Locale.GERMANY, "%.1f kHz", hz / 1000f) else "$hz Hz"
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, modifier = Modifier.width(76.dp), style = MaterialTheme.typography.bodySmall)
                    Slider(
                        value = level.toFloat(),
                        onValueChange = { v ->
                            fx.setBandLevel(band, v.roundToInt())
                            preset = -1
                            levels = levels.toMutableList().also { it[band] = v.roundToInt() }
                        },
                        valueRange = minL.toFloat()..maxL.toFloat(),
                        modifier = Modifier.weight(1f)
                    )
                    Text(String.format(Locale.GERMANY, "%+.1f dB", level / 100f), modifier = Modifier.width(64.dp),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        SectionTitle("Nachtmodus")
        if (fx.nightModeSupported) {
            SwitchRow(
                "Nachtmodus (Dynamik angleichen)",
                "Leise Dialoge lauter, Explosionen und Musik leiser – für Kopfhörer oder spät abends.",
                ui.nightMode
            ) { actions.setNightMode(it) }
        } else {
            Text("Ab Android 9 verfügbar.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SwitchRow(
            "Lautstärke angleichen",
            "Leise und laute Videos (auch laute Werbung oder Musik) auf ähnliche Lautstärke bringen – passt sich in wenigen Sekunden an.",
            ui.normalize
        ) { actions.setNormalize(it) }
        SectionTitle("Dialog verstärken")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            com.hexotronic.fluxplayer.player.DialogBoost.LEVELS.forEach { lv ->
                FilterChip(selected = ui.dialogBoost == lv.id, onClick = { actions.setDialog(lv.id) }, label = { Text(lv.label) })
            }
        }
        Text("Stimmen im Sprachbereich anheben, Musik und Effekte an den Seiten leiser – gut bei leisen Dialogen.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AudioDelaySection(ui, actions)
        SectionTitle("Lautstärke-Boost: ${boost.roundToInt()} %")
        Slider(
            value = boost,
            onValueChange = {
                boost = ((it / 5f).roundToInt() * 5).toFloat()
                actions.setBoost(boost.roundToInt())
            },
            valueRange = 100f..200f
        )
        Text("Achtung: Hohe Verstärkung kann verzerren und Lautsprecher belasten.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Ton-Versatz für das aktuelle Ausgabegerät (Bluetooth-Kopfhörer: Ton kommt später -> nach links) */
@Composable
internal fun AudioDelaySection(ui: PlayerUiState, actions: PlayerActions) {
    val d = ui.audioDelay
    SectionTitle("Ton-Versatz: " + (if (d > 0) "+" else "") + "$d ms")
    Text(
        "Ausgabegerät: " + ui.audioDevice.ifEmpty { "nicht erkannt" } +
            (if (ui.audioDevice.isNotEmpty()) (if (ui.audioDelayOwn) " – eigener Versatz gemerkt" else " – wird für dieses Gerät gemerkt") else ""),
        style = MaterialTheme.typography.bodySmall
    )
    Slider(
        value = d.toFloat(),
        onValueChange = { actions.setAudioDelay(((it / 10f).roundToInt() * 10)) },
        valueRange = -800f..800f
    )
    Text("Negativ = Ton früher (dafür wird das Bild verzögert) – Bluetooth-Kopfhörer brauchen meist −150 bis −300 ms. Positiv = Ton später.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(-250, -150, 0).forEach { v -> AssistChip(onClick = { actions.setAudioDelay(v) }, label = { Text(if (v == 0) "0" else "$v ms") }) }
        if (ui.audioDelayOwn) TextButton(onClick = { actions.resetAudioDelay() }) { Text("Zurücksetzen") }
    }
}

@Composable
private fun SleepDialog(actions: PlayerActions, close: () -> Unit) {
    DialogFrame("Sleep-Timer", close) {
        val options = listOf(0 to "Aus", 5 to "5 Minuten", 15 to "15 Minuten", 30 to "30 Minuten", 45 to "45 Minuten",
            60 to "1 Stunde", 90 to "1,5 Stunden", 120 to "2 Stunden", -1 to "Am Ende des Videos")
        options.forEach { (min, label) ->
            Text(
                label,
                modifier = Modifier.fillMaxWidth().clickable { actions.setSleepTimer(min); close() }.padding(vertical = 12.dp)
            )
        }
    }
}

@Composable
private fun PlaylistDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (ui.currentIndex - 2).coerceAtLeast(0))
    DialogFrame("Playlist (${ui.playlist.size})", close, scroll = false) {
        LazyColumn(state = state, modifier = Modifier.heightIn(max = 480.dp)) {
            itemsIndexed(ui.playlist) { i, title ->
                val current = i == ui.currentIndex
                Row(
                    Modifier.fillMaxWidth().clickable { actions.playIndex(i); close() }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${i + 1}", modifier = Modifier.width(44.dp), color = if (current) Accent else MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = if (current) Accent else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

@Composable
private fun InfoDialog(actions: PlayerActions, close: () -> Unit) {
    val info = remember { actions.mediaInfo() }
    DialogFrame("Medieninformationen", close) {
        info.forEach { (k, v) ->
            if (v.isEmpty()) {
                SectionTitle(k)
            } else {
                Row(Modifier.padding(vertical = 3.dp)) {
                    Text(k, modifier = Modifier.width(130.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                    Text(v, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun ChaptersDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (ui.chapterIndex - 2).coerceAtLeast(0))
    DialogFrame("Kapitel (${ui.chapters.size})", close, scroll = false) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
            OutlinedButton(onClick = { actions.chapterNav(-1) }) { Text("‹ Vorheriges") }
            OutlinedButton(onClick = { actions.chapterNav(1) }, enabled = ui.chapterIndex < ui.chapters.lastIndex) { Text("Nächstes ›") }
        }
        LazyColumn(state = state, modifier = Modifier.heightIn(max = 460.dp)) {
            itemsIndexed(ui.chapters) { i, c ->
                val current = i == ui.chapterIndex
                Row(
                    Modifier.fillMaxWidth().clickable { actions.seekTo(c.startMs); close() }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(Format.time(c.startMs), modifier = Modifier.width(72.dp), style = MaterialTheme.typography.bodySmall,
                        color = if (current) Accent else MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(c.title, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        color = if (current) Accent else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal)
                    ChapterReader.skipKind(c.title)?.let { k ->
                        Text(if (k == ChapterReader.Skip.INTRO) "Intro" else "Abspann", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun BookmarksDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    var editing by remember { mutableStateOf<Long?>(null) }
    var text by remember { mutableStateOf("") }
    DialogFrame("Lesezeichen", close, scroll = false) {
        FilledTonalButton(onClick = { actions.addBookmark() }) {
            Icon(Icons.Rounded.BookmarkAdd, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Hier setzen (${Format.time(ui.position)})")
        }
        if (ui.bookmarks.isEmpty()) {
            Text(
                "Markiere Lieblingsszenen oder Stellen zum Weiterschauen. Sie bleiben für dieses Video gespeichert und erscheinen gelb auf der Zeitleiste.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp)
            )
        }
        LazyColumn(Modifier.heightIn(max = 460.dp).padding(top = 6.dp)) {
            itemsIndexed(ui.bookmarks, key = { _, b -> b.ms }) { _, b ->
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = editing != b.ms) { actions.seekTo(b.ms); close() }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.width(96.dp).height(54.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center
                    ) {
                        val img = ui.bookmarkThumbs[b.ms]
                        if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        else Icon(Icons.Rounded.Bookmark, null, tint = Color(0xFFFFD34D))
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        if (editing == b.ms) {
                            OutlinedTextField(
                                value = text, onValueChange = { text = it.take(80) }, singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { actions.renameBookmark(b.ms, text); editing = null })
                            )
                        } else {
                            Text(b.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text(Format.time(b.ms), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (editing == b.ms) {
                        TextButton(onClick = { actions.renameBookmark(b.ms, text); editing = null }) { Text("OK") }
                    } else {
                        IconButton(onClick = { editing = b.ms; text = b.name }) { Icon(Icons.Rounded.Edit, "Umbenennen") }
                        IconButton(onClick = { actions.removeBookmark(b.ms) }) { Icon(Icons.Rounded.Delete, "Löschen") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ClipPoint(label: String, ms: Long, enabled: Boolean, edge: String, onEdge: () -> Unit, onNudge: (Long) -> Unit, onHere: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(84.dp)) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = Accent)
            Text(Format.time(ms), style = MaterialTheme.typography.titleMedium)
        }
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { onNudge(-1000) }, enabled = enabled, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("−1 s") }
            OutlinedButton(onClick = { onNudge(1000) }, enabled = enabled, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("+1 s") }
            FilledTonalButton(onClick = onHere, enabled = enabled, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Hier") }
            TextButton(onClick = onEdge, enabled = enabled) { Text(edge) }
        }
    }
}

@Composable
private fun ClipDialog(ui: PlayerUiState, actions: PlayerActions, close: () -> Unit) {
    val busy = ui.clipProgress != null
    val start = ui.clipStart
    val end = ui.clipEnd
    DialogFrame("Ausschnitt speichern", close) {
        Text(
            "Speichert einen Teil als eigene Datei – ohne Umwandeln, in Originalqualität und in wenigen Sekunden. " +
                "„Hier“ übernimmt die aktuelle Stelle im Video.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        ClipPoint("Von", start, !busy, "Anfang", { actions.clipSet(0, end) }, { d -> actions.clipSet(start + d, end) }) {
            actions.clipSet(ui.position, if (end > ui.position) end else ui.position + 30_000)
        }
        ClipPoint("Bis", end, !busy, "Ende", { actions.clipSet(start, ui.duration) }, { d -> actions.clipSet(start, end + d) }) {
            actions.clipSet(if (start < ui.position) start else (ui.position - 30_000).coerceAtLeast(0), ui.position)
        }
        Text(
            "Länge: " + Format.time((end - start).coerceAtLeast(0)),
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp)
        )
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Nur Ton")
                Text(
                    "z. B. ein Lied oder eine Hörbuch-Stelle – landet unter Musik/FluxPlayer",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = ui.clipAudioOnly, onCheckedChange = { actions.clipAudioOnly(it) }, enabled = !busy)
        }
        ui.clipInfo?.let {
            Text("Format: $it (unverändert übernommen)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
        }
        if (!ui.clipAudioOnly && ui.clipError == null) Text(
            "Der Anfang rückt auf das Schlüsselbild davor (meist höchstens 1–2 Sekunden früher).",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        ui.clipNotes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = Color(0xFFFFB74D), modifier = Modifier.padding(top = 4.dp)) }
        ui.clipError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp)) }
        Spacer(Modifier.height(10.dp))
        when {
            busy -> {
                val p = ui.clipProgress ?: 0f
                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth(), color = Accent)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Speichere … ${(p * 100).roundToInt()} %", modifier = Modifier.weight(1f))
                    TextButton(onClick = { actions.clipCancel() }) { Text("Abbrechen") }
                }
            }
            ui.clipDone != null -> {
                Text(ui.clipDone ?: "", color = Accent)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    if (ui.clipCanShare) FilledTonalButton(onClick = { actions.clipShare() }) {
                        Icon(Icons.Rounded.Share, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Teilen")
                    }
                    TextButton(onClick = { actions.clipOpen() }) { Text("Weiteren Ausschnitt") }
                }
            }
            else -> Button(onClick = { actions.clipSave() }, enabled = ui.clipError == null && end > start) {
                Icon(Icons.Rounded.ContentCut, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Speichern")
            }
        }
    }
}
