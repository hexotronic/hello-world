package com.hexotronic.fluxplayer.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.Toc
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hexotronic.fluxplayer.data.FrameGenMode
import com.hexotronic.fluxplayer.player.ChapterReader
import com.hexotronic.fluxplayer.ui.theme.Accent
import com.hexotronic.fluxplayer.util.Format
import java.util.Locale

@Composable
fun PlayerOverlay(ui: PlayerUiState, actions: PlayerActions) {
    Box(Modifier.fillMaxSize()) {
        if (ui.showStats && !ui.inPip) StatsPanel(ui, Modifier.align(Alignment.TopStart))

        if (ui.buffering && ui.error == null && ui.vpnWait == null && !ui.inPip) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(56.dp), color = Accent, strokeWidth = 4.dp)
        }

        PartyLayer(ui)

        ui.feedback?.let { FeedbackPill(it, Modifier.align(Alignment.Center)) }

        if (!ui.inPip && !ui.locked && ui.error == null && ui.vpnWait == null) {
            val bottom = if (ui.controlsVisible) 116.dp else 36.dp
            val edge = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            ui.skip?.let { SkipButton(ui, it, actions, Modifier.align(Alignment.BottomEnd).then(edge).padding(end = 20.dp, bottom = bottom)) }
            ui.upNext?.let { UpNextCardView(it, actions, Modifier.align(Alignment.BottomEnd).then(edge).padding(start = 20.dp, end = 20.dp, bottom = bottom)) }
            ui.resumedAt?.let { ResumePill(it, actions, Modifier.align(Alignment.BottomStart).then(edge).padding(start = 20.dp, bottom = bottom)) }
        }

        if (!ui.inPip) {
            AnimatedVisibility(
                visible = ui.controlsVisible && !ui.locked,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize()
            ) {
                Controls(ui, actions)
            }
            if (ui.locked && ui.controlsVisible) {
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .padding(start = 24.dp)
                ) {
                    RoundIcon(Icons.Rounded.Lock, "Entsperren", 56.dp) { actions.toggleLock() }
                }
            }
        }

        ui.loadingMessage?.let { msg ->
            Surface(
                Modifier.align(Alignment.Center).widthIn(max = 420.dp).padding(24.dp),
                shape = RoundedCornerShape(20.dp),
                color = Color.Black.copy(alpha = 0.75f)
            ) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(28.dp), color = Accent, strokeWidth = 3.dp)
                    Spacer(Modifier.width(16.dp))
                    Text(msg, color = Color.White)
                }
            }
        }

        ui.error?.let { err -> ErrorCard(err, ui.errorVlc, actions, Modifier.align(Alignment.Center)) }
        if (ui.error == null) ui.vpnWait?.let { msg -> VpnWaitCard(msg, actions, Modifier.align(Alignment.Center)) }

        PlayerDialogs(ui, actions)
    }
}

