package com.hexotronic.fluxplayer.ui.player

import android.content.Intent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hexotronic.fluxplayer.party.Party
import com.hexotronic.fluxplayer.party.PartyProtocol
import com.hexotronic.fluxplayer.ui.theme.Accent
import kotlinx.coroutines.delay

private fun colorOf(id: String): Color = Color(android.graphics.Color.parseColor(PartyProtocol.colorFor(id)))

private fun platformLabel(p: String) = when (p) {
    "android" -> "Handy"
    "windows", "win32" -> "PC"
    "darwin" -> "Mac"
    "linux" -> "Linux"
    else -> ""
}

// ------------------------------------------------------------------------------ im Bild

/** Chat-Blasen, fliegende Reaktionen, Warte-Hinweis und kurze Meldungen über dem Video */
@Composable
fun PartyLayer(ui: PlayerUiState) {
    if (!Party.active || ui.inPip) return
    val edge = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom + WindowInsetsSides.Top))
    Box(Modifier.fillMaxSize().then(edge)) {
        val bottom = if (ui.controlsVisible) 150.dp else 48.dp
        if (Party.overlay) {
            Column(
                Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = bottom).widthIn(max = 340.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Party.bubbles.takeLast(4).forEach { b -> key(b.key) { ChatBubble(b.msg) } }
            }
            Box(Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = bottom).size(width = 120.dp, height = 260.dp)) {
                Party.flying.forEach { f -> key(f.key) { FlyingReaction(f) } }
            }
        }
        Column(Modifier.align(Alignment.TopCenter).padding(top = if (ui.controlsVisible) 84.dp else 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Party.waiting?.let { names ->
                Surface(shape = RoundedCornerShape(16.dp), color = Color.Black.copy(alpha = 0.72f)) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = Accent, strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            (if (names.isEmpty()) "Warte auf die anderen …" else "Warte auf " + names.joinToString(", ") + " …") +
                                if (Party.isHost) "  (Abspielen = nicht warten)" else "",
                            color = Color.White, fontSize = 13.sp
                        )
                    }
                }
                Spacer(Modifier.size(6.dp))
            }
            if (Party.offline) {
                Surface(shape = RoundedCornerShape(16.dp), color = Color(0xCC8A2A1A)) {
                    Text("Verbindung zum Gastgeber unterbrochen – verbinde neu …", color = Color.White, fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
                }
                Spacer(Modifier.size(6.dp))
            }
            val notice = Party.notice
            var shown by remember { mutableStateOf<Pair<String, Long>?>(null) }
            LaunchedEffect(notice) {
                shown = notice
                if (notice != null) {
                    delay(2600)
                    if (shown === notice) shown = null
                }
            }
            shown?.let { n ->
                Surface(shape = RoundedCornerShape(16.dp), color = Color.Black.copy(alpha = 0.7f)) {
                    Text(n.first, color = Color.White, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp).widthIn(max = 420.dp))
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(m: Party.ChatMsg) {
    val a = remember { Animatable(0f) }
    LaunchedEffect(Unit) { a.animateTo(1f, tween(220)) }
    Surface(shape = RoundedCornerShape(14.dp), color = Color.Black.copy(alpha = 0.62f), modifier = Modifier.alpha(a.value)) {
        val text = buildAnnotatedString {
            if (m.system) {
                withStyle(SpanStyle(color = Color.White.copy(alpha = 0.75f))) { append(m.text) }
            } else {
                withStyle(SpanStyle(color = colorOf(m.from), fontWeight = FontWeight.SemiBold)) { append(m.name) }
                append("  ")
                withStyle(SpanStyle(color = Color.White)) { append(m.text) }
            }
        }
        Text(text, fontSize = 14.sp, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp))
    }
}

@Composable
private fun BoxScope.FlyingReaction(f: Party.Flying) {
    val t = remember { Animatable(0f) }
    LaunchedEffect(Unit) { t.animateTo(1f, tween(3300, easing = LinearEasing)) }
    val p = t.value
    val alpha = when {
        p < 0.1f -> p / 0.1f
        p > 0.75f -> (1f - p) / 0.25f
        else -> 1f
    }
    val wobble = kotlin.math.sin(p * 9f) * 8f
    Column(
        Modifier.align(Alignment.BottomEnd).offset(x = (-(f.x * 0.9f) + wobble).dp, y = (-(p * 220f)).dp).alpha(alpha),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(f.emoji, fontSize = 34.sp)
        if (f.name.isNotEmpty()) {
            Text(f.name, color = Color.White, fontSize = 10.sp, maxLines = 1,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(6.dp)).padding(horizontal = 4.dp))
        }
    }
}

