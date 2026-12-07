package com.hexotronic.fluxplayer.ui.home

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.text.format.Formatter
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.hexotronic.fluxplayer.PlayerActivity
import com.hexotronic.fluxplayer.data.HistoryEntry
import com.hexotronic.fluxplayer.data.HistoryStore
import com.hexotronic.fluxplayer.data.MediaEntry
import com.hexotronic.fluxplayer.gdrive.GDrive
import com.hexotronic.fluxplayer.gdrive.GdAccount
import com.hexotronic.fluxplayer.gdrive.GdException
import com.hexotronic.fluxplayer.gdrive.GdFile
import com.hexotronic.fluxplayer.gdrive.GdListing
import com.hexotronic.fluxplayer.nas.NasManager
import com.hexotronic.fluxplayer.ui.theme.Accent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Wo der Drive-Browser beginnt: Konto (oder „link“) + Ordner */
data class GdNav(val acct: String, val id: String, val rk: String, val name: String, val label: String)

/** Videos eines Drive-Ordners als Wiedergabeliste – mit passenden Untertiteln (Ordner nur einmal gelesen) */
fun gdEntries(g: GDrive, files: List<GdFile>): List<MediaEntry> {
    val media = files.filter { it.kind != "sub" }
    val subs = runCatching { g.subtitlesForAll(media.filter { it.kind == "video" }.map { it.src }) }.getOrDefault(emptyMap())
    return media.map { GDrive.entry(it.src, subs[it.src].orEmpty()) }
}

private fun gdAcctLabel(g: GDrive, acct: String) = if (acct == GDrive.LINK) "öffentlich" else g.accounts().firstOrNull { it.id == acct }?.let { it.email.ifEmpty { it.name } } ?: "Google Drive"