@Composable
private fun Controls(ui: PlayerUiState, actions: PlayerActions) {
    Box(Modifier.fillMaxSize()) {
        // ---------------------------------------------------------- oben: Titel, Zusatzzeile, Senden / Bild-in-Bild / Schnellmenü
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = (0.75f * ui.controlsScrim / 60f).coerceIn(0f, 0.95f)), Color.Transparent)))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { actions.close() }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        ui.title,
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        modifier = Modifier.basicMarquee()
                    )
                    val sub = buildList {
                        if (ui.playlist.size > 1) add("${ui.currentIndex + 1} von ${ui.playlist.size}")
                        val wh = ui.videoSize.substringBefore(' ').split('×').mapNotNull { it.toIntOrNull() }
                        if (wh.size == 2) Format.resolution(wh[0], wh[1]).takeIf { it.isNotEmpty() }?.let { add(it) }
                        if (ui.isLive) add("Live")
                        ui.chapters.getOrNull(ui.chapterIndex)?.let { add(it.title) }
                    }
                    if (sub.isNotEmpty()) Text(sub.joinToString(" · "), color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1)
                }
                IconButton(onClick = { actions.openDialog(PlayerDialog.CAST) }) {
                    Icon(Icons.Rounded.Cast, "An Gerät senden", tint = if (ui.remote != null) Accent else Color.White)
                }
                if (com.hexotronic.fluxplayer.party.Party.active) {
                    IconButton(onClick = { actions.openDialog(PlayerDialog.PARTY) }) {
                        Icon(Icons.Rounded.Groups, "Gemeinsam schauen", tint = Accent)
                    }
                }
                IconButton(onClick = { actions.enterPip() }) {
                    Icon(Icons.Rounded.PictureInPictureAlt, "Bild-in-Bild", tint = Color.White)
                }
                IconButton(onClick = { actions.openDialog(PlayerDialog.MENU) }) {
                    Icon(Icons.Rounded.Tune, "Schnellmenü", tint = Color.White)
                }
            }
            val badges = buildList {
                ui.vpnBadge?.let { add(it) }
                com.hexotronic.fluxplayer.party.Party.view?.let { v ->
                    add((if (v.role == com.hexotronic.fluxplayer.party.Party.Role.HOST) "Runde" else "Bei ${v.hostName}") +
                        " · ${v.members.count { it.online }} dabei")
                }
                if (ui.slowMoMuted) add("Ton stumm (unter 0,1x)")
                ui.stats?.let { if (it.boosted) add("Zeitlupen-Boost: " + it.qualityLabel) }
                if (ui.abStart != null) add(if (ui.abEnd != null) "A-B aktiv" else "A gesetzt")
                ui.sleepEndsAt?.let { add("Schlaf-Timer " + Format.time((it - System.currentTimeMillis()).coerceAtLeast(0))) }
                if (ui.sleepAtEnd) add("Schlaf-Timer: Videoende")
                if (ui.zoomPercent != 100) add("Zoom ${ui.zoomPercent} %")
                if (ui.nightMode) add("Nachtmodus")
            }
            if (badges.isNotEmpty()) {
                Row(Modifier.padding(start = 56.dp, top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    badges.forEach { Badge(it) }
                }
            }
        }

        // ---------------------------------------------------------- Mitte: Wiedergabe, in der Pause Bild für Bild
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                if (ui.playlist.size > 1) RoundIcon(Icons.Rounded.SkipPrevious, "Vorheriges Video", 48.dp) { actions.previous() }
                if (ui.seekable) RoundIcon(Icons.Rounded.FastRewind, "Zurückspulen", 52.dp) { actions.seekBy(-ui.seekStepSeconds * 1000L) }
                val playIcon = when {
                    ui.ended -> Icons.Rounded.Replay
                    ui.isPlaying -> Icons.Rounded.Pause
                    else -> Icons.Rounded.PlayArrow
                }
                RoundIcon(playIcon, "Wiedergabe", 76.dp, highlight = true) { actions.togglePlay() }
                if (ui.seekable) RoundIcon(Icons.Rounded.FastForward, "Vorspulen", 52.dp) { actions.seekBy(ui.seekStepSeconds * 1000L) }
                if (ui.playlist.size > 1) RoundIcon(Icons.Rounded.SkipNext, "Nächstes Video", 48.dp) { actions.next() }
            }
            if (!ui.isPlaying && ui.seekable && !ui.ended && ui.hasVideo) {
                Spacer(Modifier.size(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton("‹ Bild zurück") { actions.frameStep(-1) }
                    PillButton("Bild vor ›") { actions.frameStep(1) }
                }
            }
        }

        // ---------------------------------------------------------- unten: Zeitleiste, Bild-Schalter links, Spuren/Liste rechts
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = (0.8f * ui.controlsScrim / 60f).coerceIn(0f, 0.95f)))))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(horizontal = 12.dp, vertical = 4.dp)
        ) {
            SeekRow(ui, actions)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(onClick = { actions.toggleLock() }) {
                        Icon(Icons.Rounded.LockOpen, "Bedienung sperren", tint = Color.White)
                    }
                    Surface(
                        onClick = { actions.openDialog(PlayerDialog.SPEED) },
                        shape = RoundedCornerShape(50),
                        color = Color.White.copy(alpha = 0.12f)
                    ) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Speed, null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(Format.speed(ui.speed), color = Color.White, fontSize = 13.sp)
                        }
                    }
                    if (ui.qualities.size >= 2) QualityChip(ui) { actions.openDialog(PlayerDialog.QUALITY) }
                    FrameGenChip(ui) { actions.openDialog(PlayerDialog.FRAME_GEN) }
                    UpscalerToggle(ui, actions)
                }
                if (ui.chapters.isNotEmpty()) {
                    IconButton(onClick = { actions.openDialog(PlayerDialog.CHAPTERS) }) {
                        Icon(Icons.AutoMirrored.Rounded.Toc, "Kapitel", tint = Color.White)
                    }
                }
                IconButton(onClick = { actions.openDialog(PlayerDialog.SUBTITLES) }) {
                    Icon(Icons.Rounded.Subtitles, "Untertitel", tint = Color.White)
                }
                IconButton(onClick = { actions.openDialog(PlayerDialog.AUDIO) }) {
                    Icon(Icons.Rounded.Audiotrack, "Tonspur", tint = Color.White)
                }
                if (ui.playlist.size > 1) {
                    IconButton(onClick = { actions.openDialog(PlayerDialog.PLAYLIST) }) {
                        Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, "Wiedergabeliste", tint = Color.White)
                    }
                }
                IconButton(onClick = { actions.openDialog(PlayerDialog.ORIENTATION) }) {
                    Icon(Icons.Rounded.ScreenRotation, "Ausrichtung", tint = Color.White)
                }
            }
        }
    }
}