// ------------------------------------------------------------------------------ Fenster „Gemeinsam schauen“

@Composable
fun PartyDialog(actions: PlayerActions, close: () -> Unit) {
    val v = Party.view
    DialogFrame(when (v?.role) {
        Party.Role.HOST -> "Gemeinsam schauen · Gastgeber"
        Party.Role.GUEST -> "Gemeinsam schauen · Gast"
        null -> "Gemeinsam schauen"
    }, close) {
        PartyPanel(PartyActions({ actions.partyStart() }, { actions.partyJoin(it) }, { actions.partyLeave() }, { actions.partyFeedback(it) }))
    }
}

/** was das Fenster auslöst (im Player: [PlayerActions]) */
class PartyActions(val start: () -> Unit, val join: (String) -> Unit, val leave: () -> Unit, val feedback: (String) -> Unit)

/** Inhalt des Fensters „Gemeinsam schauen“ (ohne Rahmen) */
@Composable
fun ColumnScope.PartyPanel(actions: PartyActions) {
    val v = Party.view
    when (v?.role) {
        null -> PartyStartPart(actions)
        Party.Role.HOST -> PartyHostPart(v, actions)
        Party.Role.GUEST -> PartyGuestPart(v, actions)
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PartySection(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = Accent, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
}

@Composable
private fun ColumnScope.PartyStartPart(actions: PartyActions) {
    LaunchedEffect(Unit) { Party.loadNearby() }
    Hint("Schaut dieses Video zusammen – auf euren eigenen Geräten oder mit Freunden. Alle sehen dieselbe Stelle, Pause und Springen gelten für alle. " +
        "Verbindung direkt übers WLAN oder über NordVPN-Meshnet/Tailscale, ohne fremden Server. Gäste sehen nur dieses eine Video.")
    Spacer(Modifier.size(12.dp))
    Button(onClick = { actions.start() }, enabled = !Party.busy, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Rounded.Groups, null)
        Spacer(Modifier.width(8.dp))
        Text("Runde mit diesem Video starten")
    }
    PartySection("Einladung annehmen")
    var text by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(
        value = text, onValueChange = { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        placeholder = { Text("http://…/party/…") }, label = { Text("Einladung einfügen") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
        keyboardActions = KeyboardActions(onGo = { if (text.isNotBlank()) actions.join(text) })
    )
    Spacer(Modifier.size(8.dp))
    OutlinedButton(onClick = { actions.join(text) }, enabled = text.isNotBlank() && !Party.busy, modifier = Modifier.fillMaxWidth()) {
        if (Party.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Beitreten")
    }
    Party.message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp)) }
    PartySection("Runden auf deinen Geräten")
    val near = Party.nearby
    when {
        near == null -> Hint("Suche …")
        near.isEmpty() -> Hint("Keine laufende Runde auf gekoppelten Geräten.")
        else -> near.forEach { n ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(n.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Hint(n.title)
                }
                TextButton(onClick = { actions.join(n.invite) }, enabled = !Party.busy) { Text("Mitschauen") }
            }
        }
    }
}

@Composable
private fun ColumnScope.PartyHostPart(v: Party.View, actions: PartyActions) {
    val context = LocalContext.current
    val clip = LocalClipboardManager.current
    Hint("Schick die Einladung an deine Freunde oder öffne sie auf deinem anderen Gerät (FluxPlayer → Netzwerk → Gemeinsam schauen).")
    PartySection("Einladung")
    if (v.invite.isEmpty()) Hint("Keine Netzwerk-Adresse – WLAN oder Meshnet/Tailscale einschalten.")
    else {
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
            SelectionContainer { Text(v.invite, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp)) }
        }
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val text = "Schau mit mir „${v.title}“ in FluxPlayer (Gemeinsam schauen): ${v.invite}"
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                context.startActivity(Intent.createChooser(send, "Einladung teilen"))
            }) { Icon(Icons.Rounded.Share, null); Spacer(Modifier.width(6.dp)); Text("Teilen") }
            OutlinedButton(onClick = { clip.setText(AnnotatedString(v.invite)); actions.feedback("Einladung kopiert") }) {
                Icon(Icons.Rounded.ContentCopy, null); Spacer(Modifier.width(6.dp)); Text("Kopieren")
            }
        }
    }
    val mesh = v.addresses.filter { it.second }
    Spacer(Modifier.size(6.dp))
    Hint(
        if (mesh.isNotEmpty()) "Meshnet/Tailscale an (${mesh.joinToString { it.first }}): Freunde erreichen dich auch von unterwegs, wenn sie im selben Meshnet/Tailnet sind."
        else "Nur im gleichen WLAN erreichbar. Für Freunde unterwegs: NordVPN-Meshnet oder Tailscale auf beiden Geräten einschalten – dann steht die 100.x-Adresse in der Einladung."
    )
    PartySection("Rechte")
    PartySwitch("Alle dürfen steuern", "Aus: nur du und Geräte, denen du es erlaubst", v.allControl) { Party.setAllControl(context, it) }
    PartySwitch("Auf Langsame warten", "Hält kurz an, wenn jemand nachlädt", v.autoWait) { Party.setAutoWait(context, it) }
    PartySwitch("Chat und Reaktionen im Bild", null, Party.overlay) { Party.setOverlay(context, it) }
    PartyMembers(v, host = true)
    PartyChat()
    Spacer(Modifier.size(12.dp))
    OutlinedButton(onClick = { actions.leave() }, modifier = Modifier.fillMaxWidth()) { Text("Runde beenden") }
}