private fun openBrowser(context: Context, url: String) {
    ContextCompat.getMainExecutor(context).execute {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

/**
 * Link öffnen (Hintergrund): Datei → gleich abspielen (mit Untertiteln und den anderen Videos im Ordner, wenn bekannt),
 * Ordner → [onFolder]. Fehler als Text zurück.
 */
private fun gdOpenLink(context: Context, scope: CoroutineScope, g: GDrive, link: String, onBusy: (Boolean) -> Unit, onFolder: (GdNav) -> Unit, onError: (String) -> Unit) {
    onBusy(true)
    scope.launch {
        val r = withContext(Dispatchers.IO) {
            runCatching {
                val o = g.openLink(link)
                if (o.kind == "file") Pair(gdEntries(g, listOf(GdFile(o.name, o.src, 0, 0, NasManager.kindOf(o.name) ?: "video"))), o) else Pair(null, o)
            }
        }
        onBusy(false)
        r.onSuccess { (entries, o) ->
            if (entries != null) PlayerActivity.playEntries(context, entries, 0)
            else {
                val s = GDrive.parseSrc(o.src)
                onFolder(GdNav(s.acct, s.id, s.rk, o.name, gdAcctLabel(g, s.acct)))
            }
        }.onFailure { onError(it.message ?: "Link konnte nicht geöffnet werden") }
    }
}

/** Google-Drive-Karte im Netzwerk-Tab: Link öffnen, Konten mit Ablagen, zuletzt geöffnete Links, Einrichtung/Anmeldung */
@Composable
fun GDriveSection(onOpen: (GdNav) -> Unit, onSetup: () -> Unit) {
    val context = LocalContext.current
    val g = remember { GDrive.get(context) }
    val scope = rememberCoroutineScope()
    var accounts by remember { mutableStateOf(g.accounts()) }
    var links by remember { mutableStateOf(g.links()) }
    var configured by remember { mutableStateOf(g.configured) }
    var loggingIn by remember { mutableStateOf(g.loggingIn) }
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showAllLinks by remember { mutableStateOf(false) }
    var logoutOf by remember { mutableStateOf<GdAccount?>(null) }

    DisposableEffect(g) {
        val l: () -> Unit = {
            ContextCompat.getMainExecutor(context).execute {
                accounts = g.accounts(); links = g.links(); configured = g.configured; loggingIn = g.loggingIn
            }
        }
        g.addListener(l)
        onDispose { g.removeListener(l) }
    }

    fun login() {
        error = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { g.login({ openBrowser(context, it) }) } }
            r.onFailure { e -> if ((e as? GdException)?.code != "ECANCEL" || g.accounts().isEmpty()) error = e.message }
        }
    }

    fun open(l: String) {
        if (l.isBlank() || busy) return
        error = null
        gdOpenLink(context, scope, g, l.trim(), { busy = it }, { link = ""; onOpen(it) }, { error = it })
    }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Accent.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Cloud, null, tint = Accent)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Google Drive", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Eigene Ablage nach Anmeldung, Freigabe-Links auch ohne",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = link, onValueChange = { link = it }, singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Link, null) },
                trailingIcon = {
                    if (link.isNotEmpty()) IconButton(onClick = { link = "" }) { Icon(Icons.Rounded.Close, "Leeren") }
                    else IconButton(onClick = {
                        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (!clip.isNullOrBlank()) link = clip.trim()
                    }) { Icon(Icons.Rounded.ContentPaste, "Einfügen") }
                },
                placeholder = { Text("Drive-Link (Datei oder Ordner)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { open(link) }),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { open(link) }, enabled = link.isNotBlank() && !busy) { Text("Link öffnen") }
                Spacer(Modifier.width(10.dp))
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }

            for (a in accounts) {
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(a.email.ifEmpty { a.name.ifEmpty { "Google-Konto" } }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                        if (a.name.isNotEmpty() && a.email.isNotEmpty()) Text(a.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { logoutOf = a }) { Icon(Icons.Rounded.Close, "Abmelden") }
                }
                if (a.expired) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Warning, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Anmeldung abgelaufen", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { login() }, enabled = !loggingIn) { Text("Erneut anmelden") }
                    }
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((id, label) in GDrive.ROOTS) {
                            AssistChip(onClick = { onOpen(GdNav(a.id, id, "", label, a.email)) }, label = { Text(label) },
                                leadingIcon = { Icon(if (id == "root") Icons.Rounded.Folder else Icons.Rounded.FolderShared, null, Modifier.size(18.dp)) })
                        }
                    }
                }
            }

            if (links.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                Text("Zuletzt geöffnete Links", style = MaterialTheme.typography.titleSmall, color = Accent)
                val shown = if (showAllLinks) links else links.take(4)
                for (l in shown) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable {
                            val s = runCatching { GDrive.parseSrc(l.src) }.getOrNull() ?: return@clickable
                            if (l.kind == "folder") onOpen(GdNav(s.acct, s.id, s.rk, l.name, gdAcctLabel(g, s.acct)))
                            else scope.launch {
                                val e = withContext(Dispatchers.IO) { gdEntries(g, listOf(GdFile(s.name, l.src, 0, 0, NasManager.kindOf(s.name) ?: "video"))) }
                                PlayerActivity.playEntries(context, e, 0)
                            }
                        }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(if (l.kind == "folder") Icons.Rounded.Folder else Icons.Rounded.Movie, null, tint = Accent, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (l.kind == "folder") l.name else GDrive.titleOf(l.src), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(gdAcctLabel(g, l.acct), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        IconButton(onClick = { g.forgetLink(l.src) }) { Icon(Icons.Rounded.Close, "Vergessen", Modifier.size(18.dp)) }
                    }
                }
                if (links.size > 4) TextButton(onClick = { showAllLinks = !showAllLinks }) { Text(if (showAllLinks) "Weniger" else "Alle ${links.size} anzeigen") }
            }

            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            if (loggingIn) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Warte auf die Anmeldung im Browser …", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { g.cancelLogin() }) { Text("Abbrechen") }
                }
            } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (configured) OutlinedButton(onClick = { login() }) { Text(if (accounts.isEmpty()) "Bei Google anmelden" else "Weiteres Konto") }
                TextButton(onClick = onSetup) { Text(if (configured) "Einrichtung" else "Anmeldung einrichten") }
            }
            if (!configured && accounts.isEmpty()) Text(
                "Öffentliche Freigabe-Links („Jeder mit dem Link“) gehen sofort. Für die eigene Ablage einmal eine kostenlose App-Kennung bei Google anlegen (Anleitung unter „Anmeldung einrichten“).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)
            )
        }
    }

    logoutOf?.let { a ->
        AlertDialog(
            onDismissRequest = { logoutOf = null },
            title = { Text("Abmelden?") },
            text = { Text("${a.email.ifEmpty { a.name }} wird auf diesem Gerät abgemeldet und der Zugang bei Google zurückgezogen. In Drive selbst ändert sich nichts.") },
            confirmButton = {
                Button(
                    onClick = { logoutOf = null; scope.launch(Dispatchers.IO) { runCatching { g.logout(a.id) } } },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                ) { Text("Abmelden") }
            },
            dismissButton = { TextButton(onClick = { logoutOf = null }) { Text("Abbrechen") } }
        )
    }
}