/** Qualitäts-Schnellwahl: „Auto · 720p“ bzw. „1080p“ */
@Composable
private fun QualityChip(ui: PlayerUiState, onClick: () -> Unit) {
    val q = com.hexotronic.fluxplayer.player.Quality
    val text = if (ui.qualityAuto) "Auto" + (ui.qualityNow.takeIf { it > 0 }?.let { " · " + q.short(it) } ?: "")
    else ui.qualities.getOrNull(ui.qualitySelected)?.let { q.short(it.height).takeIf { _ -> it.height > 0 } ?: it.label } ?: "Qualität"
    Surface(onClick = onClick, shape = RoundedCornerShape(50), color = Color.White.copy(alpha = 0.12f), modifier = Modifier.testTag("quality-chip")) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.HighQuality, "Qualität", tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(text, color = Color.White, fontSize = 13.sp)
        }
    }
}

@Composable
private fun PillButton(text: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(50), color = Color.Black.copy(alpha = 0.55f)) {
        Text(text, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp))
    }
}

@Composable
private fun SeekRow(ui: PlayerUiState, actions: PlayerActions) {
    var scrubbing by remember { mutableStateOf(false) }
    var scrubValue by remember { mutableFloatStateOf(0f) }
    val duration = ui.duration
    val shownPos = if (scrubbing) (scrubValue * duration).toLong() else ui.position
    // Vorschau beim Ziehen: Bild (lokale Dateien) und Zeit über dem Finger
    if (scrubbing && duration > 0) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(if (ui.previewImage != null) 118.dp else 34.dp)) {
            val bubbleW = if (ui.previewImage != null) 172.dp else 76.dp
            val trackStart = 72.dp
            val trackW = (maxWidth - trackStart * 2).coerceAtLeast(1.dp)
            val x = (trackStart + trackW * scrubValue - bubbleW / 2).coerceIn(0.dp, (maxWidth - bubbleW).coerceAtLeast(0.dp))
            Surface(
                Modifier.offset(x = x).width(bubbleW).align(Alignment.BottomStart),
                shape = RoundedCornerShape(10.dp),
                color = Color.Black.copy(alpha = 0.8f)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    ui.previewImage?.let { img ->
                        Image(img, null, contentScale = ContentScale.Crop,
                            modifier = Modifier.padding(4.dp).fillMaxWidth().height(88.dp).clip(RoundedCornerShape(7.dp)))
                    }
                    Text(Format.time(shownPos), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace, modifier = Modifier.padding(bottom = 4.dp, top = if (ui.previewImage == null) 4.dp else 0.dp))
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            Format.time(shownPos),
            color = Color.White,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            modifier = Modifier.widthIn(min = 56.dp)
        )
        if (ui.seekable && duration > 0) {
            val value = if (scrubbing) scrubValue else (ui.position.toFloat() / duration).coerceIn(0f, 1f)
            val sliderColors = SliderDefaults.colors(
                thumbColor = Accent,
                activeTrackColor = Accent,
                inactiveTrackColor = Color.White.copy(alpha = 0.25f)
            )
            Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                Slider(
                    value = value,
                    onValueChange = {
                        if (!scrubbing) {
                            scrubbing = true
                            actions.scrubStart()
                        }
                        scrubValue = it
                        actions.scrub((it * duration).toLong())
                    },
                    onValueChangeFinished = {
                        scrubbing = false
                        actions.scrubEnd((scrubValue * duration).toLong())
                    },
                    colors = sliderColors,
                    modifier = Modifier.fillMaxWidth()
                )
                // Marken über der Spur (die Spur ist um die halbe Griffbreite eingerückt)
                TimelineMarks(ui, duration, Modifier.matchParentSize().padding(horizontal = 2.dp))
            }
        } else {
            Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                if (ui.isLive) {
                    Surface(color = Color(0xFFE53935), shape = RoundedCornerShape(4.dp)) {
                        Text("LIVE", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                } else {
                    LinearProgressIndicator(
                        progress = { 0f },
                        modifier = Modifier.fillMaxWidth(),
                        color = Accent,
                        trackColor = Color.White.copy(alpha = 0.25f)
                    )
                }
            }
        }
        val right = when {
            duration <= 0 -> "--:--"
            ui.showRemaining -> "−" + Format.time((duration - shownPos).coerceAtLeast(0))
            else -> Format.time(duration)
        }
        Text(
            right,
            color = Color.White,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = 56.dp).clickable { actions.toggleRemainingTime() }
        )
    }
}