@Composable
private fun ColumnScope.PartyGuestPart(v: Party.View, actions: PartyActions) {
    val context = LocalContext.current
    Text("Du schaust bei ${v.hostName} mit: ${v.title}", style = MaterialTheme.typography.bodyMedium)
    Hint(
        (if (v.youControl) "Du darfst mitsteuern – Pause und Springen gelten für alle." else "Nur der Gastgeber steuert gerade.") +
            if (v.rttMs > 0) " · Verbindung ${v.rttMs} ms" else ""
    )
    if (v.mediaWeb) Hint("Das Video kommt direkt von der Webseite.")
    PartySwitch("Chat und Reaktionen im Bild", null, Party.overlay) { Party.setOverlay(context, it) }
    PartyMembers(v, host = false)
    PartyChat()
    Spacer(Modifier.size(12.dp))
    OutlinedButton(onClick = { actions.leave() }, modifier = Modifier.fillMaxWidth()) { Text("Runde verlassen") }
}

@Composable
private fun PartySwitch(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            subtitle?.let { Hint(it) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun PartyMembers(v: Party.View, host: Boolean) {
    PartySection("Dabei (${v.members.count { it.online }})")
    v.members.forEach { m ->
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(if (m.online) colorOf(m.id) else Color.Gray, CircleShape))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(m.name + if (m.id == v.youId) " (du)" else "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                val info = listOfNotNull(
                    platformLabel(m.platform).ifEmpty { null },
                    "Gastgeber".takeIf { m.host },
                    "eigenes Gerät".takeIf { m.own },
                    "lädt …".takeIf { m.buffering },
                    "offline".takeIf { !m.online },
                    "steuert mit".takeIf { m.control && !m.host }
                )
                if (info.isNotEmpty()) Hint(info.joinToString(" · "))
            }
            if (host && !m.host) {
                if (!v.allControl && !m.own) {
                    TextButton(onClick = { Party.setControl(m.id, !m.allowed) }) { Text(if (m.allowed) "Steuern aus" else "Steuern an") }
                }
                var ask by remember { mutableStateOf(false) }
                if (ask) {
                    TextButton(onClick = { ask = false; Party.kick(m.id) }) { Text("Entfernen?", color = MaterialTheme.colorScheme.error) }
                } else {
                    IconButton(onClick = { ask = true }) { Icon(Icons.Rounded.PersonRemove, "Entfernen") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PartyChat() {
    PartySection("Chat")
    val msgs = Party.chat.takeLast(30)
    if (msgs.isEmpty()) Hint("Noch keine Nachrichten.")
    msgs.forEach { m ->
        val text = buildAnnotatedString {
            if (m.system) withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) { append(m.text) }
            else {
                withStyle(SpanStyle(color = colorOf(m.from), fontWeight = FontWeight.SemiBold)) { append(m.name) }
                append("  ")
                append(m.text)
            }
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 2.dp))
    }
    var text by rememberSaveable { mutableStateOf("") }
    val send = {
        val t = text
        if (t.isNotBlank()) Party.say(t) { ok -> if (ok) text = "" }
    }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text, onValueChange = { if (it.length <= PartyProtocol.MAX_CHAT) text = it }, modifier = Modifier.weight(1f),
            placeholder = { Text("Nachricht …") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() })
        )
        IconButton(onClick = { send() }, enabled = text.isNotBlank()) { Icon(Icons.AutoMirrored.Rounded.Send, "Senden", tint = Accent) }
    }
    FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        PartyProtocol.REACTIONS.forEach { e ->
            TextButton(onClick = { Party.react(e) }) { Text(e, fontSize = 22.sp) }
        }
    }
    HorizontalDivider(Modifier.padding(top = 6.dp))
}