/** Einrichtung der Anmeldung: Schritt-für-Schritt-Anleitung (gleich wie am PC) + Client-ID / Clientschlüssel */
@Composable
fun GDriveSetupPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val g = remember { GDrive.get(context) }
    val scope = rememberCoroutineScope()
    var id by remember { mutableStateOf(g.clientId) }
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    BackHandler { onBack() }

    fun save(andLogin: Boolean) {
        error = null
        try {
            g.setClient(id, if (secret.isNotBlank() || id.isBlank()) secret else null)
            saved = true
            secret = ""
        } catch (e: Exception) { error = e.message; return }
        if (andLogin && g.configured) {
            busy = true
            scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { g.login({ openBrowser(context, it) }) } }
                busy = false
                r.onSuccess { onBack() }.onFailure { error = it.message }
            }
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück") }
            Text("Google-Drive-Anmeldung einrichten", style = MaterialTheme.typography.titleMedium)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                "Google verlangt für den Zugriff auf die eigene Ablage eine App-Kennung. Die legst du einmal kostenlos selbst an – " +
                    "so laufen alle Zugriffe direkt zwischen diesem Gerät und Google, ohne fremden Server. Dieselbe Kennung kannst du am PC verwenden.",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(12.dp))
            val steps = listOf(
                "console.cloud.google.com öffnen und ein Projekt anlegen (z. B. „FluxPlayer“).",
                "„APIs & Dienste → Bibliothek“: „Google Drive API“ suchen und aktivieren.",
                "„OAuth-Zustimmungsbildschirm“ (Google Auth Platform): Typ „Extern“, App-Name und E-Mail eintragen. Unter „Zielgruppe“ dein Google-Konto als Testnutzer hinzufügen – oder die App „veröffentlichen“ (im Testmodus läuft die Anmeldung nach 7 Tagen ab).",
                "„Clients“ / „Anmeldedaten → OAuth-Client-ID erstellen“: Anwendungstyp „Desktop-App“. Client-ID und Clientschlüssel unten eintragen.",
                "„Anmelden“ tippen. Zeigt Google „Diese App wurde nicht überprüft“, auf „Erweitert → Weiter zu …“ tippen (es ist deine eigene App). Nach der Anmeldung „Zurück zu FluxPlayer“ tippen."
            )
            steps.forEachIndexed { i, s ->
                Row(Modifier.padding(vertical = 4.dp)) {
                    Text("${i + 1}.", color = Accent, modifier = Modifier.width(22.dp))
                    Text(s, style = MaterialTheme.typography.bodyMedium)
                }
            }
            TextButton(onClick = { openBrowser(context, "https://console.cloud.google.com/apis/credentials") }) { Text("Google Cloud Console öffnen") }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = id, onValueChange = { id = it; saved = false }, singleLine = true,
                label = { Text("Client-ID") }, placeholder = { Text("…apps.googleusercontent.com") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = secret, onValueChange = { secret = it; saved = false }, singleLine = true,
                label = { Text("Clientschlüssel") },
                placeholder = { Text(if (g.hasSecret) "gespeichert – leer lassen zum Behalten" else "GOCSPX-…") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                "Der Clientschlüssel wird verschlüsselt auf diesem Gerät gespeichert. Die Anmeldung erlaubt FluxPlayer nur das Lesen (keine Änderungen in Drive).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp)
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            if (saved && error == null && !busy) Text("Gespeichert.", color = Accent, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { save(true) }, enabled = id.isNotBlank() && !busy) { Text("Speichern & anmelden") }
                OutlinedButton(onClick = { save(false) }, enabled = !busy) { Text("Nur speichern") }
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
            if (busy) TextButton(onClick = { g.cancelLogin() }) { Text("Anmeldung abbrechen") }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ------------------------------------------------------------------ Vorschaubilder (von Google berechnet)

private object GdThumbs {
    private val mem = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val failed = java.util.Collections.synchronizedSet(HashSet<String>())

    @OptIn(ExperimentalCoroutinesApi::class)
    val dispatcher = Dispatchers.IO.limitedParallelism(2)

    fun cached(src: String): Bitmap? = mem.get(src)

    fun load(g: GDrive, src: String): Bitmap? {
        mem.get(src)?.let { return it }
        if (src in failed) return null
        val b = runCatching { g.thumb(src)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
        if (b == null) failed.add(src) else mem.put(src, b)
        return b
    }
}

@Composable
private fun GdThumb(g: GDrive, f: GdFile, modifier: Modifier) {
    val bmp by produceState(GdThumbs.cached(f.src), f.src) {
        if (value == null && f.thumb) value = withContext(GdThumbs.dispatcher) { GdThumbs.load(g, f.src) }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Icon(if (f.kind == "audio") Icons.Rounded.MusicNote else Icons.Rounded.Movie, null, tint = Accent.copy(alpha = 0.8f))
    }
}

// ------------------------------------------------------------------ Durchsuchen & Abspielen

/** Ordner in Drive durchsuchen (Konto oder öffentlicher Link), abspielen (Ordner = Wiedergabeliste) */
@Composable
fun GDriveBrowser(start: GdNav, onBack: () -> Unit) {
    val context = LocalContext.current
    val g = remember { GDrive.get(context) }
    val history = remember { HistoryStore(context) }
    val scope = rememberCoroutineScope()
    val stack = remember { mutableStateListOf(start) }
    var listing by remember { mutableStateOf<GdListing?>(null) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    var reload by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<Map<String, HistoryEntry>>(emptyMap()) }
    var starting by remember { mutableStateOf(false) }
    var loginBusy by remember { mutableStateOf(false) }
    val cache = remember { HashMap<String, GdListing>() }
    val cur = stack.last()
    val key = "${cur.acct}|${cur.id}"

    fun back() { if (stack.size > 1) { stack.removeAt(stack.size - 1); query = "" } else onBack() }
    BackHandler { back() }

    LaunchedEffect(key, reload) {
        error = null
        val hit = cache[key]
        if (hit != null) { listing = hit; return@LaunchedEffect }
        listing = null
        withContext(Dispatchers.IO) { runCatching { g.list(cur.acct, cur.id, cur.rk) } }
            .onSuccess { cache[key] = it; listing = it }.onFailure { error = it }
    }
    LaunchedEffect(listing) { progress = withContext(Dispatchers.IO) { history.all().associateBy { it.uri } } }

    fun play(files: List<GdFile>, index: Int) {
        if (starting) return
        starting = true
        scope.launch {
            val entries = withContext(Dispatchers.IO) { gdEntries(g, files) }
            starting = false
            if (entries.isNotEmpty()) PlayerActivity.playEntries(context, entries, index.coerceIn(0, entries.size - 1))
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onClick = { back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Zurück") }
            Column(Modifier.weight(1f)) {
                Text(cur.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    if (cur.acct == GDrive.LINK) Icon(Icons.Rounded.Public, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(start.label + " › ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    stack.forEachIndexed { i, n ->
                        if (i > 0) Text(" › ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            n.name, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                            color = if (i == stack.size - 1) MaterialTheme.colorScheme.onSurfaceVariant else Accent,
                            modifier = if (i < stack.size - 1) Modifier.clickable { while (stack.size > i + 1) stack.removeAt(stack.size - 1); query = "" } else Modifier
                        )
                    }
                }
            }
            IconButton(onClick = { cache.remove(key); reload++ }) { Icon(Icons.Rounded.Refresh, "Aktualisieren") }
        }
        val l = listing
        val q = dlnaFold(query.trim())
        val folders = l?.folders?.filter { q.isEmpty() || dlnaFold(it.name).contains(q) } ?: emptyList()
        val files = l?.files?.filter { it.kind != "sub" && (q.isEmpty() || dlnaFold(it.name).contains(q)) } ?: emptyList()
        if (l != null && l.folders.size + l.files.size > 12) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, "Leeren") } },
                placeholder = { Text("In diesem Ordner suchen") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
        error?.let { e ->
            Column(Modifier.padding(16.dp)) {
                Text(e.message ?: "Fehler beim Laden", color = MaterialTheme.colorScheme.error)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { reload++ }) { Text("Erneut versuchen") }
                    if ((e as? GdException)?.code == "EAUTH" && g.configured) TextButton(enabled = !loginBusy, onClick = {
                        loginBusy = true
                        scope.launch {
                            withContext(Dispatchers.IO) { runCatching { g.login({ openBrowser(context, it) }) } }
                            loginBusy = false
                            reload++
                        }
                    }) { Text("Erneut anmelden") }
                    if (loginBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            }
        }
        if (l == null && error == null) {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        if (l != null) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                item(key = "head") {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        val n = folders.size + files.size
                        val subs = l.files.count { it.kind == "sub" }
                        Text(
                            (if (n == 1) "1 Eintrag" else "$n Einträge") + (if (subs > 0) " · $subs Untertitel" else ""),
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        if (starting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else if (files.size > 1) OutlinedButton(onClick = { play(files, 0) }) {
                            Icon(Icons.Rounded.PlayArrow, null)
                            Spacer(Modifier.width(4.dp))
                            Text("Alle abspielen")
                        }
                    }
                    if (folders.isEmpty() && files.isEmpty()) Text(
                        when {
                            q.isNotEmpty() -> "Nichts gefunden."
                            cur.id == "_drives" -> "Keine geteilten Ablagen."
                            else -> "Hier liegen keine Videos oder Musik."
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)
                    )
                }
                items(folders, key = { "f" + it.src }) { f ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            val s = GDrive.parseSrc(f.src)
                            stack += GdNav(s.acct, s.id, s.rk, f.name, start.label); query = ""
                        }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Accent.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                            Icon(if (f.drive) Icons.Rounded.FolderShared else Icons.Rounded.Folder, null, tint = Accent)
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    }
                }
                itemsIndexed(files, key = { _, it -> "i" + it.src }) { i, f ->
                    val h = progress[f.src]
                    Row(
                        Modifier.fillMaxWidth().clickable { play(files, i) }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.width(112.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))) {
                            GdThumb(g, f, Modifier.fillMaxSize())
                            if (h != null && h.inProgress) LinearProgressIndicator(
                                progress = { h.progress }, color = Accent,
                                modifier = Modifier.fillMaxWidth().height(3.dp).align(Alignment.BottomCenter)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(GDrive.titleOf(f.src), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val dur = if (h != null && h.duration > 0) h.duration / 1000.0 else f.duration
                            val meta = listOf(
                                dlnaDuration(dur),
                                if (f.kind == "audio") "Musik" else NasManager.extOf(f.name).uppercase(),
                                if (f.size > 0) Formatter.formatShortFileSize(context, f.size) else "",
                                if (f.mtime > 0) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(f.mtime)) else ""
                            ).filter { it.isNotBlank() }.joinToString(" · ")
                            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (h?.watched == true) Icon(Icons.Rounded.CheckCircle, "Gesehen", tint = Accent, modifier = Modifier.size(20.dp))
                    }
                    HorizontalDivider(Modifier.padding(start = 140.dp))
                }
            }
        }
    }
}