/** Kapitelgrenzen (dunkle Lücken), A-B-Bereich und Lesezeichen (gelb) auf der Zeitleiste */
@Composable
private fun TimelineMarks(ui: PlayerUiState, duration: Long, modifier: Modifier) {
    val chapters = ui.chapters
    val marks = ui.bookmarks
    val a = ui.abStart
    val b = ui.abEnd
    if (chapters.size < 2 && marks.isEmpty() && a == null) return
    Canvas(modifier) {
        val w = size.width
        val track = 16.dp.toPx() // Höhe der Spur (Material 3)
        val top = (size.height - track) / 2
        fun x(ms: Long) = (ms.toFloat() / duration).coerceIn(0f, 1f) * w
        if (a != null) {
            val x0 = x(a)
            val x1 = if (b != null) x(b) else x0 + 3.dp.toPx()
            drawRect(Color.White.copy(alpha = 0.35f), Offset(x0, top + track * 0.3f), Size((x1 - x0).coerceAtLeast(2f), track * 0.4f))
        }
        val gap = 3.dp.toPx()
        for (c in chapters.drop(1)) {
            if (c.startMs >= duration) continue
            drawRect(Color.Black.copy(alpha = 0.75f), Offset(x(c.startMs) - gap / 2, top), Size(gap, track))
        }
        val bw = 4.dp.toPx()
        val bh = track + 6.dp.toPx()
        for (m in marks) {
            drawRoundRect(Color(0xFFFFD34D), Offset(x(m.ms) - bw / 2, (size.height - bh) / 2), Size(bw, bh), CornerRadius(bw / 2))
        }
    }
}

/** „Intro überspringen“ / „Abspann überspringen“ / „Nächstes Video“ */
@Composable
private fun SkipButton(ui: PlayerUiState, kind: ChapterReader.Skip, actions: PlayerActions, modifier: Modifier) {
    val label = when {
        kind == ChapterReader.Skip.INTRO -> "Intro überspringen"
        ui.currentIndex + 1 < ui.playlist.size -> "Nächstes Video"
        else -> "Abspann überspringen"
    }
    Surface(onClick = { actions.skipChapter() }, shape = RoundedCornerShape(12.dp), color = Color.White.copy(alpha = 0.94f), modifier = modifier) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.SkipNext, null, tint = Color.Black, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text(label, color = Color.Black, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }
    }
}

/** Countdown „Nächstes Video in 7 s“ mit Titel, Fortschritt, „Jetzt ansehen“ und „Abbrechen“ */
@Composable
private fun UpNextCardView(card: UpNextCard, actions: PlayerActions, modifier: Modifier) {
    Surface(shape = RoundedCornerShape(14.dp), color = Color(0xEB141418), modifier = modifier.widthIn(max = 340.dp).testTag("upnext")) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text("Nächstes Video in ${card.seconds} s", color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
            if (card.title.isNotEmpty()) {
                Text(card.title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { card.progress }, color = Accent, trackColor = Color.White.copy(alpha = 0.2f),
                modifier = Modifier.fillMaxWidth().height(3.dp)
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { actions.upNextGo() }, colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.Black)) {
                    Icon(Icons.Rounded.SkipNext, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Jetzt ansehen")
                }
                OutlinedButton(onClick = { actions.upNextCancel() }) { Text("Abbrechen", color = Color.White) }
            }
        }
    }
}

/** „Fortgesetzt bei 12:34“ mit „Von vorne“ */
@Composable
private fun ResumePill(ms: Long, actions: PlayerActions, modifier: Modifier) {
    Surface(shape = RoundedCornerShape(12.dp), color = Color.Black.copy(alpha = 0.78f), modifier = modifier) {
        Row(Modifier.padding(start = 14.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Fortgesetzt bei ${Format.time(ms)}", color = Color.White, fontSize = 14.sp)
            TextButton(onClick = { actions.resumeChoice(true) }) { Text("Von vorne", color = Accent, fontWeight = FontWeight.SemiBold) }
            IconButton(onClick = { actions.resumeChoice(false) }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Rounded.Close, "Ausblenden", tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun FrameGenChip(ui: PlayerUiState, onClick: () -> Unit) {
    val active = ui.frameGenMode != FrameGenMode.OFF
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (active) Accent.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.12f)
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.AutoAwesome, null, tint = if (active) MaterialTheme.colorScheme.onPrimary else Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            val label = when (ui.frameGenMode) {
                FrameGenMode.OFF -> "FG aus"
                FrameGenMode.BLEND -> "FG Blend"
                FrameGenMode.MOTION -> "FG " + if (ui.frameGenFps > 0) "${ui.frameGenFps} fps" else "${ui.displayHz.toInt()} Hz"
                FrameGenMode.MOTION_PRO -> "FG Pro " + if (ui.frameGenFps > 0) "${ui.frameGenFps} fps" else "${ui.displayHz.toInt()} Hz"
            }
            Text(label, color = if (active) MaterialTheme.colorScheme.onPrimary else Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Tippen = Upscaler an/aus, lange drücken = Einstellungen. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UpscalerToggle(ui: PlayerUiState, actions: PlayerActions) {
    val on = ui.upscalerEnabled
    Surface(
        shape = RoundedCornerShape(50),
        color = if (on) Accent.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.12f),
        modifier = Modifier.padding(horizontal = 4.dp)
    ) {
        Row(
            Modifier
                .combinedClickable(
                    onClick = { actions.setUpscalerEnabled(!on) },
                    onLongClick = { actions.openDialog(PlayerDialog.UPSCALER) }
                )
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.AutoFixHigh, null, tint = if (on) MaterialTheme.colorScheme.onPrimary else Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                when {
                    !on -> "Upscale aus"
                    ui.upscalerAuto -> "Upscale auto"
                    else -> "Upscale"
                },
                color = if (on) MaterialTheme.colorScheme.onPrimary else Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun Badge(text: String) {
    Surface(color = Color.White.copy(alpha = 0.14f), shape = RoundedCornerShape(6.dp)) {
        Text(text, color = Color.White, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

@Composable
fun RoundIcon(icon: ImageVector, description: String, size: androidx.compose.ui.unit.Dp, highlight: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (highlight) Accent.copy(alpha = 0.92f) else Color.Black.copy(alpha = 0.45f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, description, tint = if (highlight) MaterialTheme.colorScheme.onPrimary else Color.White, modifier = Modifier.size(size * 0.55f))
    }
}

@Composable
private fun FeedbackPill(fb: GestureFeedback, modifier: Modifier) {
    val icon = when (fb.kind) {
        FeedbackKind.SEEK_FORWARD -> Icons.Rounded.FastForward
        FeedbackKind.SEEK_BACK -> Icons.Rounded.FastRewind
        FeedbackKind.BRIGHTNESS -> Icons.Rounded.BrightnessMedium
        FeedbackKind.VOLUME -> Icons.AutoMirrored.Rounded.VolumeUp
        FeedbackKind.ZOOM -> Icons.Rounded.ZoomIn
        FeedbackKind.SPEED -> Icons.Rounded.Speed
        FeedbackKind.INFO -> Icons.Rounded.Info
    }
    Surface(modifier, shape = RoundedCornerShape(18.dp), color = Color.Black.copy(alpha = 0.7f)) {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = Accent, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(10.dp))
                Text(fb.text, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            }
            fb.progress?.let { p ->
                Spacer(Modifier.size(10.dp))
                LinearProgressIndicator(
                    progress = { p.coerceIn(0f, 1f) },
                    modifier = Modifier.width(180.dp),
                    color = if (p > 1f) Color(0xFFFF5252) else Accent,
                    trackColor = Color.White.copy(alpha = 0.2f)
                )
            }
        }
    }
}

@Composable
private fun StatsPanel(ui: PlayerUiState, modifier: Modifier) {
    val s = ui.stats
    Surface(
        modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Start))
            .padding(top = if (ui.controlsVisible) 84.dp else 12.dp, start = 12.dp),
        shape = RoundedCornerShape(10.dp),
        color = Color.Black.copy(alpha = 0.6f)
    ) {
        Column(Modifier.padding(10.dp)) {
            val lines = buildList {
                add("Quelle: " + if (s != null && s.sourceFps > 0) String.format(Locale.GERMANY, "%.2f fps", s.sourceFps) else "–")
                add("Ausgabe: " + if (s != null) String.format(Locale.GERMANY, "%.1f fps", s.outputFps) else "–")
                add("Display: " + String.format(Locale.GERMANY, "%.0f Hz", ui.displayHz) +
                    (if (ui.displayWantHz > 0f) String.format(Locale.GERMANY, " · angefordert %.0f", ui.displayWantHz) else " · System") +
                    (if (ui.displayRates.isNotEmpty()) " · möglich ${ui.displayRates}" else ""))
                add("Frame-Gen: " + (s?.activeMode ?: "–") + (s?.let { " · ${it.generatedPercent} % generiert" } ?: ""))
                if (s != null) add("Qualität: " + s.qualityLabel + (if (s.boosted) " (Zeitlupen-Boost)" else "") +
                    (if (s.bidirectional) " · bidirektional" else ""))
                if (s != null) add(String.format(Locale.GERMANY, "Upscaler: %s · %d×%d → %d×%d", s.upscaler,
                    s.sourceWidth, s.sourceHeight, s.frameWidth, s.frameHeight))
                if (s != null && s.deinterlacing) add("Zeilensprung: Halbbilder getrennt")
                if (s != null && s.latencyMs > 0) add("Zeitlupen-Puffer: ${s.latencyMs} ms")
                if (s != null) add("Puffer: ${s.frameWidth}×${s.frameHeight} · Fluss ${s.flowWidth}×${s.flowHeight}")
                if (s != null) add("Timing: " + if (s.timestampMode) "Zeitstempel" else "Ankunft (+1 Bild Latenz)")
                add("Video: " + ui.videoSize)
                ui.decoderName?.let { add("Decoder: $it") }
            }
            lines.forEach { Text(it, color = Color.White, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
        }
    }
}

/** „Web-Videos nur mit VPN“: Video startet, sobald das VPN verbunden ist */
@Composable
private fun VpnWaitCard(message: String, actions: PlayerActions, modifier: Modifier) {
    Surface(modifier.widthIn(max = 480.dp).padding(24.dp), shape = RoundedCornerShape(20.dp), color = Color(0xEE1B1D22)) {
        Column(Modifier.padding(22.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.GppMaybe, null, tint = Accent, modifier = Modifier.size(30.dp))
                Spacer(Modifier.width(10.dp))
                Text("Wartet auf VPN", color = Color.White, style = MaterialTheme.typography.titleLarge)
            }
            Spacer(Modifier.size(8.dp))
            Text(message, color = Color.White.copy(alpha = 0.85f))
            Spacer(Modifier.size(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { actions.openVpnSettings() }) { Text("VPN öffnen") }
                OutlinedButton(onClick = { actions.close() }) { Text("Schließen") }
            }
        }
    }
}

@Composable
private fun ErrorCard(message: String, vlc: Boolean, actions: PlayerActions, modifier: Modifier) {
    Surface(modifier.widthIn(max = 480.dp).padding(24.dp), shape = RoundedCornerShape(20.dp), color = Color(0xEE1B1D22)) {
        Column(Modifier.padding(22.dp)) {
            Text("Wiedergabe nicht möglich", color = Color.White, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.size(8.dp))
            Text(message, color = Color.White.copy(alpha = 0.85f), maxLines = 8, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.size(16.dp))
            if (vlc) {
                Button(onClick = { actions.openInVlc() }, modifier = Modifier.fillMaxWidth()) { Text("Mit VLC-Engine abspielen") }
                Spacer(Modifier.size(8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (vlc) OutlinedButton(onClick = { actions.retry() }) { Text("Erneut versuchen") }
                else Button(onClick = { actions.retry() }) { Text("Erneut versuchen") }
                OutlinedButton(onClick = { actions.close() }) { Text("Schließen") }
            }
        }
    }
}
